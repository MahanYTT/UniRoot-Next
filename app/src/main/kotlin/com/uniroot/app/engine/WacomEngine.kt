package com.uniroot.app.engine

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class WacomOutcome { ROOTED, PARKED, FAILED }

data class WacomRunResult(val outcome: WacomOutcome, val rc: Int, val message: String)

data class WacomProfileOption(val id: String, val release: String, val label: String)

/**
 * Wacom HID (CVE-2026-99491) engine. Stages the bundled payload into
 * /data/local/tmp/cve98260 through Shizuku (shell uid 2000), runs run.sh with
 * CVE_EXPLOIT_MODE=99491, streams output, and restarts the selected KernelSU
 * manager when root comes up.
 */
object WacomEngine {

    const val WORK = "/data/local/tmp/cve98260"

    private const val ASSET_ROOT = "wacom"
    private const val PROFILES_DIR = "99491-profiles"
    private const val ASSET_PROFILES = "$ASSET_ROOT/$PROFILES_DIR"
    private const val GENERIC_SYMS = "99491_ko-syms.txt"
    private const val DEPLOY_PARALLEL = 4
    private const val RUN_TIMEOUT_MS = 5 * 60 * 1000L

    /** Root-level payload files we are allowed to stage (upstream-only files excluded). */
    private val ROOT_ASSETS = listOf(
        "run.sh",
        "run_99491.sh",
        "s26u_99491",
        "99491_ko-syms.txt",
        "99491_ksu_module.bin",
        "99491_ksu_module_5.15.bin",
        "99491_ksu_module_6.1.bin",
        "99491_ksu_module_6.6.bin",
        "99491_ksu_module_6.12_wrecks.bin",
        "99491_ksu_module_6.18.bin",
    )

    private val REQUIRED_ASSETS = listOf(
        "run.sh",
        "run_99491.sh",
        "s26u_99491",
        "99491_ko-syms.txt",
        "99491_ksu_module.bin",
    )

    private val EXECUTABLE_ASSETS = listOf("run.sh", "s26u_99491", "run_99491.sh")

    /** Scripts, symbol tables and profiles must reach the device with LF endings. */
    private fun isTextAsset(name: String): Boolean =
        name.endsWith(".sh") || name.endsWith(".txt") || name.endsWith(".profile") ||
            name.startsWith("$PROFILES_DIR/")

    // ---------------------------------------------------------------------
    // Asset discovery
    // ---------------------------------------------------------------------

    fun listProfiles(context: Context): List<WacomProfileOption> {
        val entries = runCatching { context.assets.list(ASSET_PROFILES) }.getOrNull().orEmpty()
        val options = ArrayList<WacomProfileOption>()
        for (entry in entries) {
            if (!entry.endsWith(".profile")) continue
            val id = entry.removeSuffix(".profile")
            if (id.isBlank()) continue
            val release = readProfileRelease(context, "$ASSET_PROFILES/$entry").orEmpty()
            val label = if (release.isNotBlank()) "$id · $release" else id
            options += WacomProfileOption(id = id, release = release, label = label)
        }
        return options.sortedBy { it.id }
    }

    fun stagedAssetNames(context: Context): List<String> {
        val names = linkedSetOf<String>()
        val rootEntries = runCatching { context.assets.list(ASSET_ROOT) }.getOrNull().orEmpty().toSet()
        for (name in ROOT_ASSETS) {
            if (name in rootEntries) names += name
        }
        val profileEntries = runCatching { context.assets.list(ASSET_PROFILES) }.getOrNull().orEmpty()
        for (entry in profileEntries) {
            if (entry.endsWith(".profile") || entry.endsWith(".ko-syms.txt")) {
                names += "$PROFILES_DIR/$entry"
            }
        }
        return names.sorted()
    }

    private fun readProfileRelease(context: Context, assetPath: String): String? = runCatching {
        context.assets.open(assetPath).bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.map { it.trimStart('\uFEFF') }
                .firstOrNull { it.startsWith("release=") }
                ?.removePrefix("release=")
                ?.trim()
        }?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun matchingProfileSyms(context: Context, kernelRelease: String): List<String> {
        val entries = runCatching { context.assets.list(ASSET_PROFILES) }.getOrNull().orEmpty()
        val matches = ArrayList<String>()
        for (entry in entries) {
            if (!entry.endsWith(".ko-syms.txt")) continue
            val header = runCatching {
                context.assets.open("$ASSET_PROFILES/$entry").bufferedReader(Charsets.UTF_8).useLines { lines ->
                    lines.map { it.trimStart('\uFEFF').trim() }
                        .firstOrNull { it.startsWith("# kernel_release:") }
                        ?.removePrefix("# kernel_release:")
                        ?.trim()
                }
            }.getOrNull()
            if (!header.isNullOrEmpty() && header == kernelRelease) {
                matches += entry
            }
        }
        return matches.sorted()
    }

    // ---------------------------------------------------------------------
    // Deploy
    // ---------------------------------------------------------------------

    suspend fun deploy(context: Context, onLog: (String) -> Unit = {}): Boolean =
        withContext(Dispatchers.IO) {
            deployInternal(context, onLog, null)
        }

    private suspend fun deployInternal(
        context: Context,
        onLog: (String) -> Unit,
        onProgress: ((Int, String) -> Unit)?,
    ): Boolean {
        val log: (String) -> Unit = { msg -> if (msg.isNotEmpty()) onLog(msg) }
        val unavailable = ShizukuShell.unavailableReason()
        if (unavailable != null) {
            log("[!] $unavailable")
            return false
        }
        return try {
            val names = stagedAssetNames(context)
            if (names.isEmpty()) {
                log("[!] No Wacom payload assets found in APK")
                return false
            }
            val missingRequired = REQUIRED_ASSETS.filter { it !in names }
            if (missingRequired.isNotEmpty()) {
                log("[!] Missing required Wacom assets: ${missingRequired.joinToString(", ")}")
                return false
            }

            onProgress?.invoke(10, "Deploying payload…")
            log("[*] Deploying ${names.size} Wacom payload assets to $WORK…")
            val mkdir = ShizukuShell.run("mkdir -p ${ShizukuShell.shellQuote(WORK)}", 20_000L)
            if (!mkdir.ok) {
                log("[!] Cannot create $WORK (${mkdir.text.trim().ifEmpty { "rc=${mkdir.rc}" }})")
                return false
            }

            onProgress?.invoke(12, "Checking payload…")
            val remoteHashes = ShizukuStage.remoteHashes(WORK, names)
            val pending = ArrayList<String>()
            var skipped = 0
            for (name in names) {
                val assetPath = "$ASSET_ROOT/$name"
                val localHash = ShizukuStage.localAssetSha256(context, assetPath, normalizeLf = isTextAsset(name))
                if (localHash == null) {
                    log("[!] Cannot read packaged asset $assetPath")
                    return false
                }
                if (remoteHashes[name] == localHash) skipped++ else pending += name
            }

            if (pending.isEmpty()) {
                log("[+] Payload up to date ($skipped unchanged)")
            } else {
                if (pending.any { it.startsWith("$PROFILES_DIR/") }) {
                    val profileDir = "$WORK/$PROFILES_DIR"
                    val r = ShizukuShell.run("mkdir -p ${ShizukuShell.shellQuote(profileDir)}", 20_000L)
                    if (!r.ok) {
                        log("[!] Cannot create $profileDir (${r.text.trim().ifEmpty { "rc=${r.rc}" }})")
                        return false
                    }
                }
                var staged = 0
                for (chunk in pending.chunked(DEPLOY_PARALLEL)) {
                    coroutineScope {
                        chunk.map { name ->
                            async(Dispatchers.IO) {
                                ShizukuStage.stageAsset(
                                    context = context,
                                    assetPath = "$ASSET_ROOT/$name",
                                    dst = "$WORK/$name",
                                    mode = "755",
                                    normalizeLf = isTextAsset(name),
                                )
                            }
                        }.awaitAll()
                    }
                    staged += chunk.size
                    val pct = (15 + (20 * staged / pending.size)).coerceAtMost(34)
                    onProgress?.invoke(pct, "Deploying payload… $staged/${pending.size}")
                }
                log("[+] Staged ${pending.size} assets ($skipped unchanged)")
            }

            // Always enforce executable bits, even when every hash was unchanged.
            val chmodTargets = EXECUTABLE_ASSETS.joinToString(" ") {
                ShizukuShell.shellQuote("$WORK/$it")
            }
            val chmod = ShizukuShell.run("chmod 755 $chmodTargets", 20_000L)
            if (!chmod.ok) {
                log("[!] chmod 755 on Wacom launchers failed (rc=${chmod.rc}) ${chmod.text.trim()}")
                return false
            }

            val krelOut = ShizukuShell.run("uname -r", 15_000L)
            val krel = firstNonBlankLine(krelOut.text)
            if (krel.isEmpty()) {
                log("[!] uname -r failed (${krelOut.text.trim().ifEmpty { "rc=${krelOut.rc}" }})")
                return false
            }
            val kverOut = ShizukuShell.run("uname -v", 15_000L)
            val kver = firstNonBlankLine(kverOut.text)
            log("[*] Kernel release: $krel")
            log("[*] Kernel build: ${kver.ifEmpty { "unknown" }}")

            if (!validateSymbolTable(context, krel, log)) {
                log("[!] Deploy failed: no usable symbol table for $krel")
                return false
            }

            log("[+] Deploy complete (${names.size} assets in $WORK)")
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            log("[!] Deploy failed: ${e.message ?: e.javaClass.simpleName}")
            false
        }
    }

    private suspend fun validateSymbolTable(
        context: Context,
        kernelRelease: String,
        log: (String) -> Unit,
    ): Boolean {
        val genericPath = "$WORK/$GENERIC_SYMS"
        if (!fileReadable(genericPath)) {
            log("[!] Missing or unreadable symbol table: $genericPath")
            return false
        }
        val profileMatches = matchingProfileSyms(context, kernelRelease)
        for (entry in profileMatches) {
            val relative = "$PROFILES_DIR/$entry"
            if (fileReadable("$WORK/$relative")) {
                log("Symbol table ready ($relative)")
                return true
            }
        }
        val fallback = closestProfileSyms(context, kernelRelease)
        if (fallback != null) {
            val relative = "$PROFILES_DIR/$fallback"
            if (fileReadable("$WORK/$relative")) {
                log("[*] No exact profile for $kernelRelease; using kernel-version fallback $relative")
                log("Symbol table ready ($relative)")
                return true
            }
        }
        log("[*] No exact profile symbol table for $kernelRelease; using generic $GENERIC_SYMS")
        log("Symbol table ready ($GENERIC_SYMS)")
        return true
    }

    /** Kernel version + Android release prefix, mirroring the binary fallback. */
    private fun kernelVersionPrefix(release: String): String {
        val first = release.substringBefore('-')
        if (!release.contains('-')) return first
        val rest = release.substringAfter('-')
        return "$first-${rest.substringBefore('-')}"
    }

    private fun commonPrefixLength(a: String, b: String): Int {
        val limit = minOf(a.length, b.length)
        var i = 0
        while (i < limit && a[i] == b[i]) i++
        return i
    }

    /** Profile syms with the same kernel-version prefix and longest common prefix. */
    private fun closestProfileSyms(context: Context, kernelRelease: String): String? {
        val entries = runCatching { context.assets.list(ASSET_PROFILES) }.getOrNull().orEmpty()
            .filter { it.endsWith(".ko-syms.txt") }.sorted()
        val wantPrefix = kernelVersionPrefix(kernelRelease)
        var best: String? = null
        var bestLen = -1
        for (entry in entries) {
            val header = runCatching {
                context.assets.open("$ASSET_PROFILES/$entry").bufferedReader(Charsets.UTF_8).useLines { lines ->
                    lines.map { it.trimStart('\uFEFF').trim() }
                        .firstOrNull { it.startsWith("# kernel_release:") }
                        ?.removePrefix("# kernel_release:")
                        ?.trim()
                }
            }.getOrNull()
            if (header.isNullOrEmpty()) continue
            if (kernelVersionPrefix(header) != wantPrefix) continue
            val len = commonPrefixLength(kernelRelease, header)
            if (len > bestLen) {
                best = entry
                bestLen = len
            }
        }
        return best
    }

    private suspend fun fileReadable(path: String): Boolean {
        val out = ShizukuShell.run(
            "test -r ${ShizukuShell.shellQuote(path)} && echo OK || echo MISSING",
            15_000L,
        )
        return out.ok && out.text.lineSequence().any { it.trim() == "OK" }
    }

    private fun firstNonBlankLine(text: String): String =
        text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()

    // ---------------------------------------------------------------------
    // Run
    // ---------------------------------------------------------------------

    suspend fun run(
        context: Context,
        manager: SuManager?,
        profileOverride: String,
        disableModules: Boolean,
        onLog: (String) -> Unit,
        onProgress: (Int, String) -> Unit,
    ): WacomRunResult = withContext(Dispatchers.IO) {
        try {
            runInternal(context, manager, profileOverride, disableModules, onLog, onProgress)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val msg = "Exploit failed: ${e.message ?: e.javaClass.simpleName}"
            onLog("[!] $msg")
            onProgress(98, "Wacom exploit failed")
            WacomRunResult(WacomOutcome.FAILED, -1, msg)
        }
    }

    private suspend fun runInternal(
        context: Context,
        manager: SuManager?,
        profileOverride: String,
        disableModules: Boolean,
        onLog: (String) -> Unit,
        onProgress: (Int, String) -> Unit,
    ): WacomRunResult {
        val log: (String) -> Unit = { msg -> if (msg.isNotEmpty()) onLog(msg) }

        onProgress(5, "Checking Shizuku…")
        val unavailable = ShizukuShell.unavailableReason()
        if (unavailable != null) {
            log("[!] $unavailable")
            onProgress(98, "Wacom exploit failed")
            return WacomRunResult(WacomOutcome.FAILED, -1, unavailable)
        }

        log("[Device] ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        log("[Device] Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        log("[Engine] Wacom HID CVE-2026-99491 [BETA / experimental — untested]")
        log("[Engine] Report issues: https://github.com/MahanYTT/UniRoot-Next/issues")
        log("[Engine] Work directory: $WORK")

        if (manager == null || manager.packageName.isBlank()) {
            log("[!] No KernelSU manager selected")
            onProgress(98, "Wacom exploit failed")
            return WacomRunResult(WacomOutcome.FAILED, -1, "No KernelSU manager selected")
        }
        val managerPkg = manager.packageName.trim()
        val managerLabel = manager.label.ifBlank { managerPkg }
        val versionPart = buildString {
            if (manager.versionName.isNotBlank()) append(" v${manager.versionName}")
            if (manager.versionCode != 0L) append(" (${manager.versionCode})")
        }
        log("[Manager] $managerLabel · $managerPkg$versionPart")

        val requestedOverride = profileOverride.trim()
        val wantsOverride = requestedOverride.isNotEmpty() &&
            !requestedOverride.equals("auto", ignoreCase = true)
        var validOverride: String? = null
        if (wantsOverride) {
            if (listProfiles(context).any { it.id == requestedOverride }) {
                validOverride = requestedOverride
                log("[*] Wacom profile override: $requestedOverride")
            } else {
                log("[!] Unknown Wacom profile override $requestedOverride — using automatic")
            }
        } else {
            log("[*] Wacom profile: automatic")
        }

        onProgress(10, "Deploying payload…")
        val deployed = deployInternal(
            context = context,
            onLog = log,
            onProgress = { pct, stage -> onProgress(pct, stage) },
        )
        if (!deployed) {
            onProgress(98, "Wacom exploit failed")
            return WacomRunResult(WacomOutcome.FAILED, -1, "Deploy failed")
        }
        onProgress(35, "Payload ready")

        val env = LinkedHashMap<String, String>()
        env["CVE_EXPLOIT_MODE"] = "99491"
        env["CVE_KSU_MANAGER"] = managerPkg
        val managerUid = SuManagers.uid(context, managerPkg)
        if (managerUid != null) {
            val appId = managerUid % 100000
            env["CVE_KSU_MANAGER_APPID"] = appId.toString()
            log("[Manager] uid=$managerUid appid=$appId")
        }
        val managerLib = SuManagers.ksudLib(context, managerPkg)
        if (managerLib != null) {
            env["CVE_KSU_MANAGER_LIB"] = managerLib
            log("[Manager] libksud=$managerLib")
        }
        if (disableModules) {
            env["CVE_KSU_DISABLE_MODULES"] = "1"
            log("[*] Modules will be disabled for this boot")
        }
        validOverride?.let { env["CVE99491_RELEASE"] = it }

        onProgress(50, "Running Wacom HID exploit…")
        log("[*] Starting Wacom HID exploit…")
        val cmd = "cd ${ShizukuShell.shellQuote(WORK)} || exit 9; " +
            "sh run.sh ${ShizukuShell.shellQuote("$WORK/s26u_99491")} 2>&1"
        val process = try {
            ShizukuShell.start(cmd, extraEnv = env)
        } catch (t: Throwable) {
            val msg = "Failed to start exploit: ${t.message ?: t.javaClass.simpleName}"
            log("[!] $msg")
            onProgress(98, "Wacom exploit failed")
            return WacomRunResult(WacomOutcome.FAILED, -1, msg)
        }

        val runLog = StringBuilder()
        var done = false
        var parked = false
        var failed = false
        var suReady = false
        var lastPercent = 50
        var finalizing = false

        fun advance(pct: Int, stage: String) {
            if (pct > lastPercent) {
                lastPercent = pct
                onProgress(pct, stage)
            }
        }

        var timedOut = false
        val lineQueue = LinkedBlockingQueue<String>()
        val streamDone = AtomicBoolean(false)
        val readerThread = Thread({
            try {
                process.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                    for (line in lines) {
                        lineQueue.offer(line)
                    }
                }
            } catch (t: Throwable) {
                lineQueue.offer("__READ_ERR__:${t.message ?: t.javaClass.simpleName}")
            } finally {
                streamDone.set(true)
            }
        }, "uniroot-wacom-out").apply { isDaemon = true; start() }

        fun handleLine(line: String) {
            if (line.startsWith("__READ_ERR__:")) {
                log("[!] Output stream interrupted: ${line.removePrefix("__READ_ERR__:")}")
                return
            }
            runLog.append(line).append('\n')
            log(line)

            if (line == "DONE" || line == "ROOT DONE") done = true
            if (line == "PARKED=1") parked = true
            if (line.startsWith("FAIL=") || line == "ROOT FAIL") failed = true
            if (line.contains("KSU_CHAIN_OK") ||
                line.contains("su usable") ||
                line.contains("userspace already usable") ||
                line.contains("su -c id -u = 0") ||
                line.contains("GRANT_ROOT ok")
            ) {
                suReady = true
            }

            when {
                done || line == "ROOT DONE" -> {
                    if (!finalizing) {
                        finalizing = true
                        advance(90, "Finalizing…")
                    }
                }
                parked -> advance(88, "Waiting for launcher…")
                suReady -> advance(82, "Root chain ready…")
                line.contains("KSU_CHAIN_HELD") -> advance(80, "Kernel chain held…")
                line.contains("module", ignoreCase = true) -> advance(70, "Loading kernel module…")
                line.contains("ko-syms") || line.contains("syms", ignoreCase = true) ->
                    advance(64, "Loading symbols…")
                line.contains("profile", ignoreCase = true) -> advance(60, "Selecting profile…")
                line.contains("trigger", ignoreCase = true) || line.contains("exec", ignoreCase = true) ->
                    advance(75, "Triggering Wacom HID bug…")
                line.startsWith("[*]") || line.startsWith("[+]") ->
                    advance(55, "Preparing exploit…")
            }
        }

        val deadline = System.currentTimeMillis() + RUN_TIMEOUT_MS
        try {
            while (true) {
                val line = lineQueue.poll()
                if (line != null) {
                    handleLine(line)
                    continue
                }
                if (streamDone.get() && lineQueue.isEmpty()) break
                if (System.currentTimeMillis() >= deadline) {
                    timedOut = true
                    log("[!] Timed out waiting for run.sh after ${RUN_TIMEOUT_MS / 1000}s")
                    if (!parked) {
                        runCatching { process.destroy() }
                    }
                    break
                }
                delay(100L)
            }
            while (true) {
                val rest = lineQueue.poll() ?: break
                handleLine(rest)
            }
        } catch (ce: CancellationException) {
            if (!parked) {
                runCatching { process.destroy() }
            }
            throw ce
        } finally {
            readerThread.join(1_000L)
        }

        val rc: Int = if (timedOut) {
            -2
        } else {
            try {
                if (process.waitFor(30_000L, TimeUnit.MILLISECONDS)) {
                    runCatching { process.waitFor() }.getOrElse { t ->
                        log("[!] waitFor failed: ${t.message ?: t.javaClass.simpleName}")
                        -1
                    }
                } else {
                    log("[!] Timed out waiting for run.sh to exit after output EOF")
                    -1
                }
            } catch (t: Throwable) {
                log("[!] waitFor failed: ${t.message ?: t.javaClass.simpleName}")
                -1
            }
        }

        if (done && rc == 0 && !failed) {
            if (parked && !suReady) {
                val message = "Exploit completed, but the launcher holds a zombie (PARKED=1). " +
                    "Do not clean, rerun, or reboot."
                log("[!] $message")
                onProgress(99, "Zombie parked — reboot required before next run")
                return WacomRunResult(WacomOutcome.PARKED, rc, message)
            }
            if (parked) {
                log("[+] Root is active; the launcher parked its zombie safely.")
            }
            val message = "Exploit completed. Root is active."
            log("[+] $message")
            runCatching {
                restartManager(context, manager, log, onProgress)
            }.onFailure { t ->
                log("[!] Manager restart skipped: ${t.message ?: t.javaClass.simpleName}")
            }
            log("[+] Wacom HID root active. Open KernelSU ($managerLabel) to finish setup.")
            onProgress(100, "Phone rooted ✓")
            return WacomRunResult(WacomOutcome.ROOTED, rc, message)
        }

        if (parked) {
            val message = "Exploit failed and the launcher holds a zombie (PARKED=1). " +
                "Do not clean, rerun, or reboot."
            log("[!] $message")
            onProgress(99, "Zombie parked — reboot required before next run")
            return WacomRunResult(WacomOutcome.PARKED, rc, message)
        }

        val detail = if (failed) " (run.sh reported FAIL)" else " rc=$rc"
        val message = "Exploit failed$detail"
        log("[-] $message")
        onProgress(98, "Wacom exploit failed")
        return WacomRunResult(WacomOutcome.FAILED, rc, message)
    }

    // ---------------------------------------------------------------------
    // Post-root manager / LSPosed restart (best-effort, never fails the run)
    // ---------------------------------------------------------------------

    private suspend fun restartManager(
        context: Context,
        manager: SuManager,
        log: (String) -> Unit,
        onProgress: (Int, String) -> Unit,
    ) {
        val pkg = manager.packageName.trim()
        onProgress(95, "Restarting manager…")

        // 1. Stop the manager so the already-running process re-opens the driver.
        try {
            val stop = runCatching {
                ShizukuShell.run("am force-stop ${ShizukuShell.shellQuote(pkg)}", 15_000L)
            }
            val out = stop.getOrNull()
            if (out == null) {
                log("[!] Manager stop failed: ${stop.exceptionOrNull()?.message ?: "unknown error"}")
            } else if (out.ok) {
                log("[*] Manager stopped ($pkg)")
            } else {
                log("[!] am force-stop rc=${out.rc} ${out.text.trim()}")
            }
        } catch (t: Throwable) {
            log("[!] Manager stop failed: ${t.message ?: t.javaClass.simpleName}")
        }

        // 2. Relaunch the manager locally, falling back to `monkey` over Shizuku.
        try {
            val pm = context.packageManager
            val launchIntent = runCatching { pm.getLaunchIntentForPackage(pkg) }.getOrNull()
            var launched = false
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                launched = runCatching { context.startActivity(launchIntent) }.isSuccess
            }
            if (launched) {
                log("[+] Manager relaunched to pick up root")
            } else {
                val monkey = runCatching {
                    ShizukuShell.run(
                        "monkey -p ${ShizukuShell.shellQuote(pkg)} -c android.intent.category.LAUNCHER 1",
                        15_000L,
                    )
                }.getOrNull()
                if (monkey != null && monkey.ok && monkey.text.contains("Events injected")) {
                    log("[+] Manager relaunched to pick up root (shell)")
                } else {
                    val detail = monkey?.text?.trim()?.lines()?.lastOrNull { it.isNotBlank() }
                        ?: "launch unavailable"
                    log("[!] Manager stopped; open it again to pick up root ($detail)")
                }
            }
        } catch (t: Throwable) {
            log("[!] Manager relaunch failed: ${t.message ?: t.javaClass.simpleName}")
        }

        // 3. Best-effort relaunch of the LSPosed manager, if installed.
        try {
            val pm = context.packageManager
            for (lp in listOf("org.lsposed.manager", "io.github.lsposed.manager")) {
                if (!isPackageInstalled(context, lp)) continue
                var handled = false
                val launchIntent = runCatching { pm.getLaunchIntentForPackage(lp) }.getOrNull()
                if (launchIntent != null) {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (runCatching { context.startActivity(launchIntent) }.isSuccess) {
                        log("[+] LSPosed manager relaunched ($lp)")
                        handled = true
                    }
                }
                if (!handled) {
                    val monkey = runCatching {
                        ShizukuShell.run(
                            "monkey -p ${ShizukuShell.shellQuote(lp)} -c android.intent.category.LAUNCHER 1",
                            15_000L,
                        )
                    }.getOrNull()
                    if (monkey != null && monkey.ok && monkey.text.contains("Events injected")) {
                        log("[+] LSPosed manager relaunched ($lp, shell)")
                        handled = true
                    }
                }
                if (handled) break
                log("[!] LSPosed manager relaunch failed ($lp)")
            }
        } catch (t: Throwable) {
            log("[!] LSPosed relaunch skipped: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun isPackageInstalled(context: Context, pkg: String): Boolean = runCatching {
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkg, 0)
        }
        true
    }.getOrDefault(false)

    // ---------------------------------------------------------------------
    // Clean
    // ---------------------------------------------------------------------

    suspend fun clean(context: Context, onLog: (String) -> Unit = {}): Boolean =
        withContext(Dispatchers.IO) {
            val unavailable = ShizukuShell.unavailableReason()
            if (unavailable != null) {
                onLog("[!] $unavailable")
                return@withContext false
            }
            try {
                val out = ShizukuShell.run(
                    "rm -rf ${ShizukuShell.shellQuote(WORK)}; echo CLEAN_OK",
                    20_000L,
                )
                val text = out.text.trim()
                if (text.isNotEmpty()) onLog(text)
                val ok = text.contains("CLEAN_OK") || out.rc == 0
                if (!ok) {
                    onLog("[!] Clean failed rc=${out.rc}${if (out.timedOut) " (timed out)" else ""}")
                } else if (!text.contains("CLEAN_OK")) {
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
}
