package com.uniroot.app.engine

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

enum class TimerOutcome { ROOTED, PARKED, FAILED }

data class TimerDeployResult(
    val ok: Boolean,
    val message: String,
    val binaryReplaced: Boolean = false,
    val binaryKept: Boolean = false,
    val confCount: Int = 0,
    val samsungKsudStaged: Boolean = false,
)

data class TimerRunResult(
    val outcome: TimerOutcome,
    val rc: Int,
    val message: String,
    val profile: String = "",
    val samsung: Boolean = false,
    val ksuLoaded: Boolean = false,
    val verdict: FailureClassifier.Verdict? = null,
)

data class TimerInfo(
    val selinux: String = "unknown",
    val seccomp: String = "unknown",
    val ksud: String = "unknown",
    val ksu: Boolean = false,
    val raw: String = "",
)

/**
 * POSIX CPU timer (CVE-2026-98260) engine.
 *
 * Stages the bundled timer binary, kernel profiles and Samsung ksud into
 * /data/local/tmp over Shizuku (shell UID 2000, exactly like the upstream
 * user service), resolves a kernel profile, drives the generic shell -> fake
 * chain or the Samsung fake chain, supervises KernelSU late-load, classifies
 * failures and optionally keeps SELinux permissive / soft-restarts Android.
 *
 * Parked processes are never destroyed: killing a parked plant can let init
 * reap failed-plant zombies and panic the kernel. A chain that parked (or
 * spent its trigger) requires a reboot before another attempt.
 */
object TimerEngine {

    const val BIN = "/data/local/tmp/timer"
    const val CONF_DIR = "/data/local/tmp/timer-conf"
    const val PUSHED_CONF_DIR = "/data/local/tmp/timer-conf-pushed"
    const val LOG = "/data/local/tmp/timer.log"
    const val SHELL_LOG = "/data/local/tmp/timer-shell.log"
    const val STAGE_PID = "/data/local/tmp/timer-stage.pid"
    const val WORK_DIR = "/data/local/tmp/w"
    const val KSUD = "/data/local/tmp/w/ksud"
    const val SU_CMD = "/data/local/tmp/timer-root-cmd.sh"
    const val BACKUP_DIR = "/data/local/tmp/timer-backups"
    const val SOFT_RESTART_LOG = "/data/local/tmp/soft_restart.log"
    const val KSU_ENFORCE_LOG = "/data/local/tmp/ksu_enforce.log"

    const val DIRTY_CONF_SUBDIR = "dirty"
    const val SAMSUNG_CONF_SUBDIR = "samsung"
    const val PUSHED_CONF_SUBDIR = "pushed"
    const val APP_PROTOCOL = 4
    const val MAX_CONF_BYTES = 16384
    const val MAX_OUTPUT = 20000
    const val MAX_BACKUPS = 10

    const val PROTOCOL_MARKER = "TIMER_PROTOCOL=4"
    const val SAMSUNG_MARKER = "TIMER_SAMSUNG=1"
    const val FORCE_MARKER = "TIMER_FORCE=1"
    const val TARGET_MARKER = "target=lynx"

    const val ASSET_BIN = "timer/timer"
    const val ASSET_CONF_ROOT = "timer/conf"
    const val ASSET_SAMSUNG_KSUD = "timer/samsung/libksud.so"

    private const val PREFS = "timer_state"
    private const val KEY_CHAIN_BOOT = "chain_boot"
    private const val KEY_SOFT_RESTART_BOOT = "soft_restart_boot"

    private const val KSU_STAGE_BUDGET_MS = 8 * 60 * 1000L
    private const val KSU_TOTAL_BUDGET_MS = 15 * 60 * 1000L
    private const val KSU_STALL_MS = 60 * 1000L
    private const val KSU_ATTEMPTS = 3

    private const val SAMSUNG_MANAGER_PACKAGE = "me.weishu.kernelsu"
    private const val SAMSUNG_MANAGER_VERSION_PREFIX = "samsung-"
    private val OTHER_KSU_MANAGERS = arrayOf(
        "me.weishu.kernelsu.pr",
        "com.rifsxd.ksunext",
        "com.rifsxd.ksunext.debug",
        "com.derq31.kernelsu",
        "com.kowx712.kernelsu",
        "com.sukisu.ultra",
        "com.resukisu.resukisu",
        "com.king.kernelsu",
        "com.dark.ksu.manager",
    )

    // Keeps parked processes and their waiters alive for the app's lifetime.
    private val keptProcesses = ArrayList<ShellProcess>()

    private data class ConfAsset(val rel: String, val kind: String, val assetPath: String)

    private data class LocalConf(
        val rel: String,
        val kind: String,
        val text: String,
        val fields: Map<String, String>,
    )

    private data class BinaryProbe(
        val readable: Boolean,
        val protocol: Boolean,
        val samsung: Boolean,
        val force: Boolean,
    )

    private data class ConfResolution(
        val confArgs: String,
        val confPath: String,
        val profileName: String,
        val samsung: Boolean,
    )

    private data class KsuLoadResult(
        val loaded: Boolean,
        val failure: String,
        val logText: String,
        val replant: Boolean,
    )

    // ------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------

    /** Why [name] is not a usable conf path, or null when it is. */
    fun profileNameProblem(name: String): String? {
        if (name.startsWith("/") || name.indexOf('\u0000') >= 0) return "absolute path"
        if (name.contains("..")) return "parent reference"
        if (!name.endsWith(".conf")) return "not a .conf file"
        return null
    }

    /** Null when the pinned diabl0w/KernelSU Samsung manager is valid. */
    fun samsungManagerProblem(context: Context): String? {
        val pm = context.packageManager
        val required = packageInfo(pm, SAMSUNG_MANAGER_PACKAGE)
        if (required == null) {
            val other = installedOtherManager(pm)
            if (other != null) {
                return "Samsung mode is pinned to diabl0w/KernelSU (" +
                    SAMSUNG_MANAGER_PACKAGE + ", manager version" +
                    " samsung-v*), but " + other + " is installed" +
                    " instead. Uninstall it and install" +
                    " github.com/diabl0w/KernelSU"
            }
            return "Samsung mode is pinned to the diabl0w/KernelSU Samsung" +
                " build (" + SAMSUNG_MANAGER_PACKAGE + ", manager" +
                " version samsung-v*). Install github.com/diabl0w/KernelSU" +
                " first"
        }
        val version = required.versionName
        if (version == null || !version.startsWith(SAMSUNG_MANAGER_VERSION_PREFIX)) {
            return "Samsung mode is pinned to the diabl0w/KernelSU Samsung" +
                " build, but the installed " + SAMSUNG_MANAGER_PACKAGE +
                " reports version " + (version ?: "unknown") +
                ". Uninstall it and install github.com/diabl0w/KernelSU" +
                " (manager version samsung-v*)"
        }
        val other = installedOtherManager(pm)
        if (other != null) {
            return "Samsung mode must use only diabl0w/KernelSU, but " +
                other + " is also installed. Uninstall the other" +
                " KernelSU manager and retry"
        }
        return null
    }

    /**
     * Builds the kernel profile catalog from the packaged confs, using the
     * same selection rules as the timer binary. [profileOverride] wins over
     * automatic selection, and its own samsung_mode decides the endgame.
     */
    fun catalog(
        context: Context,
        samsungMode: Boolean,
        profileOverride: String,
    ): TimerCatalog {
        val pin = profileOverride.trim().let { if (it == "auto") "" else it }
        val entries = loadLocalConfs(context)
        val (release, pageSize) = kernelIdentity()
        val model = Build.MODEL ?: ""
        val androidRelease = Build.VERSION.RELEASE ?: ""
        val sdkInt = Build.VERSION.SDK_INT

        var effectiveSamsung = samsungMode
        if (pin.isNotEmpty() && profileNameProblem(pin) == null) {
            val pinned = entries.firstOrNull { it.rel == pin }
            if (pinned != null) effectiveSamsung = ProfileRules.isSamsungProfile(pinned.fields)
        }
        val automatic = findAutomatic(entries, effectiveSamsung, release, pageSize, model, androidRelease, sdkInt)
        val profiles = entries.map { e ->
            val fields = e.fields
            val wantRelease = fields["release"].orEmpty()
            val prefixRelease = fields["release_prefix"].orEmpty()
            TimerProfile(
                name = e.rel,
                kind = e.kind,
                label = ProfileRules.label(e.text, e.rel.substringAfterLast('/')),
                release = if (wantRelease.isEmpty()) prefixRelease else wantRelease,
                releasePrefix = prefixRelease,
                pageSize = fields["page_size"].orEmpty(),
                deviceModel = fields["device_model"].orEmpty(),
                androidRelease = fields["android_release"].orEmpty(),
                sdkInt = fields["sdk_int"].orEmpty(),
                ksuKmi = fields["ksu_kmi"].orEmpty(),
                samsung = ProfileRules.isSamsungProfile(fields),
                automatic = automatic != null && e.rel == automatic.rel,
                matchesKernel = ProfileRules.matchesKernel(fields, release, pageSize),
            )
        }
        return TimerCatalog(
            runningRelease = release,
            runningPageSize = pageSize,
            deviceModel = model,
            androidRelease = androidRelease,
            sdkInt = sdkInt,
            override = pin,
            profiles = profiles,
        )
    }

    /**
     * Stages the timer binary, extracts all packaged kernel profiles into
     * /data/local/tmp/timer-conf and refreshes the Samsung ksud. The installed
     * binary is kept when it already speaks protocol 4 (and carries the
     * Samsung marker in Samsung mode), unless [forceBinary] is set.
     */
    suspend fun deploy(
        context: Context,
        samsungMode: Boolean,
        forceBinary: Boolean = false,
        onLog: (String) -> Unit = {},
        onProgress: (Int, String) -> Unit = { _, _ -> },
    ): TimerDeployResult = withContext(Dispatchers.IO) {
        val unavailable = ShizukuShell.unavailableReason()
        if (unavailable != null) {
            onLog("[!] $unavailable")
            onProgress(98, "Timer exploit failed")
            return@withContext TimerDeployResult(false, unavailable)
        }
        deployInternal(context, samsungMode, forceBinary, onLog, onProgress)
    }

    /**
     * Full manual run: deploy -> resolve profile -> foreground chain ->
     * KernelSU stage -> SELinux/soft-restart options. Never destroys a parked
     * process; one chain per boot.
     */
    suspend fun run(
        context: Context,
        samsungMode: Boolean,
        profileOverride: String,
        forceProfile: Boolean,
        keepPermissive: Boolean,
        softRestart: Boolean,
        onLog: (String) -> Unit = {},
        onProgress: (Int, String) -> Unit = { _, _ -> },
    ): TimerRunResult = withContext(Dispatchers.IO) {
        fun finish(result: TimerRunResult): TimerRunResult {
            when (result.outcome) {
                TimerOutcome.ROOTED -> onProgress(100, "Phone rooted \u2713")
                TimerOutcome.PARKED -> onProgress(99, "Exploit parked \u2014 reboot required before next run")
                TimerOutcome.FAILED -> onProgress(98, "Timer exploit failed")
            }
            return result
        }

        val unavailable = ShizukuShell.unavailableReason()
        if (unavailable != null) {
            onLog("[!] $unavailable")
            return@withContext finish(TimerRunResult(TimerOutcome.FAILED, -1, unavailable))
        }

        onProgress(4, "Deploying timer payload\u2026")
        val deploy = deployInternal(
            context = context,
            samsungMode = samsungMode,
            forceBinary = false,
            onLog = onLog,
            onProgress = { pct, stage -> onProgress(4 + (pct.coerceIn(0, 100) * 14 / 100), stage) },
        )
        if (!deploy.ok) {
            onLog("[!] ${deploy.message}")
            return@withContext finish(TimerRunResult(TimerOutcome.FAILED, -1, deploy.message))
        }

        onProgress(20, "Checking installed timer\u2026")
        val probe = probeBinary()
        if (!probe.readable || !probe.protocol) {
            val msg = oldBinaryMessage()
            onLog("[-] $msg")
            return@withContext finish(TimerRunResult(TimerOutcome.FAILED, -1, "root shell failed: $msg"))
        }
        val (release, pageSize) = kernelIdentity()
        onProgress(22, "Resolving kernel profile\u2026")
        val resolution = when (val r = resolveConf(context, samsungMode, profileOverride, probe, release, pageSize, forceProfile, onLog)) {
            is ResolveOk -> r.value
            is ResolveErr -> {
                onLog("[-] ${r.error}")
                return@withContext finish(TimerRunResult(TimerOutcome.FAILED, -1, "root shell failed: ${r.error}"))
            }
        }
        val samsung = resolution.samsung
        // A pinned Samsung profile decides the endgame even if the mode switch
        // was off when the payload was deployed.
        if (samsung && !probe.samsung) {
            val msg = "the installed timer has no Samsung support - press" +
                " \"Download exploit\" (or Prepare) to update it"
            onLog("[-] $msg")
            return@withContext finish(TimerRunResult(TimerOutcome.FAILED, -1, "root shell failed: $msg"))
        }
        onLog(
            "[*] Mode: ${if (samsung) "Samsung chain" else "generic shell"} \u00b7 " +
                "profile=${resolution.profileName} \u00b7 uname -r=$release \u00b7 pagesize=$pageSize",
        )

        // Marshal the profile id (not the raw arg string) into the run log.
        if (samsung) {
            val problem = samsungManagerProblem(context)
            if (problem != null) {
                onLog("[!] $problem")
                return@withContext finish(
                    TimerRunResult(TimerOutcome.FAILED, -1, problem, profile = resolution.profileName, samsung = true),
                )
            }
        }

        // Already loaded: nothing to trigger, and this boot's chain stays free.
        if (suActiveOnce()) {
            onLog("[+] KernelSU is already active (already loaded)")
            if (softRestart) maybeSoftRestart(context, onLog)
            return@withContext finish(
                TimerRunResult(
                    outcome = TimerOutcome.ROOTED,
                    rc = 0,
                    message = "root shell ready; KernelSU active (already loaded)",
                    profile = resolution.profileName,
                    samsung = samsung,
                    ksuLoaded = true,
                    verdict = FailureClassifier.classify("", true),
                ),
            )
        }

        if (samsung) {
            val ksudOk = ShizukuShell.run(
                "test -s ${q(KSUD)} && echo KSUD_OK || echo KSUD_MISSING",
                10_000L,
            ).text.contains("KSUD_OK")
            if (!ksudOk) {
                val msg = "Samsung ksud is missing - press" +
                    " \"Download exploit\" (or Prepare) to stage it again"
                onLog("[-] $msg")
                return@withContext finish(
                    TimerRunResult(
                        TimerOutcome.FAILED, -1, "root shell failed\n$msg",
                        profile = resolution.profileName, samsung = true,
                    ),
                )
            }
        }

        // One exploit chain per boot: a parked/failed plant can leave kernel
        // memory dirty, so a second trigger is refused until reboot.
        if (chainAttemptedThisBoot(context)) {
            val msg = if (samsung) {
                "Samsung exploit chain was already attempted on this boot; reboot to retry"
            } else {
                "timer exploit chain was already attempted on this boot; reboot to retry"
            }
            onLog("[!] $msg")
            return@withContext finish(
                TimerRunResult(
                    TimerOutcome.PARKED, -1, "root shell failed\n$msg",
                    profile = resolution.profileName, samsung = samsung,
                ),
            )
        }
        markChainAttempted(context)

        val result = if (samsung) {
            runSamsung(
                context, resolution, release, pageSize,
                softRestart, onLog, onProgress,
            )
        } else {
            runGeneric(
                context, resolution, probe, release, pageSize,
                keepPermissive, softRestart, onLog, onProgress,
            )
        }
        return@withContext finish(result)
    }

    /** Reads SELinux / seccomp / ksud / KSU state over the Shizuku shell. */
    suspend fun info(samsungMode: Boolean): TimerInfo = withContext(Dispatchers.IO) {
        val ksuId = ShizukuShell.run("/system/bin/su -c id 2>/dev/null", 8_000L).text
        val ksuActive = ksuId.contains("u:r:ksu:s0")
        var selinux = ShizukuShell.run("getenforce 2>/dev/null", 5_000L).text.trim()
        if (selinux.isEmpty()) selinux = "unknown"
        if (ksuActive && selinux != "Permissive" && selinux != "Enforcing") {
            val viaSu = ShizukuShell.run("/system/bin/su -c getenforce 2>/dev/null", 5_000L).text.trim()
            if (viaSu == "Permissive" || viaSu == "Enforcing") selinux = viaSu
        }
        val seccomp = ShizukuShell.run(
            "grep -m1 Seccomp /proc/self/status | awk '{print \$2}'",
            5_000L,
        ).text.trim().ifEmpty { "unknown" }
        var ksud: String
        if (samsungMode) {
            val mods = ShizukuShell.run(
                "grep -m1 '^kernelsu ' /proc/modules 2>/dev/null",
                5_000L,
            ).text
            ksud = if (mods.contains("kernelsu")) "bundled diabl0w/KernelSU ksud" else "not loaded"
        } else {
            val logText = readLog()
            val m = Regex("version=(ksud[^\\n]*)").find(logText)
            ksud = when {
                m != null -> m.groupValues[1].trim()
                selinux.contains("Permissive") -> "missing"
                else -> "not loaded"
            }
        }
        val ksu = if (ksuActive) "active" else "not loaded"
        val raw = "selinux=$selinux\nseccomp=$seccomp\nksud=$ksud\nksu=$ksu\n"
        TimerInfo(selinux = selinux, seccomp = seccomp, ksud = ksud, ksu = ksuActive, raw = raw)
    }

    /** Removes staged timer files without touching a parked exploit process. */
    suspend fun clean(onLog: (String) -> Unit = {}): Boolean = withContext(Dispatchers.IO) {
        val unavailable = ShizukuShell.unavailableReason()
        if (unavailable != null) {
            onLog("[!] $unavailable")
            return@withContext false
        }
        try {
            onLog("[*] Cleaning staged timer files\u2026")
            val out = ShizukuShell.run(
                "rm -rf ${q(CONF_DIR)} ${q(PUSHED_CONF_DIR)} ${q(BIN)} ${q(BIN + ".new")} " +
                    "${q(SU_CMD)} ${q(STAGE_PID)} ${q(KSUD)}; echo CLEAN_OK",
                30_000L,
            )
            val ok = out.text.contains("CLEAN_OK") || out.rc == 0
            if (!ok) {
                onLog("[!] Clean failed rc=${out.rc}${if (out.timedOut) " (timed out)" else ""}")
            } else if (!out.text.contains("CLEAN_OK")) {
                onLog("CLEAN_OK")
            }
            ok
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            onLog("[!] Clean failed: ${e.message ?: e.javaClass.simpleName}")
            false
        }
    }

    // ------------------------------------------------------------------
    // Deploy
    // ------------------------------------------------------------------

    private suspend fun deployInternal(
        context: Context,
        samsungMode: Boolean,
        forceBinary: Boolean,
        onLog: (String) -> Unit,
        onProgress: (Int, String) -> Unit,
    ): TimerDeployResult {
        try {
            val mk = ShizukuShell.run("mkdir -p ${q(WORK_DIR)}", 20_000L)
            if (!mk.ok) {
                val msg = "cannot create $WORK_DIR (${mk.text.trim().ifEmpty { "rc=${mk.rc}" }})"
                onLog("[!] $msg")
                return TimerDeployResult(false, msg)
            }

            onProgress(5, "Checking installed timer\u2026")
            val exists = ShizukuShell.run(
                "test -f ${q(BIN)} && echo YES || echo NO",
                10_000L,
            ).text.contains("YES")
            val existing = if (exists) readRemoteBytes(BIN) else null
            val probe: BinaryProbe
            val existingReadable: Boolean
            if (!exists) {
                probe = BinaryProbe(false, false, false, false)
                existingReadable = false
            } else if (existing == null) {
                probe = BinaryProbe(false, false, false, false)
                existingReadable = false
            } else {
                probe = probeBytes(existing)
                existingReadable = true
            }

            var binaryKept = false
            var binaryReplaced = false
            var needInstall = !exists
            var keepReason = ""
            if (exists && !forceBinary) {
                if (!existingReadable) {
                    binaryKept = true
                    needInstall = false
                    keepReason = "cannot read the installed timer, keeping it"
                    onLog("[!] Cannot read the installed timer at $BIN; keeping it instead of overwriting")
                } else if (!probe.protocol) {
                    needInstall = true
                    onLog("[*] Installed timer predates --protocol $APP_PROTOCOL; installing the bundled copy")
                } else if (samsungMode && !probe.samsung) {
                    needInstall = true
                    onLog("[*] Installed timer has no Samsung support; installing the bundled copy")
                } else {
                    binaryKept = true
                    needInstall = false
                    keepReason = "installed timer speaks protocol $APP_PROTOCOL"
                    onLog("[*] Keeping the installed timer (${existing?.size ?: 0} bytes)")
                }
            } else if (exists && forceBinary) {
                needInstall = true
                onLog("[*] Force-reinstalling the bundled timer")
            }

            if (needInstall) {
                if (existing != null && existingReadable) {
                    snapshotBackup(existing, onLog)
                }
                onProgress(12, "Installing timer binary\u2026")
                val tmp = "$BIN.new"
                ShizukuStage.stageAsset(context, ASSET_BIN, tmp, "755")
                val mv = ShizukuShell.run(
                    "chmod 755 ${q(tmp)} && mv -f ${q(tmp)} ${q(BIN)} && sync && echo INSTALL_OK",
                    30_000L,
                )
                if (!mv.text.contains("INSTALL_OK")) {
                    val msg = "timer install failed: ${mv.text.trim().ifEmpty { "rc=${mv.rc}" }}"
                    onLog("[!] $msg")
                    return TimerDeployResult(false, msg)
                }
                binaryReplaced = true
                onLog("[+] Installed bundled timer to $BIN")
            }

            // Extract the packaged profiles: wipe and republish the tree so
            // removed/renamed upstream confs never linger.
            onProgress(20, "Extracting kernel profiles\u2026")
            val confs = listConfAssets(context)
            val confOk = AtomicInteger(0)
            val wipe = ShizukuShell.run(
                "rm -rf ${q(CONF_DIR)} && mkdir -p ${q(CONF_DIR)} " +
                    "${q("$CONF_DIR/$SAMSUNG_CONF_SUBDIR")} ${q("$CONF_DIR/$DIRTY_CONF_SUBDIR")} && echo CONF_DIR_OK",
                30_000L,
            )
            if (!wipe.text.contains("CONF_DIR_OK")) {
                val msg = "cannot prepare $CONF_DIR (${wipe.text.trim().ifEmpty { "rc=${wipe.rc}" }})"
                onLog("[!] $msg")
                return TimerDeployResult(false, msg)
            }
            onLog("[*] Extracting ${confs.size} timer profiles to $CONF_DIR\u2026")
            val done = AtomicInteger(0)
            val failures = LinkedBlockingQueue<String>()
            val sem = Semaphore(4)
            coroutineScope {
                confs.map { conf ->
                    async {
                        sem.withPermit {
                            try {
                                ShizukuStage.stageAsset(
                                    context,
                                    conf.assetPath,
                                    "$CONF_DIR/${conf.rel}",
                                    "644",
                                    normalizeLf = true,
                                )
                                confOk.incrementAndGet()
                            } catch (t: Throwable) {
                                failures.offer("${conf.rel}: ${t.message ?: t.javaClass.simpleName}")
                            } finally {
                                val n = done.incrementAndGet()
                                val pct = 20 + (n * 55 / confs.size.coerceAtLeast(1))
                                onProgress(pct, "Extracting profiles ($n/${confs.size})\u2026")
                            }
                        }
                    }
                }.awaitAll()
            }
            val confCount = confOk.get()
            if (failures.isNotEmpty()) {
                val msg = "profile extraction failed (${failures.size} file(s)): ${failures.peek()}"
                onLog("[!] $msg")
                return TimerDeployResult(
                    false, msg, binaryReplaced = binaryReplaced, binaryKept = binaryKept,
                    confCount = confCount,
                )
            }
            onLog("[+] Extracted $confCount timer profiles")

            onProgress(78, "Staging Samsung ksud\u2026")
            var ksudStaged = false
            val hasKsudAsset = runCatching { context.assets.open(ASSET_SAMSUNG_KSUD).close() }.isSuccess
            if (hasKsudAsset) {
                runCatching {
                    val tmp = "$KSUD.new"
                    val sz = ShizukuStage.stageAsset(context, ASSET_SAMSUNG_KSUD, tmp, "755")
                    val mv = ShizukuShell.run(
                        "chmod 755 ${q(tmp)} && mv -f ${q(tmp)} ${q(KSUD)} && sync && echo KSUD_OK",
                        30_000L,
                    )
                    if (!mv.text.contains("KSUD_OK")) {
                        throw IllegalStateException("ksud rename failed")
                    }
                    ksudStaged = true
                    onLog("[+] Staged Samsung ksud ($sz bytes) at $KSUD")
                }.onFailure { t ->
                    onLog("[!] Samsung ksud staging failed: ${t.message ?: t.javaClass.simpleName}")
                }
            }

            onProgress(96, "Timer staged")
            val msg = when {
                binaryReplaced -> "installed ${confCount} confs" +
                    (if (ksudStaged) ", staged Samsung ksud" else "")
                binaryKept -> "kept installed timer (${keepReason}) and published ${confCount} confs" +
                    (if (ksudStaged) ", staged Samsung ksud" else "")
                else -> "published ${confCount} confs"
            }
            onLog("[+] Timer ready: $msg")
            onProgress(100, "Timer staged")
            return TimerDeployResult(
                ok = true,
                message = msg,
                binaryReplaced = binaryReplaced,
                binaryKept = binaryKept,
                confCount = confCount,
                samsungKsudStaged = ksudStaged,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val msg = "timer deploy failed: ${e.message ?: e.javaClass.simpleName}"
            onLog("[!] $msg")
            return TimerDeployResult(false, msg)
        }
    }

    private suspend fun snapshotBackup(bytes: ByteArray, onLog: (String) -> Unit) {
        try {
            val sha = ShizukuStage.sha256Hex(bytes)
            val list = ShizukuShell.run(
                "mkdir -p ${q(BACKUP_DIR)} && ls -1 ${q(BACKUP_DIR)} 2>/dev/null",
                15_000L,
            ).text
            val backups = list.lineSequence()
                .map { it.trim() }
                .filter { it.startsWith("timer-") && it.endsWith("-$sha.bin") }
                .toList()
            if (backups.isNotEmpty()) return
            val stamp = "%013d".format(System.currentTimeMillis())
            val finalName = "timer-$stamp-$sha.bin"
            val part = "$BACKUP_DIR/$finalName.part"
            ShizukuStage.stageBytes(bytes, part, "timer backup", "755")
            val mv = ShizukuShell.run(
                "mv -f ${q(part)} ${q("$BACKUP_DIR/$finalName")} && sync && echo BACKUP_OK",
                20_000L,
            )
            if (!mv.text.contains("BACKUP_OK")) {
                onLog("[!] Timer backup rename failed")
                return
            }
            onLog("[*] Backed up installed timer ($sha)")
            val all = ShizukuShell.run(
                "ls -1 ${q(BACKUP_DIR)} 2>/dev/null",
                15_000L,
            ).text.lineSequence().map { it.trim() }
                .filter { it.startsWith("timer-") && it.endsWith(".bin") }
                .sorted()
                .toList()
            if (all.size > MAX_BACKUPS) {
                val remove = all.take(all.size - MAX_BACKUPS).joinToString(" ") {
                    q("$BACKUP_DIR/$it")
                }
                ShizukuShell.run("rm -f $remove", 15_000L)
            }
        } catch (t: Throwable) {
            onLog("[!] Could not snapshot installed timer: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    // ------------------------------------------------------------------
    // Profile resolution
    // ------------------------------------------------------------------

    private sealed class ResolveResult
    private data class ResolveOk(val value: ConfResolution) : ResolveResult()
    private data class ResolveErr(val error: String) : ResolveResult()

    private suspend fun resolveConf(
        context: Context,
        samsungMode: Boolean,
        profileOverride: String,
        probe: BinaryProbe,
        release: String,
        pageSize: Long,
        forceProfile: Boolean,
        onLog: (String) -> Unit,
    ): ResolveResult {
        val pin = profileOverride.trim().let { if (it == "auto") "" else it }
        var forceSuffix = ""
        if (forceProfile) {
            if (probe.force) {
                onLog("[+] force profile: profile gates will be logged, not enforced")
                forceSuffix = " --force"
            } else {
                onLog("[!] force profile requested but the installed timer has no --force support; running normally")
            }
        }

        if (pin.isNotEmpty()) {
            val problemName = profileNameProblem(pin)
            if (problemName != null) {
                onLog("[!] refusing profile override $pin: $problemName")
            } else {
                val path = resolveProfilePath(pin)
                val exists = ShizukuShell.run(
                    "test -f ${q(path)} && echo YES || echo NO",
                    10_000L,
                ).text.contains("YES")
                val pinnedProblem = ProfileRules.pinnedProblem(exists)
                if (pinnedProblem == null) {
                    val text = ShizukuShell.run("cat ${q(path)} 2>/dev/null", 15_000L).text
                    val fields = ProfileRules.fieldsFromText(text)
                    val pinSamsung = ProfileRules.isSamsungProfile(fields)
                    logOverrideUse(path, fields, release, pageSize, samsungMode, onLog)
                    val args = confArgFor(pin, path, pinSamsung) + forceSuffix
                    return ResolveOk(
                        ConfResolution(
                            confArgs = args,
                            confPath = path,
                            profileName = pin,
                            samsung = pinSamsung,
                        ),
                    )
                }
                onLog("[!] ignoring profile override $pin: $pinnedProblem")
            }
        }

        val (model, androidRelease, sdkInt) = deviceIdentity()
        val entries = loadLocalConfs(context)
        val auto = findAutomatic(entries, samsungMode, release, pageSize, model, androidRelease, sdkInt)
        if (auto == null) {
            val msg = if (samsungMode) {
                "no Samsung kernel conf matched uname -r = " + release +
                    " (pick one under Settings -> Kernel profile, or switch Samsung mode off)"
            } else {
                "no kernel conf matched uname -r = " + release +
                    " (install the app or press Prepare again)"
            }
            return ResolveErr(msg)
        }
        onLog("[*] using conf ${auto.rel}")
        val path = "$CONF_DIR/${auto.rel}"
        val args = confArgFor(auto.rel, path, samsungMode) + forceSuffix
        return ResolveOk(
            ConfResolution(
                confArgs = args,
                confPath = path,
                profileName = auto.rel,
                samsung = samsungMode,
            ),
        )
    }

    private fun logOverrideUse(
        path: String,
        fields: Map<String, String>,
        release: String,
        pageSize: Long,
        configuredSamsung: Boolean,
        onLog: (String) -> Unit,
    ) {
        val (model, androidRelease, sdkInt) = deviceIdentity()
        val line = StringBuilder("profile override: ")
            .append(path)
            .append(" (mode=").append(if (configuredSamsung) "samsung" else "generic")
            .append(", profile=")
            .append(if (ProfileRules.isSamsungProfile(fields)) "samsung" else "generic")
            .append(", running=").append(release)
            .append(", pagesize=").append(pageSize).append(')')
        val notes = ProfileRules.pinnedMismatches(
            fields, configuredSamsung, release, pageSize, model, androidRelease, sdkInt,
        )
        if (notes.isNotEmpty()) {
            line.append(" override=").append(notes.joinToString("; "))
        }
        onLog((if (notes.isEmpty()) "[*] " else "[!] ") + line)
    }

    private fun confArgFor(rel: String, absolutePath: String, samsung: Boolean): String =
        if (samsung) {
            "--conf $absolutePath --protocol $APP_PROTOCOL --samsung"
        } else {
            "--conf $absolutePath --protocol $APP_PROTOCOL"
        }

    private fun resolveProfilePath(name: String): String {
        val prefix = "$PUSHED_CONF_SUBDIR/"
        return if (name.startsWith(prefix)) {
            "$PUSHED_CONF_DIR/${name.substring(prefix.length)}"
        } else {
            "$CONF_DIR/$name"
        }
    }

    // ------------------------------------------------------------------
    // Generic flow: foreground shell -> detached fake KSU stage
    // ------------------------------------------------------------------

    private suspend fun runGeneric(
        context: Context,
        resolution: ConfResolution,
        probe: BinaryProbe,
        release: String,
        pageSize: Long,
        keepPermissive: Boolean,
        softRestart: Boolean,
        onLog: (String) -> Unit,
        onProgress: (Int, String) -> Unit,
    ): TimerRunResult {
        onLog("[*] shell stage: timer shell")
        onProgress(30, "Running shell exploit\u2026")
        val startedAt = System.currentTimeMillis()
        val deadline = startedAt + 420_000L
        val cmd = "cd /data/local/tmp && ${q(BIN)} ${resolution.confArgs} shell 2>&1 | tee ${q(SHELL_LOG)}"
        var process: ShellProcess? = null
        val out = StringBuilder()
        var ok = false
        var parked = false
        try {
            val p = ShizukuShell.start(cmd)
            process = p
            val pump = LinePump(p)
            while (System.currentTimeMillis() < deadline) {
                val line = pump.poll(200)
                if (line == null) {
                    val pct = (30 + ((System.currentTimeMillis() - startedAt) * 26 / 420_000L)).toInt().coerceIn(30, 56)
                    onProgress(pct, "Running shell exploit\u2026")
                    if (parked || !p.isAlive()) {
                        pump.drainTo(out, onLog)
                        break
                    }
                    continue
                }
                out.append(line).append('\n')
                onLog(line.trimEnd())
                if (line.contains("ROOT_SHELL_OK") ||
                    (line.contains("uid=0(root)") && line.contains("context="))
                ) {
                    ok = true
                    break
                }
                if (line.contains("cred writes landed, waking child")) {
                    continue
                }
                if (line.contains("parking without reap")) {
                    parked = true
                }
                val pct = (30 + ((System.currentTimeMillis() - startedAt) * 26 / 420_000L)).toInt().coerceIn(30, 56)
                onProgress(pct, "Running shell exploit\u2026")
            }
        } catch (t: Throwable) {
            onLog("[!] shell stage failed to start: ${t.message ?: t.javaClass.simpleName}")
            return TimerRunResult(
                TimerOutcome.FAILED, -1, "root shell failed\n${t.message ?: t.javaClass.simpleName}",
                profile = resolution.profileName, samsung = false,
            )
        }

        val p = process
        if (ok) {
            onLog("[+] Root shell ready (shell-domain uid 0)")
            p?.let { keptProcesses.add(it) }
        } else {
            onLog("[!] full shell-stage output: $SHELL_LOG")
            val text = out.toString().trim()
            val raw = if (System.currentTimeMillis() >= deadline) {
                text + "\n[timeout] still running after 420s - do not kill it, reboot to clean up"
            } else {
                text
            }
            val alive = p?.isAlive() == true
            val verdict = FailureClassifier.classify(raw, false)
            val msg = "exploit did not reach uid=0: " + shellStageFailure(raw)
            onLog("[-] $msg")
            logVerdict(verdict, onLog)
            p?.let { keptProcesses.add(it) }
            return TimerRunResult(
                outcome = if (alive || parked) TimerOutcome.PARKED else TimerOutcome.FAILED,
                rc = if (alive) -1 else (p?.let { runCatching { it.exitValue() }.getOrDefault(-1) } ?: -1),
                message = "root shell failed\n$msg",
                profile = resolution.profileName,
                samsung = false,
                ksuLoaded = false,
                verdict = verdict,
            )
        }

        // Root shell obtained: late-load the manager's KernelSU module via a
        // detached `timer fake` stage, supervised for up to 8 minutes.
        onLog("[*] root shell ready; loading KernelSU")
        onProgress(60, "Loading KernelSU\u2026")
        val ksu = loadKernelSu(resolution, onLog, onProgress)
        val stageLog = ksu.logText
        if (ksu.loaded) {
            val selinux = if (keepPermissive) {
                keepPermissiveNow(resolution.samsung, onLog)
            } else {
                "selinux=" + readSelinuxQuietly(stageLog)
            }
            onLog("[+] KernelSU active: $selinux")
            if (stageLog.isNotBlank()) onLog(tail(stageLog))
            val ksuMsg = "KernelSU active ($selinux)"
            val message = "root shell ready; $ksuMsg"
            if (softRestart) {
                onProgress(96, "Soft restarting Android\u2026")
                maybeSoftRestart(context, onLog)
            }
            return TimerRunResult(
                TimerOutcome.ROOTED, 0, message,
                profile = resolution.profileName, samsung = false, ksuLoaded = true,
                verdict = FailureClassifier.classify(stageLog, true),
            )
        }

        val verdict = FailureClassifier.classify(stageLog, false)
        val msg = "KernelSU failed: ${ksu.failure}"
        onLog("[-] root shell ready; $msg")
        logVerdict(verdict, onLog)
        val parkedFailure = ksu.failure.startsWith("the exploit parked") ||
            (stageLog.contains("parking without reap") && !ksu.loaded)
        return TimerRunResult(
            outcome = if (parkedFailure) TimerOutcome.PARKED else TimerOutcome.FAILED,
            rc = 1,
            message = "root shell ready; $msg",
            profile = resolution.profileName,
            samsung = false,
            ksuLoaded = false,
            verdict = verdict,
        )
    }

    private suspend fun loadKernelSu(
        resolution: ConfResolution,
        onLog: (String) -> Unit,
        onProgress: (Int, String) -> Unit,
    ): KsuLoadResult {
        val runStart = System.currentTimeMillis()
        var failure = "no attempt was made"
        var lastLog = ""
        var replant = false
        for (attempt in 1..KSU_ATTEMPTS) {
            if (attempt > 1) {
                if (System.currentTimeMillis() - runStart >= KSU_TOTAL_BUDGET_MS) {
                    failure = "out of time after ${KSU_TOTAL_BUDGET_MS / 60000} minutes of KernelSU attempts"
                    break
                }
                onLog("[*] KernelSU attempt $attempt: $failure; replanting ($attempt/$KSU_ATTEMPTS)\u2026")
                onProgress(60, "Retrying KernelSU ($attempt/$KSU_ATTEMPTS)\u2026")
            }
            val stage = runKsuStage(resolution, runStart, attempt, onLog, onProgress)
            lastLog = stage.logText
            if (stage.loaded) {
                return KsuLoadResult(true, "", stage.logText, false)
            }
            if (stage.logText.isNotBlank()) onLog(tail(stage.logText))
            failure = stage.failure
            replant = stage.replant
            if (!replant) break
        }
        return KsuLoadResult(false, failure, lastLog, replant)
    }

    private suspend fun runKsuStage(
        resolution: ConfResolution,
        runStart: Long,
        attempt: Int,
        onLog: (String) -> Unit,
        onProgress: (Int, String) -> Unit,
    ): KsuLoadResult {
        val stageStart = System.currentTimeMillis()
        val deadline = minOf(
            stageStart + KSU_STAGE_BUDGET_MS,
            maxOf(runStart + KSU_TOTAL_BUDGET_MS, stageStart + 60_000L),
        )
        onLog("[*] timer fake (attempt $attempt/$KSU_ATTEMPTS)")
        val startErr = startDetached(resolution.confArgs, "fake")
        if (startErr != null) {
            return KsuLoadResult(false, startErr, "", false)
        }
        var lastLog = readLog()
        var lastLength = lastLog.length
        var lastChange = System.currentTimeMillis()
        var lastLoggedLength = 0
        var sawLateLoad = false
        var lastProgressAt = 0L
        lastLog = emitNewLogLines(lastLog, lastLoggedLength, onLog)
        lastLoggedLength = lastLog.length

        fun result(loaded: Boolean, failure: String, replant: Boolean): KsuLoadResult =
            KsuLoadResult(loaded, failure, lastLog, replant)

        while (System.currentTimeMillis() < deadline) {
            delay(1_000L)
            val now = System.currentTimeMillis()
            val text = readLog()
            lastLog = text
            if (text.length > lastLoggedLength) {
                edgeLogLines(text.substring(lastLoggedLength), onLog)
                lastLoggedLength = text.length
            }
            if (!stageRunning()) {
                // `timer fake` parks on every path that reaches the plant, so
                // an exit is an abort — even when the log stayed empty.
                if (text.isEmpty()) {
                    return result(false, "the exploit exited before it planted anything", false)
                }
                val reason = FailureClassifier.abortReason(text)
                val why = reason ?: "the exploit exited before it planted anything"
                return result(false, why, false)
            }
            if (text.length != lastLength) {
                lastLength = text.length
                lastChange = now
            }
            if (text.contains("KSU_LOADED")) {
                if (ksuActive()) return result(true, "", false)
                return result(false, "the stage printed KSU_LOADED but su does not hand out u:r:ksu:s0", false)
            }
            if (text.contains("selinux write failed")) {
                return result(false, "the selinux stage missed its race", true)
            }
            if (text.contains("KSU_STALE")) {
                return result(false, "an old KernelSU module is still loaded", false)
            }
            if (text.contains("[ksu] ksud missing")) {
                return result(false, "no supported manager (KernelSU, KernelSU-Next, SukiSU, BakaSU)", false)
            }
            if (text.contains("KSU_MISSING")) {
                return result(false, "ksud late-load failed - see the [ksu] log lines", false)
            }
            if (text.contains("[ksu] late-load rc=0")) {
                sawLateLoad = true
            }
            if (text.contains("parking without reap")) {
                if (sawLateLoad && ksuActive()) return result(true, "", false)
                if (sawLateLoad) return result(false, "ksud finished but su is not available", false)
                return result(false, "the exploit parked before loading ksud", true)
            }
            if (sawLateLoad && now - lastChange > 5000L) {
                if (ksuActive()) return result(true, "", false)
                return result(false, "ksud late-load finished but su is not available", false)
            }
            if (now - lastProgressAt >= 5000L) {
                lastProgressAt = now
                val elapsed = (now - stageStart) / 1000
                val fraction = ((now - stageStart).toDouble() / KSU_STAGE_BUDGET_MS).coerceIn(0.0, 1.0)
                val pct = (62 + (fraction * 30).toInt()).coerceIn(62, 92)
                val suffix = if (attempt > 1) " ($attempt/$KSU_ATTEMPTS)" else ""
                onProgress(pct, "Loading KernelSU\u2026 ${elapsed}s$suffix")
            }
        }
        if (ksuActive()) return result(true, "", false)
        val quiet = System.currentTimeMillis() - lastChange
        val why = StringBuilder("the KernelSU stage did not finish in time")
        val copyNeeded = quiet >= KSU_STALL_MS
        if (copyNeeded) why.append(" (no output for ${quiet / 1000}s)")
        return result(false, why.toString(), copyNeeded)
    }

    private suspend fun startDetached(confArgs: String, mode: String): String? {
        val cmd = "cd /data/local/tmp && rm -f $STAGE_PID && " +
            "setsid /system/bin/sh -c 'echo \$\$ > $STAGE_PID; exec \"\$0\" \"\$@\"' " +
            "$BIN $confArgs $mode >$LOG 2>&1 </dev/null &"
        return try {
            val out = ShizukuShell.run(cmd, 15_000L)
            if (!out.ok) {
                "start failed: ${out.text.trim().ifEmpty { "rc=${out.rc}" }}"
            } else {
                // Give the detached stage time to record its pid / refuse early.
                delay(2_000L)
                null
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            "start failed: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private suspend fun stageRunning(): Boolean {
        val cmd = "if [ -r ${q(STAGE_PID)} ]; then " +
            "if read -r p < ${q(STAGE_PID)} 2>/dev/null && [ -n \"\$p\" ]; then " +
            "case \"\$p\" in *[!0-9]*) echo UNKNOWN;; *) " +
            "if [ \"\$p\" -le 0 ]; then echo UNKNOWN; " +
            "elif kill -0 \"\$p\" 2>/dev/null || [ -d \"/proc/\$p\" ]; then echo RUNNING; " +
            "else echo DEAD; fi;; esac; " +
            "else echo UNKNOWN; fi; else echo UNKNOWN; fi"
        val out = ShizukuShell.run(cmd, 10_000L)
        if (out.timedOut) return true
        return !out.text.contains("DEAD")
    }

    private suspend fun readLog(): String {
        val out = ShizukuShell.run("cat ${q(LOG)} 2>/dev/null", 15_000L)
        return out.text.take(MAX_OUTPUT)
    }

    private suspend fun ksuActive(): Boolean {
        for (i in 0 until 10) {
            if (suActiveOnce()) return true
            delay(1_000L)
        }
        return false
    }

    // ------------------------------------------------------------------
    // Samsung flow: foreground fake chain, poll su
    // ------------------------------------------------------------------

    private suspend fun runSamsung(
        context: Context,
        resolution: ConfResolution,
        release: String,
        pageSize: Long,
        softRestart: Boolean,
        onLog: (String) -> Unit,
        onProgress: (Int, String) -> Unit,
    ): TimerRunResult {
        onLog("[*] samsung chain: timer fake")
        onProgress(34, "Running Samsung chain\u2026")
        val startedAt = System.currentTimeMillis()
        val cmd = "cd /data/local/tmp && ${q(BIN)} ${resolution.confArgs} fake 2>&1 | tee ${q(SHELL_LOG)}"
        var process: ShellProcess? = null
        val out = StringBuilder()
        var ok = false
        try {
            val p = ShizukuShell.start(cmd)
            process = p
            val pump = LinePump(p)
            val deadline = startedAt + 300_000L
            var nextProbe = startedAt + 60_000L
            while (System.currentTimeMillis() < deadline) {
                val line = pump.poll(500)
                val now = System.currentTimeMillis()
                if (line != null) {
                    out.append(line).append('\n')
                    onLog(line.trimEnd())
                }
                val moduleLine = line != null && (
                    line.contains("KSU_LOADED") ||
                        line.contains("module live") ||
                        line.contains("parking without reap")
                    )
                if (moduleLine || now >= nextProbe) {
                    if (suActiveOnce()) {
                        ok = true
                        break
                    }
                    nextProbe = now + 15_000L
                }
                if (line == null && !p.isAlive() && pump.isEmpty()) {
                    break
                }
                if (line != null) {
                    val fraction = ((now - startedAt).toDouble() / 300_000.0).coerceIn(0.0, 1.0)
                    onProgress((34 + (fraction * 56).toInt()).coerceIn(34, 88), "Running Samsung chain\u2026")
                }
            }
        } catch (t: Throwable) {
            onLog("[!] samsung chain failed to start: ${t.message ?: t.javaClass.simpleName}")
            return TimerRunResult(
                TimerOutcome.FAILED, -1, "openRoot failed: ${t.message ?: t.javaClass.simpleName}",
                profile = resolution.profileName, samsung = true,
            )
        }
        val p = process
        if (!ok && suActiveOnce()) ok = true
        if (ok) {
            p?.let { keptProcesses.add(it) }
            val state = ShizukuShell.run("getenforce 2>/dev/null", 5_000L).text.trim().ifEmpty { "unknown" }
            onLog("[+] samsung chain ready: KernelSU active (selinux=$state)")
            onProgress(94, "KernelSU active")
            if (softRestart) {
                onProgress(96, "Soft restarting Android\u2026")
                maybeSoftRestart(context, onLog)
            }
            return TimerRunResult(
                TimerOutcome.ROOTED, 0,
                "root shell ready; KernelSU active (selinux=$state)",
                profile = resolution.profileName,
                samsung = true,
                ksuLoaded = true,
                verdict = FailureClassifier.classify(out.toString(), true),
            )
        }
        p?.let { keptProcesses.add(it) }
        val text = out.toString().trim()
        val raw = if (System.currentTimeMillis() >= startedAt + 300_000L) {
            text + "\n[timeout] still running after 300s - do not kill it, reboot to clean up"
        } else {
            text
        }
        val alive = p?.isAlive() == true
        val verdict = FailureClassifier.classify(raw, false)
        val msg = "exploit did not reach uid=0: " + shellStageFailure(raw)
        onLog("[!] full shell-stage output: $SHELL_LOG")
        onLog("[-] $msg")
        logVerdict(verdict, onLog)
        return TimerRunResult(
            outcome = if (alive) TimerOutcome.PARKED else TimerOutcome.FAILED,
            rc = if (alive) -1 else (p?.let { runCatching { it.exitValue() }.getOrDefault(-1) } ?: -1),
            message = "root shell failed\n$msg",
            profile = resolution.profileName,
            samsung = true,
            ksuLoaded = false,
            verdict = verdict,
        )
    }

    // ------------------------------------------------------------------
    // SELinux / su / exec helpers
    // ------------------------------------------------------------------

    private suspend fun suActiveOnce(): Boolean {
        val out = ShizukuShell.run("/system/bin/su -c id 2>/dev/null", 3_000L)
        return out.text.contains("u:r:ksu:s0")
    }

    private suspend fun keepPermissiveNow(samsung: Boolean, onLog: (String) -> Unit): String {
        if (samsung) return "selinux=left to ksud (Samsung mode)"
        var state = "unknown"
        ShizukuShell.run(
            "printf '%s\\n' ${q("start " + System.currentTimeMillis())} > ${q(KSU_ENFORCE_LOG)}",
            5_000L,
        )
        for (i in 0 until 12) {
            delay(1_000L)
            ShizukuShell.run("/system/bin/su -c 'setenforce 0' >/dev/null 2>&1", 8_000L)
            state = ShizukuShell.run("getenforce 2>/dev/null", 5_000L).text.trim().ifEmpty { "unknown" }
            ShizukuShell.run(
                "printf '%s\\n' ${q("attempt=${i + 1} enforce=$state")} >> ${q(KSU_ENFORCE_LOG)}",
                5_000L,
            )
            if (state == "Permissive") {
                return "selinux=$state (after ${i + 1}s)"
            }
        }
        return "selinux=$state"
    }

    private suspend fun readSelinuxQuietly(stageLog: String): String {
        for (line in stageLog.lineSequence()) {
            if (line.startsWith("selinux=")) return line.substring("selinux=".length).trim()
        }
        val state = ShizukuShell.run("getenforce 2>/dev/null", 5_000L).text.trim()
        return state.ifEmpty { "unknown" }
    }

    /** Mirrors UserService.execRoot: command over the interactive shell stdin. */
    private suspend fun execRoot(cmd: String, process: ShellProcess?, pump: LinePump?): String {
        if (process == null || pump == null || !process.isAlive()) return "root shell not open"
        return try {
            process.outputStream.write((cmd + " 2>&1\necho __END__\n").toByteArray(Charsets.UTF_8))
            process.outputStream.flush()
            val sb = StringBuilder()
            val deadline = System.currentTimeMillis() + 30_000L
            while (System.currentTimeMillis() < deadline) {
                val line = pump.poll(200) ?: continue
                if (line == "__END__") break
                sb.append(line).append('\n')
            }
            sb.toString()
        } catch (t: Throwable) {
            "execRoot failed: ${t.message ?: t.javaClass.simpleName}"
        }
    }

    /** Mirrors UserService.execViaSu: write a script, run it through KSU su. */
    private suspend fun execViaSu(cmd: String): String {
        return try {
            val script = "#!/system/bin/sh\ncd /\n$cmd\n"
            ShizukuStage.stageBytes(script.toByteArray(Charsets.UTF_8), SU_CMD, "root command", "755")
            val out = ShizukuShell.run(
                "/system/bin/su -c ${q("sh $SU_CMD")}",
                120_000L,
            )
            when {
                out.timedOut -> "execRoot failed: timeout"
                out.rc < 0 && out.text.isBlank() -> "execRoot failed: error"
                else -> out.text
            }
        } catch (t: Throwable) {
            "execRoot failed: ${t.message ?: t.javaClass.simpleName}"
        }
    }

    // ------------------------------------------------------------------
    // Soft restart (KernelSU 3.x soft-reboot)
    // ------------------------------------------------------------------

    private suspend fun maybeSoftRestart(context: Context, onLog: (String) -> Unit) {
        if (!claimSoftRestart(context)) {
            onLog("[*] soft restart already done this boot")
            return
        }
        onLog("[*] soft restart: requesting userspace restart")
        try {
            val result = softRestartNow()
            onLog("[*] soft restart: $result")
            if (result.startsWith("soft restart unavailable") || result.startsWith("soft restart failed")) {
                releaseSoftRestart(context)
            }
        } catch (t: Throwable) {
            onLog("[!] soft restart call ended: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    private suspend fun softRestartNow(): String {
        val ksud = findKsud()
        if (ksud == null) return "soft restart unavailable: no ksud found (is KernelSU loaded?)"
        val help = ShizukuShell.run(
            "/system/bin/su -c ${q("$ksud soft-reboot --help")} >/dev/null 2>&1",
            15_000L,
        )
        if (help.rc != 0) return "soft restart unavailable: $ksud has no soft-reboot subcommand"
        val before = probeBootState()
        try {
            // Stop Samsung's bootchecker (class late_start, oneshot) if still alive from boot;
            // `ksud soft-reboot` only stops class main, so a stale bootchecker waking up while
            // `sys.boot_completed=0` and `bootanim` is running sets `bootchecker_timeout` and
            // triggers a staged Google Mainline rollback + hard reboot.
            val softRebootCmd =
                "if [ \"\$(getprop init.svc.bootchecker 2>/dev/null)\" = running ]; then " +
                    "setprop ctl.stop bootchecker 2>/dev/null || true; " +
                    "i=0; while [ \$i -lt 20 ] && [ \"\$(getprop init.svc.bootchecker 2>/dev/null)\" = running ]; do " +
                    "sleep 0.1 2>/dev/null || sleep 1; i=\$((i+1)); done; " +
                    "fi; $ksud soft-reboot"
            val cmd = "cd / && setsid /system/bin/su -c ${q(softRebootCmd)} " +
                ">${q(SOFT_RESTART_LOG)} 2>&1 </dev/null &"
            ShizukuShell.run(cmd, 10_000L)
        } catch (t: Throwable) {
            return "soft restart failed: ${t.message ?: t.javaClass.simpleName}"
        }
        for (i in 0 until 40) {
            val now = probeBootState()
            if (now != before && !now.startsWith("error")) return "soft restart started"
            delay(250L)
        }
        return "soft restart command sent (see $SOFT_RESTART_LOG)"
    }

    private suspend fun probeBootState(): String {
        val out = ShizukuShell.run("getprop sys.boot_completed; pidof system_server", 3_000L)
        if (out.timedOut) return "timeout"
        if (out.rc < 0 && out.text.isBlank()) return "error"
        return out.text.trim().replace("\r", "").replace('\n', '/')
    }

    private suspend fun findKsud(): String? {
        val out = ShizukuShell.run(
            "/system/bin/su -c 'command -v ksud || " +
                "ls /data/adb/ksud /data/adb/ksu/bin/ksud 2>/dev/null | head -n1'",
            15_000L,
        ).text
        for (line in out.split("\n")) {
            val path = line.trim()
            if (path.startsWith("/") && !path.contains(" ")) return path
        }
        return null
    }

    private fun claimSoftRestart(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val boot = bootIdentity()
        if (prefs.getString(KEY_SOFT_RESTART_BOOT, null) == boot) return false
        prefs.edit().putString(KEY_SOFT_RESTART_BOOT, boot).apply()
        return true
    }

    private fun releaseSoftRestart(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_SOFT_RESTART_BOOT, null) == bootIdentity()) {
            prefs.edit().remove(KEY_SOFT_RESTART_BOOT).apply()
        }
    }

    private fun chainAttemptedThisBoot(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CHAIN_BOOT, null) == bootIdentity()

    private fun markChainAttempted(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_CHAIN_BOOT, bootIdentity()).apply()
    }

    private fun bootIdentity(): String {
        val fromKernel = runCatching {
            java.io.File("/proc/sys/kernel/random/boot_id").readText().trim()
        }.getOrNull()
        if (!fromKernel.isNullOrEmpty()) return fromKernel
        return ((System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime()) / 30000L).toString()
    }

    // ------------------------------------------------------------------
    // Asset / probe / text helpers
    // ------------------------------------------------------------------

    private fun oldBinaryMessage(): String =
        "BREAKING CHANGE: the installed timer is too old for this app.\n" +
            "It does not understand --conf, so it cannot be given a kernel\n" +
            "profile. Press \"Download exploit\" (or Prepare) to reinstall\n" +
            "the current timer, then try again."

    private fun listConfAssets(context: Context): List<ConfAsset> {
        val out = ArrayList<ConfAsset>()
        val root = runCatching { context.assets.list(ASSET_CONF_ROOT)?.toList().orEmpty() }.getOrDefault(emptyList())
        for (name in root.sorted()) {
            if (name.endsWith(".conf")) {
                out.add(ConfAsset(name, "generic", "$ASSET_CONF_ROOT/$name"))
            }
        }
        for ((dir, kind) in listOf(DIRTY_CONF_SUBDIR to "dirty", SAMSUNG_CONF_SUBDIR to "samsung")) {
            val names = runCatching {
                context.assets.list("$ASSET_CONF_ROOT/$dir")?.toList().orEmpty()
            }.getOrDefault(emptyList())
                .filter { it.endsWith(".conf") }
                .sorted()
            for (name in names) {
                out.add(ConfAsset("$dir/$name", kind, "$ASSET_CONF_ROOT/$dir/$name"))
            }
        }
        return out
    }

    private fun loadLocalConfs(context: Context): List<LocalConf> {
        val out = ArrayList<LocalConf>()
        for (asset in listConfAssets(context)) {
            val text = runCatching {
                context.assets.open(asset.assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.getOrNull() ?: continue
            out.add(LocalConf(asset.rel, asset.kind, text, ProfileRules.fieldsFromText(text)))
        }
        return out
    }

    private fun findAutomatic(
        entries: List<LocalConf>,
        samsungMode: Boolean,
        release: String,
        pageSize: Long,
        model: String,
        androidRelease: String,
        sdkInt: Int,
    ): LocalConf? {
        val dirs = if (samsungMode) {
            listOf("samsung")
        } else {
            listOf("generic", "dirty")
        }
        var best: LocalConf? = null
        var bestRank = Int.MAX_VALUE
        for (kind in dirs) {
            for (entry in entries.filter { it.kind == kind }.sortedBy { it.rel.substringAfterLast('/') }) {
                val rank = ProfileRules.matchRank(
                    entry.fields, entry.kind, release, pageSize, samsungMode, model, androidRelease, sdkInt,
                )
                if (rank == ProfileRules.RANK_NONE) continue
                if (rank < bestRank) {
                    best = entry
                    bestRank = rank
                }
            }
        }
        return best
    }

    private fun kernelIdentity(): Pair<String, Long> {
        val release = runCatching { Os.uname().release }.getOrNull()?.takeIf { it.isNotBlank() } ?: "unknown"
        val pageSize = runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrDefault(0L)
        return release to pageSize
    }

    private fun deviceIdentity(): Triple<String, String, Int> =
        Triple(Build.MODEL ?: "", Build.VERSION.RELEASE ?: "", Build.VERSION.SDK_INT)

    private suspend fun probeBinary(): BinaryProbe {
        val exists = ShizukuShell.run(
            "test -f ${q(BIN)} && echo YES || echo NO",
            10_000L,
        ).text.contains("YES")
        if (!exists) return BinaryProbe(false, false, false, false)
        val bytes = readRemoteBytes(BIN) ?: return BinaryProbe(false, false, false, false)
        return probeBytes(bytes)
    }

    private fun probeBytes(bytes: ByteArray): BinaryProbe {
        val text = String(bytes, Charsets.ISO_8859_1)
        return BinaryProbe(
            readable = true,
            protocol = text.contains(PROTOCOL_MARKER),
            samsung = text.contains(SAMSUNG_MARKER),
            force = text.contains(FORCE_MARKER),
        )
    }

    private suspend fun readRemoteBytes(path: String, maxBytes: Int = 16 * 1024 * 1024): ByteArray? {
        var process: ShellProcess? = null
        return try {
            val p = ShizukuShell.start("cat ${q(path)} 2>/dev/null")
            process = p
            val buf = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(65536)
            var total = 0
            p.inputStream.use { input ->
                while (total < maxBytes) {
                    val n = input.read(chunk, 0, minOf(chunk.size, maxBytes - total))
                    if (n <= 0) break
                    buf.write(chunk, 0, n)
                    total += n
                }
            }
            val finished = p.waitFor(15_000L, TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching { p.destroy() }
                null
            } else {
                val rc = runCatching { p.exitValue() }.getOrDefault(-1)
                if (rc == 0) buf.toByteArray() else null
            }
        } catch (_: Throwable) {
            runCatching { process?.destroy() }
            null
        }
    }

    private fun shellStageFailure(output: String): String {
        if (output.contains("no successful plant") || output.contains("exhausted retries")) {
            return "the exploit could not plant in any of its attempts;" +
                " reboot to retry (details: $SHELL_LOG)"
        }
        if (output.contains("bad base") || output.contains("victim not captured")) {
            return "the exploit could not locate the timer slab;" +
                " reboot to retry (details: $SHELL_LOG)"
        }
        return tail(output) + " (details: $SHELL_LOG)"
    }

    private fun tail(output: String): String {
        val trimmed = output.trim()
        return if (trimmed.length <= 400) trimmed else "..." + trimmed.substring(trimmed.length - 400)
    }

    private fun logVerdict(v: FailureClassifier.Verdict, onLog: (String) -> Unit) {
        if (v.ok) return
        onLog(
            "[Diagnosis] ${v.primary} (${v.certaintyName()})" +
                (if (v.real) " \u00b7 confirmed" else " \u00b7 racy") +
                ": ${v.why}",
        )
    }

    private fun emitNewLogLines(text: String, already: Int, onLog: (String) -> Unit): String {
        if (text.length > already) edgeLogLines(text.substring(already), onLog)
        return text
    }

    private fun edgeLogLines(delta: String, onLog: (String) -> Unit) {
        for (line in delta.split("\n")) {
            val clean = line.trimEnd()
            if (clean.isNotEmpty()) onLog(clean)
        }
    }

    private fun packageInfo(pm: PackageManager, pkg: String): PackageInfo? = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkg, 0)
        }
    }.getOrNull()

    private fun installedOtherManager(pm: PackageManager): String? {
        for (pkg in OTHER_KSU_MANAGERS) {
            val pi = packageInfo(pm, pkg) ?: continue
            val version = pi.versionName
            return pkg + (if (version == null) "" else " $version")
        }
        return null
    }

    private fun q(value: String): String = ShizukuShell.shellQuote(value)

    /** Background line pump over a ShellProcess stdout. */
    private class LinePump(process: Process) {
        private val queue = LinkedBlockingQueue<String>()
        @Volatile private var eof = false

        init {
            Thread({
                try {
                    BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            queue.offer(line)
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    eof = true
                }
            }, "uniroot-timer-pump").apply { isDaemon = true }.start()
        }

        fun poll(timeoutMs: Long): String? = queue.poll(timeoutMs, TimeUnit.MILLISECONDS)

        fun isEmpty(): Boolean = queue.isEmpty() && eof

        fun drainTo(out: StringBuilder, onLog: (String) -> Unit) {
            while (true) {
                val rest = queue.poll() ?: break
                out.append(rest).append('\n')
                onLog(rest.trimEnd())
            }
        }
    }
}
