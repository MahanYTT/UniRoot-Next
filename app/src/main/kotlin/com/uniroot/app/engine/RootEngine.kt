package com.uniroot.app.engine

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader

class RootEngine(private val context: Context) {

    private val _logLines = MutableStateFlow<List<String>>(emptyList())
    val logLines: StateFlow<List<String>> = _logLines
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running
    private val _rooted = MutableStateFlow(false)
    val rooted: StateFlow<Boolean> = _rooted
    val profiles = mutableListOf<DeviceProfile>()
    private val prefs: SharedPreferences = context.getSharedPreferences("uniroot_prefs", Context.MODE_PRIVATE)

    private val gitHub = GitHubSupport(context)

    companion object {
        @Volatile var crashHandlerInstalled = false
        private const val MAX_LOG_LINES = 5_000
        private val SAFE_KASLR_RE = Regex("^(0x|0X)?[0-9a-fA-F]+$")

        /** profiles_json marker: key injected, helper install pending after the soft reboot. */
        const val INSTANT_STAGE_INJECTED = "injected"

        /** Same, but the toast was already shown once — notification only from now on. */
        const val INSTANT_STAGE_QUIET = "injected_quiet"

        /**
         * Profiles whose payload runs through the Shizuku shell (UID 2000):
         * S26 Ultra (6.12.69) and Z Fold 8 / F976X (6.12.58). Their h8q-family
         * preloads need a live shell host — the app-forced Local mode is for
         * the S25 6.6 family only.
         */
        fun profileNeedsShizuku(name: String?): Boolean =
            name != null && (name.startsWith("S26") || name.startsWith("Z Fold 8") || name.startsWith("F976"))
    }

    // ---------------------------------------------------------------------
    // Settings
    // ---------------------------------------------------------------------

    /** When on, the pipeline stages the latest ksud/.ko fetched from GitHub instead of the bundled ones. */
    var useLatestKsu: Boolean
        get() = prefs.getBoolean("use_latest_ksu", false)
        set(value) = prefs.edit().putBoolean("use_latest_ksu", value).apply()

    // ---- Auto-root on boot (additive only; the pipeline is untouched) ----

    var autoRootOnBoot: Boolean
        get() = prefs.getBoolean("auto_root_on_boot", false)
        set(value) = prefs.edit().putBoolean("auto_root_on_boot", value).apply()

    fun lastRunProfile(): String? {
        val name = prefs.getString("last_run_profile", null) ?: return null
        return name.takeIf { it.isNotBlank() }
    }

    fun setLastRunProfile(name: String) = prefs.edit().putString("last_run_profile", name).apply()

    fun autoRootBootCount(): Int = prefs.getInt("auto_root_boot_count", -1)

    fun setAutoRootBootCount(count: Int) = prefs.edit().putInt("auto_root_boot_count", count).apply()

    // ---- Exploit backend selection (4-way, migrated from root_method_new) ----

    var exploitMethod: ExploitMethod
        get() {
            val stored = prefs.getString("exploit_method", null)
            ExploitMethod.fromStorage(stored)?.let { return it }
            return if (prefs.getBoolean("root_method_new", true)) ExploitMethod.DirtyFrag else ExploitMethod.Legacy
        }
        set(value) {
            prefs.edit()
                .putString("exploit_method", value.storageKey)
                .putBoolean("root_method_new", value == ExploitMethod.DirtyFrag)
                .apply()
        }

    /** Wacom HID (CVE-2026-99491): "auto" or a profile id from assets/wacom/99491-profiles. */
    var wacomProfileOverride: String
        get() = prefs.getString("wacom_profile_override", "auto") ?: "auto"
        set(value) = prefs.edit().putString("wacom_profile_override", value.ifBlank { "auto" }).apply()

    // ---- POSIX CPU timer (CVE-2026-98260) settings ----

    val isSamsungHardware: Boolean
        get() = "samsung".equals(Build.MANUFACTURER, ignoreCase = true) ||
            "samsung".equals(Build.BRAND, ignoreCase = true)

    var timerSamsungMode: Boolean
        get() = prefs.getBoolean("timer_samsung_mode", isSamsungHardware)
        set(value) = prefs.edit().putBoolean("timer_samsung_mode", value).apply()

    var timerForceProfile: Boolean
        get() = prefs.getBoolean("timer_force_profile", false)
        set(value) = prefs.edit().putBoolean("timer_force_profile", value).apply()

    var timerKeepPermissive: Boolean
        get() = prefs.getBoolean("timer_keep_permissive", false)
        set(value) = prefs.edit().putBoolean("timer_keep_permissive", value).apply()

    var timerSoftRestart: Boolean
        get() = prefs.getBoolean("timer_soft_restart", false)
        set(value) = prefs.edit().putBoolean("timer_soft_restart", value).apply()

    /** "" (or "auto") = automatic profile selection, else conf path relative to timer-conf. */
    var timerProfileOverride: String
        get() = prefs.getString("timer_profile_override", "") ?: ""
        set(value) = prefs.edit().putString("timer_profile_override", value).apply()

    /** Home-page switch: "kernelsu_next" (default) or "kernelsu". */
    var ksuFlavor: String
        get() = prefs.getString("ksu_flavor", "kernelsu_next") ?: "kernelsu_next"
        set(value) = prefs.edit().putString("ksu_flavor", value).apply()

    /**
     * New method — profil ksud Next choisi sur l'accueil (id du fichier dans
     * assets/df/ksud-next/). "" = défaut (profil le plus récent), cf.
     * KsudNextProfiles.
     */
    var ksudNextProfile: String
        get() = prefs.getString("ksud_next_profile", "") ?: ""
        set(value) = prefs.edit().putString("ksud_next_profile", value).apply()

    fun latestKsuTag(): String = prefs.getString("latest_ksu_tag", "") ?: ""

    fun setLatestKsuTag(tag: String) = prefs.edit().putString("latest_ksu_tag", tag).apply()

    // ---- Instant root (DFReroot second stage) ----

    /** When on, DFReroot re-roots the phone at every boot (no exploit run). */
    var instantRootEnabled: Boolean
        get() = prefs.getBoolean("instant_root_enabled", false)
        set(value) = prefs.edit().putBoolean("instant_root_enabled", value).apply()

    /** The one-time "enable instant root?" offer after the first success. */
    var instantRootPrompted: Boolean
        get() = prefs.getBoolean("instant_root_prompted", false)
        set(value) = prefs.edit().putBoolean("instant_root_prompted", value).apply()

    /** "" = not running; "injected" = key in packages.xml, helper install pending after the soft reboot. */
    var instantRootSetupStage: String
        get() = prefs.getString("instant_root_setup_stage", "") ?: ""
        set(value) = prefs.edit().putString("instant_root_setup_stage", value).apply()

    fun fileMd5(f: File): String = runCatching {
        val md = java.security.MessageDigest.getInstance("MD5")
        f.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrDefault("?")

    // ---------------------------------------------------------------------
    // Profiles
    // ---------------------------------------------------------------------

    /**
     * Keeps the staged copies of the bundled default profiles in sync with the
     * assets: when a new APK ships updated binaries (e.g. a rebuilt ksud), the
     * staged files are refreshed in place. Existing profiles (incl. user edits)
     * are preserved — only the binary files are overwritten when they differ.
     */
    private fun refreshBundledBinaries() {
        val extDir = context.getExternalFilesDir(null) ?: return
        for (spec in defaultSpecs()) {
            val pairs = mutableListOf(
                spec.soAsset to File(extDir, "${spec.dir}/cve.so"),
                spec.koAsset to File(extDir, "${spec.dir}/kernelsu.ko"),
                spec.ksudAsset to File(extDir, "${spec.dir}/ksud"),
            )
            if (spec.classic) {
                pairs += "profiles/s25-zzi4-classic/cve-2026-43499" to File(extDir, "${spec.dir}/cve-classic")
                pairs += "profiles/s25-zzi4-classic/cve-2026-43499-root" to File(extDir, "${spec.dir}/cve-root")
            }
            for ((asset, staged) in pairs) {
                runCatching {
                    if (!staged.exists()) return@runCatching
                    val aMd5 = context.assets.open(asset).use { input ->
                        val md = java.security.MessageDigest.getInstance("MD5")
                        val buf = ByteArray(8192)
                        while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
                        md.digest().joinToString("") { "%02x".format(it) }
                    }
                    val sMd5 = fileMd5(staged)
                    if (aMd5 != sMd5 && aMd5 != "?") {
                        copyAssetToFile(asset, staged)
                    }
                }
            }
        }
    }

    fun initialize() {
        installCrashHandler()
        refreshBundledBinaries()
        loadProfiles()
        ensureDefaultProfiles()
        recoverInterruptedRuns()
        lastCrash()?.let { appendLog("[!] Previous run CRASHED (app):"); it.lineSequence().take(12).forEach { appendLog("    $it") } }
    }

    /** Nothing may die silently: app crashes land in filesDir/last_crash.txt. */
    private fun installCrashHandler() {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                File(context.filesDir, "last_crash.txt").writeText(
                    "thread=${t.name}\n${android.util.Log.getStackTraceString(e)}")
            }
            previous?.uncaughtException(t, e)
            android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    private fun lastCrash(): String? {
        val f = File(context.filesDir, "last_crash.txt")
        if (!f.exists()) return null
        val text = runCatching { f.readText() }.getOrDefault("")
        runCatching { f.delete() }
        return text.takeIf { it.isNotBlank() }
    }

    fun resetProfiles() { prefs.edit().remove("profiles_json").apply(); profiles.clear(); ensureDefaultProfiles() }

    fun profileByName(name: String?): DeviceProfile? = profiles.firstOrNull { it.name == name }

    fun addOrUpdateProfile(profile: DeviceProfile, originalName: String? = null) {
        val key = originalName ?: profile.name
        val index = profiles.indexOfFirst { it.name == key }
        if (index >= 0) profiles[index] = profile else profiles.add(profile)
        saveProfiles()
    }

    fun deleteProfile(name: String) {
        profiles.removeAll { it.name == name }
        saveProfiles()
    }

    fun setRunning(r: Boolean) { _running.value = r }

    private fun loadProfiles() {
        profiles.clear()
        val json = prefs.getString("profiles_json", null) ?: return
        runCatching {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                profiles.add(DeviceProfile(
                    o.getString("name"), o.optString("kaslrOffset", ""),
                    o.getString("pathSo"), o.getString("pathKo"), o.getString("pathKsud"),
                    o.optString("deviceType", "samsung"),
                    o.optString("pathCveNormal", null), o.optString("pathCveRoot", null),
                    o.optString("flavor", "kernelsu"), o.optBoolean("useShizuku", false)))
            }
        }
    }
    fun saveProfiles() {
        val arr = JSONArray()
        for (p in profiles) arr.put(JSONObject().apply {
            put("name", p.name); put("kaslrOffset", p.kaslrOffset); put("pathSo", p.pathSo)
            put("pathKo", p.pathKo); put("pathKsud", p.pathKsud); put("deviceType", p.deviceType)
            put("pathCveNormal", p.pathCveNormal); put("pathCveRoot", p.pathCveRoot)
            put("flavor", p.flavor); put("useShizuku", p.useShizuku)
        })
        prefs.edit().putString("profiles_json", arr.toString()).apply()
    }

    private data class DefaultSpec(
        val name: String,
        val flavor: String,
        val dir: String,
        val deviceType: String,
        val classic: Boolean,
        val soAsset: String = "profiles/$dir/cve.so",
        val koAsset: String = "profiles/$dir/kernelsu.ko",
        val ksudAsset: String = "profiles/$dir/ksud",
    )

    /**
     * Bundled profiles (specs). Identical binaries across flavors/variants share a single
     * canonical asset path in the APK and are staged into each profile's own directory on disk.
     */
    private fun defaultSpecs() = listOf(
        DefaultSpec("S93XX (Samsung S25)", "kernelsu", "s93XX", "samsung", false),
        DefaultSpec("Oppo X9", "kernelsu", "oppo", "oppo", false),
        DefaultSpec(
            name = "S25 6.6.127 ZZHL", flavor = "kernelsu", dir = "s25-zzhl", deviceType = "samsung", classic = false,
            koAsset = "profiles/s25-zzi4/kernelsu.ko",
            ksudAsset = "profiles/s93XX/ksud",
        ),
        DefaultSpec(
            name = "S25 6.6.127 ZZI4", flavor = "kernelsu", dir = "s25-zzi4", deviceType = "samsung", classic = true,
            ksudAsset = "profiles/s93XX/ksud",
        ),
        DefaultSpec("S26 Ultra 6.12.69 ZZHK", "kernelsu", "s26u-zzhk", "oppo", false),
        DefaultSpec(
            name = "S93XX (Samsung S25) Next", flavor = "kernelsu_next", dir = "s93XX-next", deviceType = "samsung", classic = false,
            soAsset = "profiles/s93XX/cve.so",
            koAsset = "df/ksud-next/3.3.0-s938x-proven",
            ksudAsset = "df/ksud-next/3.3.0-s938x-proven",
        ),
        DefaultSpec(
            name = "S25 6.6.127 ZZHL Next", flavor = "kernelsu_next", dir = "s25-zzhl-next", deviceType = "samsung", classic = false,
            soAsset = "profiles/s25-zzhl/cve.so",
            koAsset = "df/ksud-next/3.3.0-s938x-proven",
            ksudAsset = "df/ksud-next/3.3.0-s938x-proven",
        ),
        DefaultSpec(
            name = "S25 6.6.127 ZZI4 Next", flavor = "kernelsu_next", dir = "s25-zzi4-next", deviceType = "samsung", classic = true,
            soAsset = "profiles/s25-zzi4/cve.so",
            koAsset = "df/ksud-next/3.3.0-s938x-proven",
            ksudAsset = "df/ksud-next/3.3.0-s938x-proven",
        ),
        DefaultSpec(
            name = "S26 Ultra 6.12.69 ZZHK Next", flavor = "kernelsu_next", dir = "s26u-zzhk-next", deviceType = "oppo", classic = false,
            soAsset = "profiles/s26u-zzhk/cve.so",
            koAsset = "df/samsung-ko/android16-6.12_kernelsu.ko",
        ),
        DefaultSpec(
            name = "F976X 6.12.58", flavor = "kernelsu", dir = "zfold8", deviceType = "samsung", classic = false,
            koAsset = "profiles/zfold8/ksud",
        ),
        DefaultSpec(
            name = "F976X 6.12.58 Next", flavor = "kernelsu_next", dir = "zfold8-next", deviceType = "samsung", classic = false,
            soAsset = "profiles/zfold8/cve.so",
            koAsset = "df/samsung-ko/android16-6.12_kernelsu.ko",
        ),
    )

    private fun ensureDefaultProfiles() {
        val extDir = context.getExternalFilesDir(null) ?: return
        var changed = false
        for (spec in defaultSpecs()) {
            if (profiles.any { it.name == spec.name }) continue
            val dir = File(extDir, spec.dir).apply { mkdirs() }
            val so = copyAssetToFile(spec.soAsset, File(dir, "cve.so")) ?: continue
            val ko = copyAssetFromFile(spec.koAsset, File(dir, "kernelsu.ko")) ?: continue
            val ksud = copyAssetFromFile(spec.ksudAsset, File(dir, "ksud")) ?: continue
            var cn: File? = null
            var cr: File? = null
            if (spec.classic) {
                cn = copyAssetFromFile("profiles/s25-zzi4-classic/cve-2026-43499", File(dir, "cve-classic"))
                cr = copyAssetFromFile("profiles/s25-zzi4-classic/cve-2026-43499-root", File(dir, "cve-root"))
            }
            profiles.add(DeviceProfile(
                spec.name, "", so.absolutePath, ko.absolutePath, ksud.absolutePath,
                spec.deviceType, cn?.absolutePath, cr?.absolutePath, spec.flavor))
            changed = true
        }
        if (changed) saveProfiles()
    }

    private fun copyAssetFromFile(assetPath: String, destFile: File): File? =
        copyAssetToFile(assetPath, destFile)

    fun copyAssetToFile(assetPath: String, destFile: File): File? {
        return try {
            context.assets.open(assetPath).use { i -> FileOutputStream(destFile).use { o -> i.copyTo(o) } }
            destFile.setReadable(true, false); destFile.setExecutable(true, false); destFile
        } catch (e: Exception) { null }
    }

    // ---------------------------------------------------------------------
    // Rooted state (live: this boot only — an LKM late-load root does NOT
    // survive a reboot, so the persisted flag is never trusted for display)
    // ---------------------------------------------------------------------

    private fun restoreRootedState() {
        _rooted.value = rootAlive()
    }

    fun refreshRootedLive() {
        _rooted.value = rootAlive()
    }

    fun setRootedLive(isRooted: Boolean) {
        _rooted.value = isRooted
    }

    /**
     * The ONLY state that counts as rooted for the UI: a WORKING su (uid=0).
     * The kernel module alone can be a half-dead boot leftover (module loaded,
     * ksud dead) — trusting it flipped the main button to "Disable root" and
     * blocked re-rooting until the app was reinstalled.
     */
    fun rootAlive(): Boolean = runCatching {
        val p = ProcessBuilder("su", "-c", "id").start()
        val done = p.waitFor(4, java.util.concurrent.TimeUnit.SECONDS)
        if (!done) { runCatching { p.destroy() }; return false }
        p.inputStream.bufferedReader().use { it.readText() }.contains("uid=0")
    }.getOrDefault(false)

    fun markRooted(profileName: String, flavorOverride: String? = null) {
        val set = prefs.getStringSet("rooted_profiles", emptySet()).orEmpty().toMutableSet()
        set.add(profileName)
        prefs.edit().putStringSet("rooted_profiles", set).apply()
        val resolvedFlavor = flavorOverride ?: profileByName(profileName)?.flavor ?: ksuFlavor
        prefs.edit().putString("loaded_flavor", resolvedFlavor).apply()
        _rooted.value = true
    }

    /** Flavor of the KernelSU module currently loaded (recorded at root time) — used by auto-root. */
    fun loadedKsuFlavor(): String? = prefs.getString("loaded_flavor", null)






    fun clearRootedFlag() {
        prefs.edit().remove("rooted_profiles").apply()
        _rooted.value = false
    }

    /**
     * Live KernelSU module check (classic AND Next). Two lookup paths because
     * the app SELinux domain can be denied /proc/modules on some devices:
     * direct read first, then a shell read. Matches "kernelsu*"/"ksunext*"
     * module names so both flavors are detected.
     */
    fun ksuModuleLoaded(): Boolean {
        runCatching { File("/proc/modules").readText() }.getOrNull()?.let { text ->
            if (moduleLinePresent(text)) return true
        }
        val viaShell = runCatching {
            val p = ProcessBuilder("sh", "-c", "cat /proc/modules").redirectErrorStream(true).start()
            val sb = StringBuilder()
            val reader = Thread {
                runCatching {
                    p.inputStream.bufferedReader().use { r ->
                        val buf = CharArray(4096)
                        while (true) {
                            val n = r.read(buf)
                            if (n < 0) break
                            synchronized(sb) { sb.append(buf, 0, n) }
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val done = p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)
            if (!done) runCatching { p.destroyForcibly() }
            reader.join(1_000)
            if (done) synchronized(sb) { sb.toString() } else ""
        }.getOrDefault("")
        return moduleLinePresent(viaShell)
    }

    private fun moduleLinePresent(procModules: String): Boolean =
        procModules.contains("kernelsu") || procModules.contains("ksunext")

    // ---------------------------------------------------------------------
    // Run logs (Root My Galaxy style boxes, shareable .txt)
    // ---------------------------------------------------------------------

    // ------------------------------------------------------------------
    // Run logs: RMG-style persistence. The box exists from the START of the
    // run ("Running") and every log line is appended live, so a crash or an
    // unexpected reboot still leaves a complete Failed box behind.
    // ------------------------------------------------------------------

    private val logLock = Any()
    private var activeRunStamp: String? = null
    private var lastFinalizedStamp: String? = null
    private var activeRunProfile: String = ""

    private val runLogsDir: File get() = File(context.filesDir, "run-logs").apply { mkdirs() }

    private fun stampNow(): String =
        java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", java.util.Locale.US).format(java.util.Date())

    private fun runLogFile(stamp: String, status: String): File =
        File(runLogsDir, "${stamp}_${status.replace(Regex("[^A-Za-z]"), "-")}.txt")

    private fun runLogHeader(stamp: String, status: String, profileName: String, durationMs: Long): String = buildString {
        val info = detectDevice()
        appendLine("UniRoot Next run log")
        appendLine("Date:     ${stamp.replace('_', ' ')}")
        appendLine("Result:   $status")
        appendLine("Duration: ${durationMs / 1000}s")
        appendLine("Profile:  $profileName")
        appendLine("Device:   ${info.model}")
        appendLine("Kernel:   ${info.kernel}")
        appendLine("==========================================")
    }

    fun beginRunLog(profileName: String) {
        val stamp = stampNow()
        synchronized(logLock) {
            activeRunStamp = stamp
            lastFinalizedStamp = null
            activeRunProfile = profileName
        }
        runCatching { runLogFile(stamp, "Running").writeText(runLogHeader(stamp, "Running", profileName, 0)) }
    }

    private fun appendToActiveRunLog(lines: List<String>) {
        val stamp = synchronized(logLock) { activeRunStamp } ?: return
        runCatching { runLogFile(stamp, "Running").appendText(lines.joinToString("\n", postfix = "\n")) }
    }

    fun endRunLog(status: String, profileName: String, durationMs: Long) {
        val stamp = synchronized(logLock) {
            val s = activeRunStamp ?: return
            activeRunStamp = null
            lastFinalizedStamp = s
            s
        }
        writeRunLog(stamp, status, profileName, durationMs)
    }

    /** Re-writes the most recently finalized run log so post-root lines are included on disk. */
    fun updateFinalizedRunLog(status: String, profileName: String, durationMs: Long) {
        val stamp = synchronized(logLock) { lastFinalizedStamp } ?: return
        writeRunLog(stamp, status, profileName, durationMs)
    }

    private fun writeRunLog(stamp: String, status: String, profileName: String, durationMs: Long) {
        val snapshot = synchronized(logLock) { _logLines.value }
        runCatching {
            runLogFile(stamp, "Running").delete()
            runLogFile(stamp, status).writeText(
                runLogHeader(stamp, status, profileName, durationMs) + snapshot.joinToString("\n") + "\n")
            // keep the 30 most recent boxes only
            runLogsDir.listFiles { f -> f.extension == "txt" }?.sortedByDescending { it.name }?.drop(30)?.forEach { it.delete() }
        }
    }

    /** Fallback for exceptions thrown outside the pipeline: no duplicate box. */
    fun abandonActiveRunLog() {
        val (stamp, prof) = synchronized(logLock) {
            val s = activeRunStamp ?: return
            activeRunStamp = null
            s to activeRunProfile
        }
        writeRunLog(stamp, "Failed", prof, 0)
    }

    /** Root My Galaxy closeInterruptedRuns: a box left "Running" means a crash/reboot. */
    fun recoverInterruptedRuns() {
        runCatching {
            runLogsDir.listFiles { f -> f.name.endsWith("_Running.txt") }?.forEach { f ->
                val stamp = f.name.substringBeforeLast('_')
                val content = f.readText().replaceFirst("Result:   Running", "Result:   Failed (interrupted)")
                if (f.delete()) File(runLogsDir, "${stamp}_Failed-Interrupted.txt").writeText(content)
            }
        }
    }

    fun listRunLogs(): List<RunLogFile> = runCatching {
        val dir = File(context.filesDir, "run-logs")
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", java.util.Locale.US)
        dir.listFiles { f -> f.extension == "txt" }.orEmpty()
            .sortedByDescending { it.name }
            .mapNotNull { f ->
                val stamp = f.name.substringBeforeLast('_')
                val status = f.name.substringAfterLast('_').removeSuffix(".txt")
                val time = runCatching { fmt.parse(stamp)?.time }.getOrNull() ?: f.lastModified()
                RunLogFile(f, time, status)
            }
    }.getOrDefault(emptyList())

    fun deleteRunLog(file: File) { runCatching { file.delete() } }

    // ---------------------------------------------------------------------
    // Root My Galaxy remote support
    // ---------------------------------------------------------------------

    /**
     * Talks to the Root My Galaxy GitHub (support feed), matches this device and,
     * on a hit, downloads the official payloads and registers them as a profile.
     * Returns a user-facing status line.
     */
    suspend fun checkRootMyGalaxy(): String = withContext(Dispatchers.IO) {
        try {
            val info = detectDevice()
            val targets = gitHub.fetchRmgTargets()
            val kernelVersion = gitHub.kernelThreePart(info.kernel)
            val target = gitHub.matchRmgTarget(targets, info.model, kernelVersion)
            if (target == null) {
                "Root My Galaxy: no supported payload for ${info.model} / $kernelVersion (${targets.size} targets online)"
            } else {
                val existing = profileByName("RMG · ${target.displayName}")
                val profile = gitHub.downloadRmgProfile(target)
                addOrUpdateProfile(profile, if (existing != null) profile.name else null)
                if (existing == null) appendLog("[RootMyGalaxy] New profile from GitHub: ${profile.name}")
                "Root My Galaxy: matched ${target.displayName} — payload downloaded and ready"
            }
        } catch (e: Exception) {
            "Root My Galaxy: offline (${e.message})"
        }
    }

    // ---------------------------------------------------------------------
    // KernelSU / KernelSU Next latest binaries
    // ---------------------------------------------------------------------

    /**
     * Fetches the latest ksud + prebuilt .ko for the running kernel KMI from the
     * selected flavor's GitHub releases, into [profile]'s directory. The files are
     * only used when the "latest from GitHub" option is enabled.
     */
    suspend fun fetchLatestKsuFor(profile: DeviceProfile): String = withContext(Dispatchers.IO) {
        try {
            val kmi = gitHub.kmiFromKernel(detectDevice().kernel)
            require(kmi.isNotEmpty()) { "Cannot read the kernel KMI" }
            val destDir = File(profile.pathKsud).parentFile ?: context.filesDir
            val latest = gitHub.fetchLatestKsu(kmi, destDir) { appendLog(it) }
            setLatestKsuTag(latest.tag)
            "Downloaded KernelSU ${latest.tag} for $kmi"
        } catch (e: Exception) {
            "Download failed: ${e.message}"
        }
    }

    fun latestKsuFilesFor(profile: DeviceProfile): Pair<File, File>? {
        val dir = File(profile.pathKsud).parentFile ?: return null
        val ksud = File(dir, "ksud-kernelsu-latest")
        if (!ksud.exists()) return null
        val ko = File(dir, "kernelsu-kernelsu-latest.ko")
        return ksud to if (ko.exists()) ko else File(profile.pathKo)
    }

    // ---------------------------------------------------------------------
    // KernelSU manager app (external): force-stop + relaunch after a run
    // ---------------------------------------------------------------------

    fun isKsuManagerInstalled(next: Boolean = false): Pair<Boolean, String> {
        val packages = if (next) listOf("com.rifsxd.ksunext", "com.rifsxd.ksunext.debug")
        else listOf("me.weishu.kernelsu", "me.weishu.kernelsu.pr")
        for (pkg in packages) {
            if (runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess) return true to pkg
        }
        return false to ""
    }

    /** Kills a stale manager so it re-reads the freshly loaded module (shell can force-stop). */
    suspend fun forceStopKsuManager(pkg: String): Boolean = withContext(Dispatchers.IO) {
        if (!shizukuBinderActive() || !shizukuPermissionGranted()) return@withContext false
        runDiagnosticCommand("am force-stop ${ShizukuShell.shellQuote(pkg)}", true) == 0
    }

    /** Launches the manager via the Shizuku shell — reliable even from background. */
    suspend fun startManagerViaShizuku(pkg: String, activity: String): Boolean = withContext(Dispatchers.IO) {
        if (!shizukuBinderActive() || !shizukuPermissionGranted()) return@withContext false
        runDiagnosticCommand("am start -n ${ShizukuShell.shellQuote("$pkg/$activity")}", true) == 0
    }

    // ---------------------------------------------------------------------
    // Logs
    // ---------------------------------------------------------------------

    /** Live progress hook (0..100 + label) fed by appendLog markers — used by the auto-root live notification. */
    var progressListener: ((Int, String) -> Unit)? = null
    private var lastProgressStage = -1
    private val progressStages = listOf(
        20 to "[Pipeline] Start",
        35 to "p0 pipe oracle prepared",
        50 to "slide-kaslr-ok",
        70 to "done=1 root=1",
        85 to "[Daemon] Preparing ksud",
        95 to "kernelsu.ko loaded successfully",
    )

    private fun maybeReportProgress(lines: List<String>) {
        val listener = progressListener ?: return
        for ((idx, entry) in progressStages.withIndex()) {
            val marker = entry.second
            if (idx > lastProgressStage && lines.any { it.contains(marker) }) {
                lastProgressStage = idx
                val label = when (idx) {
                    0 -> "Starting exploit"
                    1 -> "Exploit running"
                    2 -> "KASLR slide found"
                    3 -> "Kernel access granted"
                    4 -> "Late-loading KernelSU"
                    else -> "Finishing KernelSU setup"
                }
                listener(20 + idx * 15, label)
                break
            }
        }
        if (lines.any { it.contains("[Success] Root acquired") }) {
            lastProgressStage = progressStages.size
            listener(100, "Root acquired — phone is rooted")
        }
    }

    fun resetProgress() { lastProgressStage = -1 }

    fun appendLog(msg: String) {
        if (msg.isBlank()) return
        val lines = msg.lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return
        synchronized(logLock) {
            val combined = _logLines.value + lines
            _logLines.value = if (combined.size > MAX_LOG_LINES) combined.takeLast(MAX_LOG_LINES) else combined
            runCatching { File(context.filesDir, "current_run.log").appendText(lines.joinToString("\n", postfix = "\n")) }
            appendToActiveRunLog(lines)
        }
        maybeReportProgress(lines)
    }

    fun clearLogs() {
        synchronized(logLock) {
            _logLines.value = emptyList()
            runCatching { File(context.filesDir, "current_run.log").delete() }
        }
    }

    // ---------------------------------------------------------------------
    // Device / Shizuku
    // ---------------------------------------------------------------------

    fun detectDevice(): DeviceInfo {
        val model = (Build.MODEL ?: "").trim()
        val incremental = Build.VERSION.INCREMENTAL ?: ""
        val kernel = DeviceInfoPanel.kernelRelease()
        val isS25Family = model.startsWith("SM-S931", true) ||
            model.startsWith("SM-S936", true) ||
            model.startsWith("SM-S937", true) ||
            model.startsWith("SM-S938", true)
        val matched: String? = when {
            (model.startsWith("SM-F971", true) || model.startsWith("SM-F976", true)) && kernel.contains("6.12.58") -> "F976X 6.12.58"
            model.startsWith("SM-S948", true) && kernel.contains("6.12.69") -> "S26 Ultra 6.12.69 ZZHK"
            isS25Family && kernel.contains("6.6.127") && incremental.contains("ZZI4", true) -> "S25 6.6.127 ZZI4"
            isS25Family && kernel.contains("6.6.127") && incremental.contains("ZZHL", true) -> "S25 6.6.127 ZZHL"
            isS25Family && kernel.startsWith("6.6.") -> "S93XX (Samsung S25)"
            else -> null
        }
        val soc = DeviceInfoPanel.resolveSocName()
        return DeviceInfo(model, kernel, soc, matched)
    }

    fun shizukuBinderActive(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
    fun shizukuPermissionGranted(): Boolean = runCatching {
        Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)
    fun requestShizukuPermission() { runCatching { Shizuku.requestPermission(0) } }

    // Watchdog réel : withTimeoutOrNull n'interrompt PAS un readLine()/waitFor()
    // bloqué sur un thread — toute commande Shizuku doit avoir un timeout qui
    // détruit le processus et rend la main, sinon le pipeline gèle en silence.
    suspend fun runDiagnosticCommand(cmd: String, useShizuku: Boolean): Int = withContext(Dispatchers.IO) {
        var p: Process? = null
        try {
            val proc = newShellProcess(cmd, useShizuku)
            p = proc
            val outDrain = Thread {
                runCatching {
                    proc.inputStream.use { s ->
                        val b = ByteArray(4096)
                        while (s.read(b) >= 0) { /* drain */ }
                    }
                }
            }.apply { isDaemon = true; start() }
            val errDrain = Thread {
                runCatching {
                    proc.errorStream.use { s ->
                        val b = ByteArray(4096)
                        while (s.read(b) >= 0) { /* drain */ }
                    }
                }
            }.apply { isDaemon = true; start() }
            val ok = proc.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)
            if (!ok) {
                appendLog("[!] Command timed out: ${cmd.take(80)}")
                proc.destroyForcibly()
                outDrain.join(1_000)
                errDrain.join(1_000)
                -2
            } else {
                outDrain.join(1_000)
                errDrain.join(1_000)
                runCatching { proc.exitValue() }.getOrDefault(-1)
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            runCatching { p?.destroyForcibly() }
            throw ce
        } catch (e: Exception) {
            runCatching { p?.destroyForcibly() }
            appendLog("[!] Command failed: ${e.javaClass.simpleName} ${cmd.take(60)}")
            -1
        }
    }

    suspend fun executeCommandAndReturnOutput(cmd: String, useShizuku: Boolean): String = withContext(Dispatchers.IO) {
        try {
            val p = newShellProcess(cmd, useShizuku)
            val sb = StringBuilder()
            val reader = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(p.inputStream)).use { r ->
                        var l: String?
                        while (r.readLine().also { l = it } != null) {
                            synchronized(sb) { sb.append(l).append('\n') }
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val finished = p.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)
            if (!finished) { appendLog("[!] Output command timed out: ${cmd.take(80)}"); p.destroyForcibly() }
            reader.join(2_000)
            synchronized(sb) { sb.toString() }
        } catch (e: Exception) { appendLog("[!] Output command failed: ${e.javaClass.simpleName}"); "" }
    }

    private fun newShellProcess(cmd: String, useShizuku: Boolean): Process {
        if (!useShizuku) {
            return ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
        }
        // The public Shizuku API has NO Shizuku.newProcess — the process service is
        // only exposed through the IShizukuService AIDL (dev.rikka.shizuku:aidl).
        // The old reflection silently threw IllegalArgumentException, which is why
        // the S26 never ran through Shizuku.
        val binder = Shizuku.getBinder()
            ?: throw IllegalStateException("Shizuku binder is null (server not running?)")
        val service = moe.shizuku.server.IShizukuService.Stub.asInterface(binder)
        val remote = service.newProcess(arrayOf("sh", "-c", cmd), null, null)
        return ShizukuProcessAdapter(remote)
    }


    suspend fun runExecutionPipeline(rawProfile: DeviceProfile, useShizukuParam: Boolean): String {
        appendLog("==========================================")
        appendLog("[Pipeline] Start for \"${rawProfile.name}\"")
        val runStartedAt = System.currentTimeMillis()
        beginRunLog(rawProfile.name)

        var profile = rawProfile

        // Un module KernelSU déjà chargé (root classic réussi plus tôt dans ce
        // boot) laisse ses hooks syscall actifs : ils faussent la course
        // pselect/futex du payload, qui rate alors sa fenêtre d'écriture.
        // Tester un profil Next exige un boot vierge.
        if (ksuModuleLoaded()) {
            appendLog("[!] Module KernelSU déjà chargé sur ce boot (root déjà actif).")
            appendLog("[!] Ses hooks syscall faussent la course du payload.")
            appendLog("[!] Pour tester proprement ce profil : REBOOTE d'abord, puis relance.")
        }

        // Shizuku famille S26/Z Fold 8 (ou toggle par profil) : le payload
        // tourne via le shell UID 2000. Les profils Samsung S25 sans fichiers
        // avancés restent en mode Local VALIDÉ (helper --run-payload + oracle
        // physique) : le toggle Shizuku est ignoré pour eux.
        val shizukuProfile = profileNeedsShizuku(profile.name)
        var useShizuku = useShizukuParam || profile.useShizuku
        if (shizukuProfile) useShizuku = true
        if (useShizuku && !shizukuProfile && profile.deviceType == "samsung" && profile.pathCveNormal.isNullOrEmpty()) {
            appendLog("[Mode] Mode Local validé pour ce profil (Shizuku ignoré)")
            useShizuku = false
        }

        // Option "latest from GitHub" : remplacer ksud/.ko embarqués par les
        // dernières versions officielles KernelSU (déconseillé). Sans elle, on
        // utilise les fichiers du profil — testés et prévus pour KernelSU.
        if (useLatestKsu && profile.pathKsud.isNotEmpty()) {
            var files = latestKsuFilesFor(profile)
            if (files == null) {
                appendLog("[KernelSU] Downloading latest KernelSU binaries from GitHub...")
                val res = fetchLatestKsuFor(profile)
                appendLog("[KernelSU] $res")
                files = latestKsuFilesFor(profile)
            }
            if (files != null) {
                appendLog("[KernelSU] Using latest KernelSU binaries (${latestKsuTag()}): ${files.first.name} + ${files.second.name}")
                profile = profile.copy(pathKsud = files.first.absolutePath, pathKo = files.second.absolutePath)
            } else {
                appendLog("[!] Latest binaries unavailable — falling back to the bundled profile files.")
            }
        }

        // IMPORTANT : plus de cache KASLR automatique. Le slide change à CHAQUE boot :
        // réutiliser un offset périmé après un crash/redémarrage = écritures noyau
        // dans le vide = panic en boucle. Seul un offset saisi manuellement est utilisé.
        prefs.edit().remove("kaslr_cache_" + profile.name).apply()
        val rawKaslr = profile.kaslrOffset.trim()
        val kaslr = if (rawKaslr.isNotEmpty() && SAFE_KASLR_RE.matches(rawKaslr)) {
            rawKaslr
        } else {
            if (rawKaslr.isNotEmpty()) appendLog("[!] Ignoring invalid KASLR offset format")
            ""
        }
        if (kaslr.isNotEmpty()) appendLog("[KASLR] Forced Offset : $kaslr (manuel)")

        var process: Process? = null
        var success = false
        var finalStatus = "Crash"
        
        try {
            if (useShizuku) {
                // --- MODE SHIZUKU (Utilisation d'un fichier de log pour ne pas casser l'exploit) ---
                appendLog("[Shizuku] Sanity check (id)…")
                val sanity = executeCommandAndReturnOutput("id; echo rc=\$?", true)
                appendLog("[Shizuku] ${sanity.ifBlank { "NO OUTPUT — Shizuku command channel is broken" }}")
                val logFilePath = "/data/local/tmp/exploit.log"
                runDiagnosticCommand("kill -9 \$(cat /data/local/tmp/exploit.pid) 2>/dev/null; rm -f $logFilePath /data/local/tmp/exploit.pid", true)
                val probeLocal = File(context.getExternalFilesDir(null), "pipeprobe")
                try { context.assets.open("profiles/s26u-zzhk/pipeprobe").use { i -> FileOutputStream(probeLocal).use { o -> i.copyTo(o) } } } catch (_: Exception) {}
                if (probeLocal.exists()) {
                    appendLog("[Probe] Staging pipeprobe…")
                    val cpProbe = runDiagnosticCommand(
                        "cp ${ShizukuShell.shellQuote(probeLocal.absolutePath)} /data/local/tmp/pipeprobe && chmod 755 /data/local/tmp/pipeprobe",
                        true,
                    )
                    if (cpProbe != 0) appendLog("[Probe] Could not stage pipeprobe (rc=$cpProbe) — continuing")
                    val probeOut = executeCommandAndReturnOutput("/data/local/tmp/pipeprobe 2>&1; echo; id; grep -E ^Seccomp|^NoNewPrivs /proc/self/status", true)
                    appendLog("[Probe] ${probeOut.ifBlank { "no output" }}")
                }

                var launchCmd = ""
                // Le payload v10 du S26 est probabiliste : l'hôte peut mourir en
                // pleine course (SIGSEGV userspace) sans que le kernel plante.
                // Sur PC on relance la commande à la main — l'app fait pareil.
                // Data from run boxes: attempt 1 always fails by design, attempt 2+
                // finds the slide, and the probabilistic physrw establishment is
                // ~50/50 per RUN. After a failed run the state clears in ~1 min
                // (proven: Failed at 00:28 -> Success at 00:29 same boot), so the
                // app chains full payload relaunches instead of asking the user
                // to manually re-run — and stops if the pipe budget runs out.
                // S26 / Z Fold 8 (same h8q 6.12 payload family): more retries —
                // the pipe race is probabilistic and the app chains whole runs.
                val maxRelaunches = if (shizukuProfile) 4 else 2
                var relaunches = 0
                if (profile.deviceType == "samsung" && !profile.pathCveNormal.isNullOrEmpty() && !profile.pathCveRoot.isNullOrEmpty()) {
                    appendLog("[Shizuku] Copying advanced CVEs to /data/local/tmp/...")
                    val cveNormalPath = "/data/local/tmp/cve-2026-43499"
                    val cveRootPath = "/data/local/tmp/cve-2026-43499-root"
                    
                    val qCveNormal = ShizukuShell.shellQuote(profile.pathCveNormal)
                    val qCveRoot = ShizukuShell.shellQuote(profile.pathCveRoot)
                    val qKsud = ShizukuShell.shellQuote(profile.pathKsud)
                    val qKo = ShizukuShell.shellQuote(profile.pathKo)
                    runDiagnosticCommand("cp $qCveNormal $cveNormalPath && cp $qCveRoot $cveRootPath && chmod 755 $cveNormalPath $cveRootPath", true)
                    runDiagnosticCommand("cp $qKsud /data/local/tmp/ksud && cp $qKo /data/local/tmp/kernelsu.ko && chmod 755 /data/local/tmp/ksud", true)
                    
                    appendLog("[Exploit] Launching via LD_PRELOAD (Shell UID 2000)...")
                    launchCmd = "LD_PRELOAD=$cveNormalPath /system/bin/true > $logFilePath 2>&1 &"
                } else {
                    appendLog("[Shizuku] Copying to /data/local/tmp/...")
                    val ksudForRun = profile.pathKsud
                    val isNext = profile.flavor == "kernelsu_next"
                    if (isNext) {
                        appendLog("[KernelSU] Next ksud is all-in-one (embedded module) — no external .ko staged.")
                        if (profile.name.startsWith("S25") || profile.name.startsWith("S93")) {
                            appendLog("[KernelSU] S25 Next: custom KDP build (no-patch-text + kprobe fallback).")
                            appendLog("[KernelSU] Its embedded android15-6.6 module is the fixed Next build:")
                            appendLog("[KernelSU] dispatcher failure now fails closed — Samsung fallback hooks engage.")
                        }
                    }
                    val qSo = ShizukuShell.shellQuote(profile.pathSo)
                    val qKo = ShizukuShell.shellQuote(profile.pathKo)
                    val qKsud = ShizukuShell.shellQuote(ksudForRun)
                    val koStage = if (isNext) "" else "cp $qKo /data/local/tmp/kernelsu.ko && "
                    val stageRc = runDiagnosticCommand("cp $qSo /data/local/tmp/cve.so && cp /data/local/tmp/cve.so /data/local/tmp/preload.so && $koStage" +
                        "cp $qKsud /data/local/tmp/ksud && chmod 755 /data/local/tmp/cve.so /data/local/tmp/preload.so /data/local/tmp/ksud", true)
                    val staged = executeCommandAndReturnOutput("ls -la /data/local/tmp/cve.so /data/local/tmp/preload.so /data/local/tmp/ksud 2>&1; md5sum /data/local/tmp/ksud 2>/dev/null", true)
                    appendLog("[Shizuku] Stage rc=$stageRc; files:\n${staged.ifBlank { "NOT VISIBLE — copy failed?" }}")

                    // Le build APP du payload exige CVE43499_ROOT_HELPER (chemin absolu
                    // du helper exécuté en root via umh) — cf. root.c:140. Sans lui :
                    // échec propre "root umh missing CVE43499_ROOT_HELPER".
                    val helperCmd = if (!profile.pathCveRoot.isNullOrEmpty()) {
                        val qHelper = ShizukuShell.shellQuote(profile.pathCveRoot)
                        runDiagnosticCommand("cp $qHelper /data/local/tmp/cve-2026-43499-root && chmod 755 /data/local/tmp/cve-2026-43499-root", true)
                        "CVE43499_ROOT_HELPER=/data/local/tmp/cve-2026-43499-root "
                    } else ""

                    appendLog("[Pre-check] Pipe limits and leftover cleanup...")
                    val pipeInfo = executeCommandAndReturnOutput("echo pipe-max-size=\$(cat /proc/sys/fs/pipe-max-size); echo pipe-soft=\$(cat /proc/sys/fs/pipe-user-pages-soft); echo pipe-hard=\$(cat /proc/sys/fs/pipe-user-pages-hard); echo id=\$(id); echo fcntl-test:\$(LD_PRELOAD= /system/bin/sh -c 'exec 3<>/dev/null; echo test')", true)
                    if (pipeInfo.isNotBlank()) appendLog("[Pre-check] $pipeInfo")
                    runDiagnosticCommand("pkill -f '/data/local/tmp/cve.so' 2>/dev/null; pkill -f '/data/local/tmp/preload.so' 2>/dev/null; sleep 1; true", true)

                    appendLog("[Exploit] Launching via LD_PRELOAD (Shell UID 2000)...")
                    val envVars = "EXPLOIT_ATTEMPTS=24 P0_ATTEMPT_TIMEOUT_SEC=20 $helperCmd"
                    val kaslrEnv = if (kaslr.isNotEmpty()) "SLIDE_P0_OFFSET=${ShizukuShell.shellQuote(kaslr)}" else ""
                    // S26 (preload v10): the validated chain runs inside a live `sh`
                    // (LD_PRELOAD=... sh) — the payload re-execs ROOT_STAGE on sh and its
                    // pipe race needs a host that stays alive. Other profiles keep /system/bin/true.
                    val isS26 = shizukuProfile
                    val host = if (isS26) "sh -c 'sleep 300'" else "/system/bin/true"
                    val cmdString = listOf(envVars.trim(), kaslrEnv, "LD_PRELOAD=/data/local/tmp/cve.so", host, "> $logFilePath 2>&1 & echo \$! > /data/local/tmp/exploit.pid")
                        .filter { it.isNotBlank() }.joinToString(" ")
                    appendLog("[CMD] $cmdString")
                    launchCmd = cmdString
                }

                appendLog("[Logs] Real-time monitoring (Timeout: 15 min)...")
                var lastLog = ""
                var attempts = 0

                var finalLog = ""
                var hostPid = ""
                var pidReadTries = 0
                var epermSeen = false
                while (true) {
                val rc = runDiagnosticCommand(launchCmd, true)
                appendLog("[Exploit] Launch rc=$rc")
                while (attempts < 3600) {
                    attempts++; delay(250)
                    val currentLog = executeCommandAndReturnOutput("cat $logFilePath 2>/dev/null", true)
                    if (currentLog.length > lastLog.length) { appendLog(currentLog.substring(lastLog.length).trim()); lastLog = currentLog }
                    
                    // Succès UNIQUEMENT sur les deux marqueurs exacts du supervisor
                    // (un simple "complete" mid-log comme "wake=1 complete=1" ne compte pas)
                    if (currentLog.contains("done=1 root=1") && currentLog.contains("exploit completed attempt=")) { success = true; break }
                    if (currentLog.contains("pipe overwrite succeeded")) { success = true; break }
                    // preload v10 (S26): marqueurs de la chaîne validée PC
                    if (currentLog.contains("Am I root? uid=0")) { success = true; break }
                    if (currentLog.contains("ksud result=0")) { success = true; break }
                    if (currentLog.contains("F_SETPIPE_SZ") && currentLog.contains("Operation not permitted") && !epermSeen) {
                        epermSeen = true
                        appendLog("[!] F_SETPIPE_SZ EPERM seen (pipe page pressure) — payload retries internally.")
                    }
                    // The payload itself refuses to continue when the boot state is
                    // contaminated (leftover oracle/slab state from previous runs).
                    // Hammering more attempts on a dirty boot only burns the pipe
                    // budget: stop immediately and ask for a reboot.
                    if (currentLog.contains("oracle state dirty")) {
                        appendLog("[!] Payload reports DIRTY ORACLE STATE — this boot is contaminated.")
                        appendLog("[!] REBOOT the phone, then run ONCE. Retrying now is useless.")
                        finalStatus = "Reboot required"
                        break
                    }
                    // Procédure validée (SAVE S26U) : UN run par boot. Si le payload
                    // a déjà raté 8 tentatives internes sur CE boot, relancer ne sert
                    // à rien (l'état slab/pipe est contaminé) : on stoppe net.
                    val internalFail = Regex("pipe flag phase: attempt (\\d+) failed").findAll(currentLog)
                        .maxOfOrNull { it.groupValues[1].toIntOrNull() ?: 0 } ?: 0
                    if (internalFail >= 8 && !success) {
                        appendLog("[!] $internalFail internal attempts failed on this boot — stopping (validated procedure: ONE run per boot).")
                        appendLog("[!] REBOOT the phone, then run ONCE.")
                        finalStatus = "Reboot required"
                        break
                    }
                    if (currentLog.contains("failed") || currentLog.contains("[-] exploit")) { finalStatus = "Failed" }
                    
                    if (shizukuProfile) {
                        // The 6.12 preloads hijack the host process; track the real
                        // host pid instead of guessing process names.
                        if (hostPid.isEmpty() && pidReadTries < 40) {
                            pidReadTries++
                            hostPid = executeCommandAndReturnOutput("cat /data/local/tmp/exploit.pid 2>/dev/null", true).trim()
                        }
                        if (attempts > 12 && hostPid.isNotEmpty()) {
                            val alive = executeCommandAndReturnOutput("test -d /proc/$hostPid && echo a", true).trim().isNotEmpty()
                            if (!alive && !success) { appendLog("[!] Host process (pid $hostPid) died."); break }
                        }
                    } else {
                        val isAlive = executeCommandAndReturnOutput("pidof true 2>/dev/null", true).trim().isNotEmpty()
                        if (attempts > 12 && !isAlive && !success) { appendLog("[!] Process terminated early."); break }
                    }
                }

                finalLog = executeCommandAndReturnOutput("cat $logFilePath 2>/dev/null", true)
                if (finalLog.length > lastLog.length) { appendLog(finalLog.substring(lastLog.length).trim()); lastLog = finalLog }
                if (finalLog.contains("done=1 root=1") && finalLog.contains("exploit completed attempt=")) { success = true }
                if (finalLog.contains("pipe overwrite succeeded")) { success = true }
                if (finalLog.contains("Am I root? uid=0")) { success = true }
                if (finalLog.contains("ksud result=0")) { success = true }
                else if (!success) { finalStatus = if (finalLog.contains("failed")) "Failed" else "Crash" }

                if (success || finalStatus == "Reboot required") break
                if (relaunches >= maxRelaunches) break
                relaunches++
                appendLog("[Retry] No success yet — killing any leftover host and relaunching (retry $relaunches/$maxRelaunches)…")
                runDiagnosticCommand("kill -9 \$(cat /data/local/tmp/exploit.pid) 2>/dev/null; rm -f $logFilePath /data/local/tmp/exploit.pid", true)
                lastLog = ""
                attempts = 0
                hostPid = ""
                pidReadTries = 0
                // Short gap only: a fresh relaunch right after a failure finds a
                // clean pipe/slab state just as well (user-validated timing).
                delay(10_000L)
                }

                if (!success && epermSeen && relaunches >= maxRelaunches) {
                    appendLog("[!] Pipe page budget exhausted — REBOOT the phone, then run once.")
                    finalStatus = "Reboot required"
                }

                if (success) {
                    finalStatus = "Success"
                    appendLog("[Success] Root acquired!")
                    appendLog("[Daemon] Waiting 2s for kernel to stabilize...")
                    delay(2000)
                    
                    if (profile.deviceType == "samsung" && !profile.pathCveNormal.isNullOrEmpty() && !profile.pathCveRoot.isNullOrEmpty()) {
                        appendLog("[Daemon] Injecting KernelSU via cve-2026-43499-root...")
                        val rootCmd = "/system/bin/cp /data/local/tmp/ksud /data/local/tmp/ksud-s25u-kdp && " +
                                      "/system/bin/cp /data/local/tmp/ksud /data/local/tmp/.ksud-stage && " +
                                      "/system/bin/chmod 755 /data/local/tmp/ksud-s25u-kdp /data/local/tmp/.ksud-stage && " +
                                      "/data/local/tmp/ksud-s25u-kdp --late-load"
                        val injectCmd = "/data/local/tmp/cve-2026-43499-root -c '$rootCmd'"
                        appendLog("[Inject CMD] $injectCmd")
                        val injectOutput = executeCommandAndReturnOutput(injectCmd, true)
                        if (injectOutput.isNotBlank()) appendLog("[INJECT] $injectOutput")
                    } else if (shizukuProfile) {
                        appendLog("[Daemon] Injection already done by the preload ROOT_STAGE (cp ksud + late-load).")
                        appendLog("[Pipeline] KernelSU active (check the manager app).")
                    } else {
                        appendLog("[Daemon] Injecting KernelSU via temporary su...")
                        val rootCmd = "/system/bin/cp /data/local/tmp/ksud /data/local/tmp/ksud-s25u-kdp && " +
                                      "/system/bin/cp /data/local/tmp/ksud /data/local/tmp/.ksud-stage && " +
                                      "/system/bin/chmod 755 /data/local/tmp/ksud-s25u-kdp /data/local/tmp/.ksud-stage && " +
                                      "/data/local/tmp/ksud-s25u-kdp --late-load"
                        val injectCmd = "/data/local/tmp/su -c '$rootCmd'"
                        appendLog("[Inject CMD] $injectCmd")
                        val injectOutput = executeCommandAndReturnOutput(injectCmd, true)
                        if (injectOutput.isNotBlank()) appendLog("[INJECT] $injectOutput")
                    }
                    appendLog("[Pipeline] Completed successfully!")
                } else {
                    if (finalLog.isBlank()) {
                        appendLog("[!] /data/local/tmp/exploit.log is EMPTY — the payload never started.")
                        appendLog("[!] Check the [CMD] line above and that /data/local/tmp/cve.so exists.")
                    }
                    appendLog("[Error] Exploit $finalStatus.")
                }

            } else {
                // --- MODE LOCAL INTACT (SAMSUNG) ---
                var logFilePath = ""
                val nativeLibDir = context.applicationInfo.nativeLibraryDir
                val helperFile = File(nativeLibDir, "libcve43499root.so")
                if (!helperFile.exists()) { appendLog("[Error] Helper not found"); return "Failed" }
                val localSoFile = File(context.filesDir, "cve.so")
                File(profile.pathSo).inputStream().use { i -> FileOutputStream(localSoFile).use { o -> i.copyTo(o) } }
                localSoFile.setReadable(true, false); localSoFile.setExecutable(true, false)
                logFilePath = File(context.filesDir, "exploit.log").absolutePath
                File(logFilePath).delete()
                var localRelaunches = 0
                while (true) {
                appendLog("[Exploit] Launching via libcve43499root.so...")
                val pb = ProcessBuilder(helperFile.absolutePath, "--run-payload", localSoFile.absolutePath, helperFile.absolutePath, logFilePath).redirectErrorStream(true)
                if (kaslr.isNotEmpty()) pb.environment()["SLIDE_P0_OFFSET"] = kaslr
                // Requis par le build APP du payload (root.c) : chemin absolu du
                // helper exécuté en root via umh — cf. flux officiel Root-My-Galaxy.
                pb.environment()["CVE43499_ROOT_HELPER"] = helperFile.absolutePath
                pb.environment()["EXPLOIT_ATTEMPTS"] = "24"
                pb.environment()["P0_ATTEMPT_TIMEOUT_SEC"] = "20"
                process = pb.start()

                appendLog("[Logs] Real-time monitoring (Timeout: 15 min)...")
                var lastLog = ""
                var attempts = 0
                
                while (process.isAlive && attempts < 3600) {
                    attempts++; delay(250)
                    val currentLog = if (File(logFilePath).exists()) File(logFilePath).readText() else ""
                    if (currentLog.length > lastLog.length) { appendLog(currentLog.substring(lastLog.length).trim()); lastLog = currentLog }
                    if (currentLog.contains("done=1 root=1") && currentLog.contains("exploit completed attempt=")) { success = true; break }
                    if (currentLog.contains("pipe overwrite succeeded")) { success = true; break }
                    if (currentLog.contains("failed")) { finalStatus = "Failed" }
                    if (!process.isAlive && !currentLog.contains("exploit completed")) { appendLog("[!] Process terminated early."); break }
                }

                val finalLog = if (File(logFilePath).exists()) File(logFilePath).readText() else ""
                if (finalLog.length > lastLog.length) { appendLog(finalLog.substring(lastLog.length).trim()); lastLog = finalLog }
                if (finalLog.contains("done=1 root=1") && finalLog.contains("exploit completed attempt=")) { success = true }
                if (finalLog.contains("pipe overwrite succeeded")) { success = true }
                else if (!success) { val early = process.inputStream?.bufferedReader()?.use { it.readText() }?.trim() ?: ""; if (early.isNotEmpty()) appendLog("[STDOUT] $early") }

                if (success || finalStatus == "Reboot required" || localRelaunches >= 2) break
                localRelaunches++
                appendLog("[Retry] No success yet — relaunching the payload (retry $localRelaunches/2)…")
                runCatching { process.destroyForcibly() }
                attempts = 0
                lastLog = ""
                delay(10_000L)
                }

                if (success) {
                    appendLog("[Success] Root acquired!")
                    val ksudPath = ShizukuShell.shellQuote(profile.pathKsud)
                    val koPath = ShizukuShell.shellQuote(File(profile.pathKo).absolutePath)
                    appendLog("[Daemon] Preparing ksud...")
                    val stageCmd = "/system/bin/mkdir -p /data/adb && /system/bin/cp $ksudPath /data/local/tmp/ksud-s25u-kdp && /system/bin/cp $ksudPath /data/local/tmp/.ksud-stage && /system/bin/cp $koPath /data/local/tmp/kernelsu.ko && /system/bin/chmod 755 /data/local/tmp/ksud-s25u-kdp /data/local/tmp/.ksud-stage"
                    appendLog("[Daemon] Injecting KernelSU (--late-load)...")
                    
                    val helperPath = File(context.applicationInfo.nativeLibraryDir, "libcve43499root.so").absolutePath
                    val stagePb = ProcessBuilder(helperPath, "-c", stageCmd).redirectErrorStream(true)
                    val stageProcess = stagePb.start()
                    val stageThread = Thread {
                        runCatching {
                            BufferedReader(InputStreamReader(stageProcess.inputStream)).use { r ->
                                var sLine: String?
                                while (r.readLine().also { sLine = it } != null) { sLine?.let { appendLog("[STAGE] $it") } }
                            }
                        }
                    }.apply { isDaemon = true; start() }
                    if (!stageProcess.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)) {
                        appendLog("[!] Stage helper timed out after 60s")
                        stageProcess.destroyForcibly()
                    }
                    stageThread.join(2_000)

                    val latePb = ProcessBuilder(helperPath, "--late-load").redirectErrorStream(true)
                    val lateProcess = latePb.start()
                    val lateThread = Thread {
                        runCatching {
                            BufferedReader(InputStreamReader(lateProcess.inputStream)).use { r ->
                                var lLine: String?
                                while (r.readLine().also { lLine = it } != null) { lLine?.let { appendLog("[LATE] $it") } }
                            }
                        }
                    }.apply { isDaemon = true; start() }
                    if (!lateProcess.waitFor(120, java.util.concurrent.TimeUnit.SECONDS)) {
                        appendLog("[!] Late-load helper timed out after 120s")
                        lateProcess.destroyForcibly()
                    }
                    lateThread.join(2_000)
                    
                    appendLog("[Pipeline] Completed successfully!")
                    finalStatus = "Success"
                } else if (finalStatus != "Failed") {
                    appendLog("[Error] Exploit crashed.")
                }
                process.destroyForcibly()
            }
        } catch (e: Exception) { appendLog("[Error] ${e.localizedMessage}") }
        
        if (finalStatus == "Success") markRooted(rawProfile.name)
        // Root My Galaxy style: every run lands in a shareable .txt box.
        endRunLog(finalStatus, rawProfile.name, System.currentTimeMillis() - runStartedAt)
        return finalStatus
    }
}

/** java.lang.Process wrapper around the Shizuku IRemoteProcess binder interface. */
private class ShizukuProcessAdapter(private val remote: moe.shizuku.server.IRemoteProcess) : Process() {

    override fun getOutputStream(): java.io.OutputStream =
        android.os.ParcelFileDescriptor.AutoCloseOutputStream(remote.outputStream)

    override fun getInputStream(): java.io.InputStream =
        android.os.ParcelFileDescriptor.AutoCloseInputStream(remote.inputStream)

    override fun getErrorStream(): java.io.InputStream =
        android.os.ParcelFileDescriptor.AutoCloseInputStream(remote.errorStream)

    override fun waitFor(): Int = remote.waitFor()

    override fun exitValue(): Int = remote.exitValue()

    override fun destroy() = remote.destroy()

    override fun isAlive(): Boolean = remote.alive()

    override fun waitFor(timeout: Long, unit: java.util.concurrent.TimeUnit): Boolean =
        runCatching { remote.waitForTimeout(unit.toMillis(timeout), "MILLISECONDS") }.getOrDefault(false)
}
