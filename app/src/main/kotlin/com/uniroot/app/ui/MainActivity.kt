package com.uniroot.app.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowInsetsController
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.uniroot.app.R
import com.uniroot.app.engine.AppUpdateUiState
import com.uniroot.app.engine.AppUpdater
import com.uniroot.app.engine.DeviceInfoPanel
import com.uniroot.app.engine.DeviceProfile
import com.uniroot.app.engine.DeviceTelemetry
import com.uniroot.app.engine.ExploitMethod
import com.uniroot.app.engine.InstantRoot
import com.uniroot.app.engine.RootEngine
import com.uniroot.app.engine.RunLogFile
import com.uniroot.app.engine.ShizukuShell
import com.uniroot.app.engine.SuManager
import com.uniroot.app.engine.SuManagers
import com.uniroot.app.engine.TimerCatalog
import com.uniroot.app.engine.TimerEngine
import com.uniroot.app.engine.TimerInfo
import com.uniroot.app.engine.TimerOutcome
import com.uniroot.app.engine.WacomEngine
import com.uniroot.app.engine.WacomOutcome
import com.uniroot.app.engine.WacomProfileOption
import com.uniroot.app.newmethod.DfEngine
import com.uniroot.app.newmethod.DfKsudUpdater
import com.uniroot.app.newmethod.KsudClassicProfiles
import com.uniroot.app.newmethod.KsudNextProfile
import com.uniroot.app.newmethod.KsudNextProfiles
import com.uniroot.app.newmethod.KsudUpdateCheckState
import com.uniroot.app.newmethod.NewMethodBootReceiver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File

class MainActivity : ComponentActivity(), Shizuku.OnRequestPermissionResultListener {

    private lateinit var engine: RootEngine

    // Navigation & Defaults (New Exploit + KernelSU Next first and default)
    private var tab by mutableStateOf(UniTab.HOME)
    private var rootMethod by mutableStateOf(ExploitMethod.DirtyFrag)
    private var newMethod by mutableStateOf(true)
    private var ksuNextMode by mutableStateOf(true)
    private var settingsScrollTarget by mutableStateOf<String?>(null)

    // Device telemetry & compatibility
    private var telemetry by mutableStateOf(DeviceTelemetry.placeholder())
    private var telemetryRefreshing by mutableStateOf(false)
    private var autoMatched by mutableStateOf(false)
    private var shizukuActive by mutableStateOf(false)
    private var shizukuPermitted by mutableStateOf(false)

    // Old Method state
    private var shizukuEnabled by mutableStateOf(false)
    private var profiles by mutableStateOf(listOf<DeviceProfile>())
    private var selectedProfileName by mutableStateOf<String?>(null)
    private var useLatestKsu by mutableStateOf(false)
    private var latestKsuTag by mutableStateOf("")
    private var autoRootOnBoot by mutableStateOf(false)
    private var rmgStatus by mutableStateOf("")

    // Shared Shizuku-manager state (Wacom HID / POSIX timer)
    private var suManagers by mutableStateOf<List<SuManager>>(emptyList())
    private var selectedManagerPackage by mutableStateOf<String?>(null)
    private var disableModules by mutableStateOf(false)

    // Wacom HID (CVE-2026-99491) state
    private var wacomProfiles by mutableStateOf<List<WacomProfileOption>>(emptyList())
    private var wacomProfileOverride by mutableStateOf("auto")

    // POSIX CPU timer (CVE-2026-98260) state
    private var timerSamsungMode by mutableStateOf(false)
    private var timerForceProfile by mutableStateOf(false)
    private var timerKeepPermissive by mutableStateOf(false)
    private var timerSoftRestart by mutableStateOf(false)
    private var timerProfileOverride by mutableStateOf("")
    private var timerCatalog by mutableStateOf<TimerCatalog?>(null)
    private var timerInfo by mutableStateOf<TimerInfo?>(null)
    private var timerSamsungManagerProblem by mutableStateOf<String?>(null)

    // Execution sheet & logs
    private var sheetVisible by mutableStateOf(false)
    private var sheetDismissible by mutableStateOf(false)
    private var executionStagingOnly by mutableStateOf(false)
    private var timerInfoGen = 0
    private var permissionTick by mutableIntStateOf(0)
    private var runLogs by mutableStateOf(listOf<RunLogFile>())
    private var logViewerFile by mutableStateOf<RunLogFile?>(null)
    private var logViewerContent by mutableStateOf("")

    // Instant Root
    private var instantRootEnabled by mutableStateOf(false)
    private var instantRootInstalled by mutableStateOf(false)
    private var instantRootOfferVisible by mutableStateOf(false)
    private var keepInstantRootVisible by mutableStateOf(false)
    private var instantRootInstallVisible by mutableStateOf(false)
    private var instantRootLogVisible by mutableStateOf(false)
    private var instantRootLogContent by mutableStateOf("")
    private var superuserNeededVisible by mutableStateOf(false)
    private var injectConfirmVisible by mutableStateOf(false)
    private var pendingInstant: InstantRoot? = null
    private var instantRootPollJob: Job? = null
    private var pendingProfileName by mutableStateOf<String?>(null)

    // New Method state & smart ksud updater
    private var newMethodBootEnabled by mutableStateOf(false)
    private var newMethodSoftReboot by mutableStateOf(true)
    private var newMethodProgress by mutableIntStateOf(0)
    private var newMethodStage by mutableStateOf("")
    private var ksudNextProfiles by mutableStateOf<List<KsudNextProfile>>(emptyList())
    private var ksudNextProfileId by mutableStateOf("")
    private var ksudClassicProfiles by mutableStateOf<List<KsudClassicProfiles.ClassicProfile>>(emptyList())
    private var ksudClassicProfileId by mutableStateOf("")
    private var ksudCheckState by mutableStateOf<KsudUpdateCheckState>(KsudUpdateCheckState.Idle)
    private var ksudUpdateRunning by mutableStateOf(false)
    private var ksudUpdateLog by mutableStateOf("")
    private var ksudUpdateSheetVisible by mutableStateOf(false)
    private var ksudUpdateProgress by mutableIntStateOf(0)
    private var ksudUpdateStage by mutableStateOf("")

    // In-app GitHub self-updater
    private var appUpdateState by mutableStateOf<AppUpdateUiState>(AppUpdateUiState.Idle)
    private var appUpdateSheetVisible by mutableStateOf(false)
    private var appUpdateBannerDismissedTag by mutableStateOf("")
    private var autoCheckAppUpdates by mutableStateOf(true)
    private var appDownloadJob: Job? = null
    private var appUpdateGen: Long = 0L

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread { refreshTelemetryAndRoot() }
    }
    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        runOnUiThread {
            shizukuActive = false
            shizukuPermitted = false
            timerInfo = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = RootEngine(applicationContext)
        Shizuku.addRequestPermissionResultListener(this)
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)

        val cePrefs = getSharedPreferences("uniroot_prefs", MODE_PRIVATE)
        val dePrefs = createDeviceProtectedStorageContext()
            .getSharedPreferences(NewMethodBootReceiver.PREFS, MODE_PRIVATE)

        useLatestKsu = engine.useLatestKsu
        latestKsuTag = engine.latestKsuTag()
        autoRootOnBoot = engine.autoRootOnBoot
        ksuNextMode = engine.ksuFlavor == "kernelsu_next"

        // Restore the selected exploit backend (migrating root_method_new on upgrade).
        rootMethod = engine.exploitMethod
        newMethod = rootMethod == ExploitMethod.DirtyFrag
        wacomProfileOverride = engine.wacomProfileOverride
        timerSamsungMode = engine.timerSamsungMode
        timerForceProfile = engine.timerForceProfile
        timerKeepPermissive = engine.timerKeepPermissive
        timerSoftRestart = engine.timerSoftRestart
        timerProfileOverride = engine.timerProfileOverride
        disableModules = SuManagers.disableModules(this)
        selectedManagerPackage = SuManagers.savedPackage(this)

        // Ensure DE boot prefs mirror default/active flavor so DfBootService never silently uses Classic.
        if (!dePrefs.contains(NewMethodBootReceiver.PREF_NEXT)) {
            dePrefs.edit().putBoolean(NewMethodBootReceiver.PREF_NEXT, ksuNextMode).apply()
        }
        newMethodSoftReboot = dePrefs.getBoolean(NewMethodBootReceiver.PREF_AUTO_SOFT_REBOOT, true)

        // Track New Method boot toggle cleanly in CE prefs while falling back to component state on upgrade.
        val receiverEnabled = runCatching {
            packageManager.getComponentEnabledSetting(
                ComponentName(this, NewMethodBootReceiver::class.java),
            ) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }.getOrDefault(false)
        newMethodBootEnabled = if (cePrefs.contains("new_method_boot_enabled")) {
            cePrefs.getBoolean("new_method_boot_enabled", false)
        } else {
            receiverEnabled && !engine.instantRootEnabled
        }

        autoCheckAppUpdates = AppUpdater.autoCheckEnabled(this)
        appUpdateBannerDismissedTag = AppUpdater.dismissedTag(this)
        instantRootEnabled = engine.instantRootEnabled

        // Move heavy disk/asset/MD5 initialization off the main thread and run APK cleanup
        // sequentially before update checking to avoid racing on cached APKs.
        lifecycleScope.launch {
            val init = withContext(Dispatchers.IO) {
                engine.initialize()
                AppUpdater.cleanupOldApks(this@MainActivity)
                StartupData(
                    wacom = WacomEngine.listProfiles(this@MainActivity),
                    ksudNext = KsudNextProfiles.list(this@MainActivity),
                    ksudNextSel = KsudNextProfiles.selected(this@MainActivity)?.id ?: "",
                    ksudClassic = KsudClassicProfiles.list(this@MainActivity),
                    ksudClassicSel = KsudClassicProfiles.selected(this@MainActivity)?.id ?: "",
                    logs = engine.listRunLogs(),
                    samsungProblem = TimerEngine.samsungManagerProblem(this@MainActivity),
                    helperInstalled = InstantRoot(this@MainActivity).isHelperInstalled(),
                )
            }
            wacomProfiles = init.wacom
            ksudNextProfiles = init.ksudNext
            ksudNextProfileId = init.ksudNextSel
            ksudClassicProfiles = init.ksudClassic
            ksudClassicProfileId = init.ksudClassicSel
            runLogs = init.logs
            timerSamsungManagerProblem = init.samsungProblem
            instantRootEnabled = engine.instantRootEnabled
            instantRootInstalled = init.helperInstalled
            syncBootReceiverEnabled()
            refreshProfiles()
            refreshTimerCatalog()
            refreshTelemetryAndRoot()
            checkRootMyGalaxy(silent = true)

            val resumePendingInstall = AppUpdater.pendingInstallTag(this@MainActivity).isNotEmpty()
            if (autoCheckAppUpdates || resumePendingInstall) {
                checkAppUpdates(forceRefresh = false, openSheet = resumePendingInstall)
            }
            checkKsudUpdates(forceRefresh = false)
        }

        setContent {
            @Suppress("UNUSED_EXPRESSION") permissionTick
            val rooted by engine.rooted.collectAsState()
            val logs by engine.logLines.collectAsState()
            val running by engine.running.collectAsState()

            val activeProfile = remember(profiles, selectedProfileName) {
                profiles.firstOrNull { it.name == selectedProfileName }
            }
            val activeManager = remember(suManagers, selectedManagerPackage) {
                suManagers.firstOrNull { it.packageName == selectedManagerPackage }
            }
            val verdict = remember(
                telemetry, rootMethod, activeProfile, autoMatched, shizukuActive, shizukuPermitted,
                activeManager, suManagers, timerCatalog, timerSamsungMode, timerSamsungManagerProblem,
            ) {
                DeviceInfoPanel.evaluateCompatibility(
                    telemetry = telemetry,
                    newMethod = newMethod,
                    selectedProfile = activeProfile,
                    autoMatched = autoMatched,
                    shizukuActive = shizukuActive,
                    shizukuPermitted = shizukuPermitted,
                    method = rootMethod,
                    selectedManager = activeManager,
                    timerCatalog = timerCatalog,
                    timerSamsungMode = timerSamsungMode,
                    timerSamsungManagerProblem = timerSamsungManagerProblem,
                    hasAnyManager = suManagers.isNotEmpty(),
                )
            }

            val actions = remember {
                object : UniActions {
                    override fun onTabSelected(tab: UniTab) { this@MainActivity.tab = tab }
                    override fun onRun() {
                        when (rootMethod) {
                            ExploitMethod.DirtyFrag -> launchNewMethod()
                            ExploitMethod.Legacy -> launchRun()
                            ExploitMethod.Wacom -> launchWacom()
                            ExploitMethod.Timer -> launchTimer()
                        }
                    }
                    override fun onReopenExecutionSheet() { sheetVisible = true }
                    override fun onDisableRoot() = disableRoot()
                    override fun onOpenActiveManager() = openActiveManager()
                    override fun onRefreshTelemetry() = refreshTelemetryAndRoot()
                    override fun onCopyDiagnostics() {
                        val activeProf = profiles.firstOrNull { it.name == selectedProfileName }
                        val mgr = suManagers.firstOrNull { it.packageName == selectedManagerPackage }
                        val v = DeviceInfoPanel.evaluateCompatibility(
                            telemetry = telemetry,
                            newMethod = newMethod,
                            selectedProfile = activeProf,
                            autoMatched = autoMatched,
                            shizukuActive = shizukuActive,
                            shizukuPermitted = shizukuPermitted,
                            method = rootMethod,
                            selectedManager = mgr,
                            timerCatalog = timerCatalog,
                            timerSamsungMode = timerSamsungMode,
                            timerSamsungManagerProblem = timerSamsungManagerProblem,
                            hasAnyManager = suManagers.isNotEmpty(),
                        )
                        val extra = ArrayList<String>()
                        if (rootMethod.needsShizuku) {
                            extra += "Shizuku:     " + when {
                                shizukuActive && shizukuPermitted -> "binder active · permission granted"
                                shizukuActive -> "binder active · permission required"
                                else -> "not running"
                            }
                            extra += "Su manager:  " + (mgr?.let { "${it.label} ${it.versionName} (${it.packageName})" } ?: "None selected")
                            if (rootMethod == ExploitMethod.Timer) {
                                val effectiveSamsung = timerEffectiveSamsung()
                                extra += "Timer mode:  " + (if (effectiveSamsung) "Samsung chain" else "Generic shell") +
                                    " · profile=" + (timerCatalog?.selected()?.name ?: timerCatalog?.automatic()?.name ?: "none")
                                if (effectiveSamsung) timerSamsungManagerProblem?.let { extra += "Timer mgr:   $it" }
                                timerInfo?.let { info ->
                                    extra += "Timer info:  selinux=${info.selinux} · seccomp=${info.seccomp} · ksud=${info.ksud} · ksu=${if (info.ksu) "active" else "not loaded"}"
                                }
                            }
                        }
                        val report = DeviceInfoPanel.formatDiagnosticsReport(
                            telemetry, v, newMethod, ksuNextMode,
                            method = rootMethod, extraLines = extra,
                        )
                        copyTextToClipboard("uniroot-diagnostics", report, R.string.diagnostics_copied)
                    }
                    override fun onCopyLogs() = copyLogs()
                    override fun onCopyText(text: String) = copyTextToClipboard("uniroot-log", text, R.string.action_copy)
                    override fun onClearLiveLogs() {
                        if (!engine.running.value) engine.clearLogs()
                    }
                    override fun onCloseExecutionSheet() { if (sheetDismissible) sheetVisible = false }

                    override fun onRootMethodChanged(method: ExploitMethod) = selectRootMethod(method)

                    override fun onKsuFlavorChanged(next: Boolean) {
                        ksuNextMode = next
                        engine.ksuFlavor = if (next) "kernelsu_next" else "kernelsu"
                        createDeviceProtectedStorageContext()
                            .getSharedPreferences(NewMethodBootReceiver.PREFS, MODE_PRIVATE)
                            .edit()
                            .putBoolean(NewMethodBootReceiver.PREF_NEXT, next)
                            .apply()
                        refreshProfiles()
                        checkKsudUpdates(forceRefresh = false)
                    }

                    override fun onShizukuPermissionRequest() {
                        if (!ShizukuShell.binderActive()) {
                            Toast.makeText(this@MainActivity, R.string.shizuku_not_running_toast, Toast.LENGTH_LONG).show()
                        } else {
                            engine.requestShizukuPermission()
                        }
                        refreshTelemetryAndRoot()
                    }

                    override fun onSuManagerSelected(packageName: String) {
                        selectedManagerPackage = packageName
                        SuManagers.select(this@MainActivity, packageName)
                        val label = suManagers.firstOrNull { it.packageName == packageName }?.label ?: packageName
                        engine.appendLog("[Engine] KernelSU manager selected: $label ($packageName)")
                        timerSamsungManagerProblem = TimerEngine.samsungManagerProblem(this@MainActivity)
                    }

                    override fun onDisableModulesChanged(enabled: Boolean) {
                        disableModules = enabled
                        SuManagers.setDisableModules(this@MainActivity, enabled)
                    }

                    override fun onWacomProfileChanged(id: String) {
                        wacomProfileOverride = id.ifBlank { "auto" }
                        engine.wacomProfileOverride = wacomProfileOverride
                        engine.appendLog("[Wacom] Profile override: $wacomProfileOverride")
                    }

                    override fun onDeployWacom() = launchWacomDeploy()

                    override fun onCleanWacom() {
                        if (engine.running.value) return
                        val unavailable = ShizukuShell.unavailableReason()
                        if (unavailable != null) {
                            showBlockedExecution(unavailable, requestShizuku = true)
                            return
                        }
                        engine.clearLogs()
                        sheetVisible = true
                        sheetDismissible = false
                        executionStagingOnly = true
                        newMethodProgress = 5
                        newMethodStage = "Cleaning Wacom staged files…"
                        engine.appendLog("[Wacom] Cleaning staged files in ${WacomEngine.WORK}…")
                        lifecycleScope.launch {
                            engine.setRunning(true)
                            try {
                                val ok = withContext(Dispatchers.IO) {
                                    WacomEngine.clean(this@MainActivity) { line ->
                                        engine.appendLog("[Wacom] $line")
                                    }
                                }
                                newMethodProgress = if (ok) 100 else 98
                                newMethodStage = if (ok) "Wacom staged files cleaned" else "Wacom clean failed"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                engine.appendLog("[!] Wacom clean error: ${e.message ?: e.javaClass.simpleName}")
                                newMethodProgress = 98
                                newMethodStage = "Wacom clean failed"
                            } finally {
                                engine.setRunning(false)
                                sheetDismissible = true
                            }
                        }
                    }

                    override fun onTimerSamsungModeChanged(enabled: Boolean) {
                        timerSamsungMode = enabled
                        engine.timerSamsungMode = enabled
                        // A pinned profile decides the endgame; drop it if its
                        // own samsung_mode disagrees with the new switch.
                        val pin = timerProfileOverride.trim()
                        if (pin.isNotEmpty() && pin != "auto") {
                            val pinned = timerCatalog?.profiles?.firstOrNull { it.name == pin }
                            if (pinned != null && pinned.samsung != enabled) {
                                timerProfileOverride = ""
                                engine.timerProfileOverride = ""
                                engine.appendLog("[Timer] Cleared pinned profile $pin (mode switched to ${if (enabled) "Samsung" else "generic"})")
                            }
                        }
                        refreshTimerCatalog()
                        refreshTimerInfo()
                    }

                    override fun onTimerForceProfileChanged(enabled: Boolean) {
                        timerForceProfile = enabled
                        engine.timerForceProfile = enabled
                    }

                    override fun onTimerKeepPermissiveChanged(enabled: Boolean) {
                        timerKeepPermissive = enabled
                        engine.timerKeepPermissive = enabled
                    }

                    override fun onTimerSoftRestartChanged(enabled: Boolean) {
                        timerSoftRestart = enabled
                        engine.timerSoftRestart = enabled
                    }

                    override fun onTimerProfileSelected(name: String) {
                        timerProfileOverride = name
                        engine.timerProfileOverride = name
                        engine.appendLog("[Timer] Profile selection: ${name.ifEmpty { "auto" }}")
                        refreshTimerCatalog()
                    }

                    override fun onDeployTimer(forceBinary: Boolean) = launchTimerDeploy(forceBinary)

                    override fun onCleanTimer() {
                        if (engine.running.value) return
                        val unavailable = ShizukuShell.unavailableReason()
                        if (unavailable != null) {
                            showBlockedExecution(unavailable, requestShizuku = true)
                            return
                        }
                        engine.clearLogs()
                        sheetVisible = true
                        sheetDismissible = false
                        executionStagingOnly = true
                        newMethodProgress = 5
                        newMethodStage = "Cleaning timer staged files…"
                        engine.appendLog("[Timer] Cleaning staged timer files…")
                        lifecycleScope.launch {
                            engine.setRunning(true)
                            try {
                                val ok = withContext(Dispatchers.IO) {
                                    TimerEngine.clean { line ->
                                        engine.appendLog("[Timer] $line")
                                    }
                                }
                                newMethodProgress = if (ok) 100 else 98
                                newMethodStage = if (ok) "Timer staged files cleaned" else "Timer clean failed"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                engine.appendLog("[!] Timer clean error: ${e.message ?: e.javaClass.simpleName}")
                                newMethodProgress = 98
                                newMethodStage = "Timer clean failed"
                            } finally {
                                engine.setRunning(false)
                                sheetDismissible = true
                                refreshTimerInfo()
                            }
                        }
                    }

                    override fun onNewMethodBootChanged(enabled: Boolean) {
                        newMethodBootEnabled = enabled
                        getSharedPreferences("uniroot_prefs", MODE_PRIVATE)
                            .edit().putBoolean("new_method_boot_enabled", enabled).apply()
                        createDeviceProtectedStorageContext()
                            .getSharedPreferences(NewMethodBootReceiver.PREFS, MODE_PRIVATE)
                            .edit()
                            .putBoolean(NewMethodBootReceiver.PREF_NEXT, ksuNextMode)
                            .putBoolean(NewMethodBootReceiver.PREF_AUTO_SOFT_REBOOT, newMethodSoftReboot)
                            .apply()
                        if (enabled && Build.VERSION.SDK_INT >= 33) {
                            runCatching {
                                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 103)
                            }
                        }
                        syncBootReceiverEnabled()
                    }

                    override fun onNewMethodSoftRebootChanged(enabled: Boolean) {
                        newMethodSoftReboot = enabled
                        createDeviceProtectedStorageContext()
                            .getSharedPreferences(NewMethodBootReceiver.PREFS, MODE_PRIVATE)
                            .edit().putBoolean(NewMethodBootReceiver.PREF_AUTO_SOFT_REBOOT, enabled).apply()
                    }

                    override fun onKsudNextProfileChanged(id: String) {
                        ksudNextProfileId = id
                        engine.ksudNextProfile = id
                        val label = ksudNextProfiles.firstOrNull { it.id == id }?.label ?: id
                        engine.appendLog("[NewMethod] ksud Next profile: $label")
                    }

                    override fun onKsudClassicProfileChanged(id: String) {
                        ksudClassicProfileId = id
                        KsudClassicProfiles.setSelected(this@MainActivity, id)
                        engine.appendLog("[NewMethod] ksud Classic profile: $id")
                    }

                    override fun onCheckKsudUpdates(forceRefresh: Boolean) = checkKsudUpdates(forceRefresh)

                    override fun onUpdateKsud(forceRepatch: Boolean) {
                        if (ksudUpdateRunning) return
                        ksudUpdateRunning = true
                        ksudUpdateLog = ""
                        ksudUpdateProgress = 5
                        ksudUpdateStage = "Querying latest release…"
                        ksudUpdateSheetVisible = true
                        val classic = !ksuNextMode
                        lifecycleScope.launch {
                            var active = true
                            var failed = false
                            val result = runCatching {
                                withContext(Dispatchers.IO) {
                                    DfKsudUpdater.run(
                                        context = this@MainActivity,
                                        classic = classic,
                                        forceRepatch = forceRepatch,
                                        onLog = { line ->
                                            runOnUiThread {
                                                if (active) ksudUpdateLog += line + "\n"
                                            }
                                            engine.appendLog("[KsudUpdate] $line")
                                        },
                                        onProgress = { pct, stage ->
                                            runOnUiThread {
                                                if (active) {
                                                    ksudUpdateProgress = pct
                                                    if (stage.isNotEmpty()) ksudUpdateStage = stage
                                                }
                                            }
                                        },
                                    )
                                }
                            }.getOrElse {
                                failed = true
                                "ERROR: ${it.message ?: it.javaClass.simpleName}"
                            }
                            active = false
                            ksudUpdateLog += "\n$result"
                            ksudUpdateStage = result
                            if (!failed) ksudUpdateProgress = 100
                            ksudNextProfiles = KsudNextProfiles.list(this@MainActivity)
                            ksudNextProfileId = KsudNextProfiles.selected(this@MainActivity)?.id ?: ""
                            engine.ksudNextProfile = ksudNextProfileId
                            ksudClassicProfiles = KsudClassicProfiles.list(this@MainActivity)
                            ksudClassicProfileId = KsudClassicProfiles.selected(this@MainActivity)?.id ?: ""
                            ksudUpdateRunning = false
                            checkKsudUpdates(forceRefresh = false)
                        }
                    }

                    override fun onCloseKsudUpdateSheet() {
                        if (!ksudUpdateRunning) ksudUpdateSheetVisible = false
                    }

                    override fun onDeleteKsudProfile(id: String, classic: Boolean) {
                        if (classic) {
                            if (!KsudClassicProfiles.deleteLatest(this@MainActivity)) return
                            engine.appendLog("[KsudUpdate] Classic profile deleted: $id")
                            ksudClassicProfiles = KsudClassicProfiles.list(this@MainActivity)
                            ksudClassicProfileId = KsudClassicProfiles.selected(this@MainActivity)?.id ?: ""
                        } else {
                            if (!KsudNextProfiles.deleteDynamic(this@MainActivity, id)) return
                            engine.appendLog("[KsudUpdate] Next profile deleted: $id")
                            ksudNextProfiles = KsudNextProfiles.list(this@MainActivity)
                            ksudNextProfileId = KsudNextProfiles.selected(this@MainActivity)?.id ?: ""
                            engine.ksudNextProfile = ksudNextProfileId
                        }
                        checkKsudUpdates(forceRefresh = false)
                    }

                    // Old Method
                    override fun onProfileSelected(index: Int) {
                        val newName = profiles.getOrNull(index)?.name
                        if (newName == null || newName == selectedProfileName) return
                        if (instantRootEnabled) {
                            pendingProfileName = newName
                            keepInstantRootVisible = true
                        } else {
                            selectedProfileName = newName
                            autoMatched = false
                        }
                    }

                    override fun onShizukuChanged(enabled: Boolean) { shizukuEnabled = enabled }
                    override fun onResetProfiles() = resetProfiles()
                    override fun onProfileSave(profile: DeviceProfile, originalName: String?) {
                        engine.addOrUpdateProfile(profile, originalName)
                        refreshProfiles()
                        selectedProfileName = profile.name
                        Toast.makeText(this@MainActivity, R.string.profile_saved, Toast.LENGTH_SHORT).show()
                    }

                    override fun onProfileDelete(name: String) {
                        engine.deleteProfile(name)
                        refreshProfiles()
                        if (selectedProfileName == name) {
                            selectedProfileName = matchProfileForActiveFlavor()
                        }
                    }

                    override fun onUseLatestKsuChanged(enabled: Boolean) {
                        useLatestKsu = enabled
                        engine.useLatestKsu = enabled
                        if (enabled) {
                            Toast.makeText(this@MainActivity, R.string.use_latest_enabled_toast, Toast.LENGTH_LONG).show()
                        }
                    }

                    override fun onDownloadLatestKsu() = downloadLatestKsu()

                    override fun onAutoRootChanged(enabled: Boolean) {
                        if (enabled && instantRootEnabled) {
                            Toast.makeText(this@MainActivity, R.string.auto_root_exclusive, Toast.LENGTH_LONG).show()
                            return
                        }
                        autoRootOnBoot = enabled
                        engine.autoRootOnBoot = enabled
                        if (enabled && Build.VERSION.SDK_INT >= 33) {
                            runCatching {
                                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 101)
                            }
                        }
                        if (enabled && !Settings.canDrawOverlays(this@MainActivity)) {
                            runCatching {
                                startActivity(
                                    Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:$packageName"),
                                    ),
                                )
                            }
                        }
                    }

                    override fun onCheckRmg() = checkRootMyGalaxy(silent = false)

                    // Instant Root
                    override fun onInstantRootEnable() { instantRootOfferVisible = false; enableInstantRoot() }
                    override fun onInstantRootNotNow() {
                        instantRootOfferVisible = false
                        engine.instantRootPrompted = true
                        lifecycleScope.launch { delay(12_000); restartKsuManager() }
                    }
                    override fun onKeepInstantRoot(keep: Boolean) {
                        keepInstantRootVisible = false
                        pendingProfileName?.let { selectedProfileName = it }
                        autoMatched = false
                        pendingProfileName = null
                        if (!keep) disableInstantRoot()
                    }
                    override fun onInstantRootEnabledChanged(enabled: Boolean) = applyInstantRootEnabled(enabled)
                    override fun onUninstallHelper() = uninstallHelper()
                    override fun onInstantRootInstallNow() {
                        instantRootInstallVisible = false
                        val intent = InstantRoot(this@MainActivity).helperInstallIntent()
                        if (intent != null) {
                            runCatching { startActivity(intent) }
                                .onFailure { Toast.makeText(this@MainActivity, R.string.instant_root_install_failed, Toast.LENGTH_LONG).show() }
                        } else {
                            Toast.makeText(this@MainActivity, R.string.instant_root_install_failed, Toast.LENGTH_LONG).show()
                        }
                    }
                    override fun onInstantRootInstallLater() { instantRootInstallVisible = false }
                    override fun onOpenInstantRootLog() {
                        instantRootLogVisible = true
                        instantRootLogContent = "Loading…"
                        lifecycleScope.launch {
                            val instant = InstantRoot(this@MainActivity)
                            val sb = StringBuilder(
                                instant.readLog().ifBlank { "No instant root log yet — press Enable first." },
                            )
                            val helperBootLog = withContext(Dispatchers.IO) {
                                instant.su(
                                    "cat /storage/emulated/0/Android/data/${InstantRoot.PKG_REROOT}/files/autoroot.log",
                                    timeoutSec = 20,
                                )?.second
                            }
                            if (!helperBootLog.isNullOrBlank()) {
                                sb.append("\n----- helper boot log (DFReroot) -----\n").append(helperBootLog)
                            }
                            val bootLog = withContext(Dispatchers.IO) {
                                instant.su("cat /data/system/dfreroot-boot.log", timeoutSec = 20)?.second
                            }
                            if (!bootLog.isNullOrBlank()) {
                                sb.append("\n----- /data/system/dfreroot-boot.log -----\n").append(bootLog)
                            }
                            instantRootLogContent = sb.toString()
                        }
                    }
                    override fun onCloseInstantRootLog() { instantRootLogVisible = false }
                    override fun onOpenKsuManager() {
                        superuserNeededVisible = false
                        restartKsuManager()
                    }
                    override fun onDismissSuperuserNeeded() {
                        superuserNeededVisible = false
                        instantRootPollJob?.cancel()
                        instantRootPollJob = null
                    }
                    override fun onInjectContinue() {
                        injectConfirmVisible = false
                        continueInstantRootSetup()
                    }
                    override fun onInjectCancel() {
                        injectConfirmVisible = false
                        pendingInstant?.record("[InstantRoot] Cancelled before injection.")
                        pendingInstant = null
                    }
                    override fun onOpenHelper() {
                        runCatching {
                            startActivity(
                                Intent().setClassName(
                                    InstantRoot.PKG_REROOT,
                                    InstantRoot.PKG_REROOT + ".MainActivity",
                                ).putExtra("manual", true)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }.onFailure {
                            Toast.makeText(this@MainActivity, R.string.instant_root_need_root, Toast.LENGTH_SHORT).show()
                        }
                    }

                    // Run logs
                    override fun onRunLogOpen(file: RunLogFile) {
                        logViewerFile = file
                        logViewerContent = "Loading log…"
                        lifecycleScope.launch {
                            val text = withContext(Dispatchers.IO) {
                                runCatching { file.file.readText() }.getOrDefault("")
                            }
                            if (logViewerFile == file) {
                                logViewerContent = text
                            }
                        }
                    }
                    override fun onRunLogShare(file: RunLogFile) = shareRunLog(file.file)
                    override fun onRunLogDelete(file: RunLogFile) {
                        engine.deleteRunLog(file.file)
                        runLogs = engine.listRunLogs()
                        if (logViewerFile == file) { logViewerFile = null; logViewerContent = "" }
                    }
                    override fun onRunLogViewerClose() { logViewerFile = null; logViewerContent = "" }

                    // App self-updater
                    override fun onCheckAppUpdates(forceRefresh: Boolean, openSheet: Boolean) =
                        checkAppUpdates(forceRefresh, openSheet)
                    override fun onOpenAppUpdateSheet() { appUpdateSheetVisible = true }
                    override fun onCloseAppUpdateSheet() {
                        val busy = appUpdateState is AppUpdateUiState.Downloading || appUpdateState is AppUpdateUiState.Verifying
                        if (!busy) appUpdateSheetVisible = false
                    }
                    override fun onDismissAppUpdateBanner(tag: String) {
                        appUpdateBannerDismissedTag = tag
                        AppUpdater.setDismissedTag(this@MainActivity, tag)
                    }
                    override fun onAutoCheckAppUpdatesChanged(enabled: Boolean) {
                        autoCheckAppUpdates = enabled
                        AppUpdater.setAutoCheckEnabled(this@MainActivity, enabled)
                    }
                    override fun onDownloadAppUpdate() = startAppUpdateDownload()
                    override fun onCancelAppUpdateDownload() {
                        appUpdateGen++
                        appDownloadJob?.cancel()
                        appDownloadJob = null
                        val rel = (appUpdateState as? AppUpdateUiState.Downloading)?.release
                        appUpdateState = if (rel != null) {
                            val current = com.uniroot.app.engine.SemVer.parse(com.uniroot.app.BuildConfig.VERSION_NAME)
                            val remote = com.uniroot.app.engine.SemVer.parse(rel.versionName)
                            if (remote != null && current != null && remote > current) AppUpdateUiState.Available(rel)
                            else AppUpdateUiState.UpToDate(rel, System.currentTimeMillis())
                        } else {
                            AppUpdateUiState.Idle
                        }
                    }
                    override fun onRequestInstallPermission() {
                        val tag = (appUpdateState as? AppUpdateUiState.PermissionRequired)?.release?.tag ?: ""
                        if (tag.isNotEmpty()) AppUpdater.setPendingInstallTag(this@MainActivity, tag)
                        runCatching { startActivity(AppUpdater.unknownSourcesIntent(this@MainActivity)) }
                            .onFailure { Toast.makeText(this@MainActivity, R.string.app_update_install_failed, Toast.LENGTH_LONG).show() }
                    }
                    override fun onInstallAppUpdate() {
                        val st = appUpdateState as? AppUpdateUiState.ReadyToInstall ?: return
                        if (!packageManager.canRequestPackageInstalls()) {
                            AppUpdater.setPendingInstallTag(this@MainActivity, st.release.tag)
                            appUpdateState = AppUpdateUiState.PermissionRequired(
                                st.release, st.apkPath, st.shaSummary, st.downgradeWarning,
                            )
                            return
                        }
                        AppUpdater.setPendingInstallTag(this@MainActivity, "")
                        val intent = AppUpdater.installIntent(this@MainActivity, st.apkPath)
                        if (intent != null) {
                            runCatching { startActivity(intent) }
                                .onFailure { Toast.makeText(this@MainActivity, R.string.app_update_install_failed, Toast.LENGTH_LONG).show() }
                        } else {
                            Toast.makeText(this@MainActivity, R.string.app_update_install_failed, Toast.LENGTH_LONG).show()
                        }
                    }

                    // Settings deep-link
                    override fun onJumpToLegacySettings() {
                        settingsScrollTarget = "legacy"
                        tab = UniTab.SETTINGS
                    }
                    override fun onConsumeSettingsScrollTarget() {
                        settingsScrollTarget = null
                    }
                }
            }

            UniApp(
                state = UniUiState(
                    tab = tab,
                    newMethod = newMethod,
                    method = rootMethod,
                    ksuNextMode = ksuNextMode,
                    rooted = rooted,
                    running = running,
                    telemetry = telemetry,
                    telemetryRefreshing = telemetryRefreshing,
                    compatibility = verdict,
                    shizukuEnabled = shizukuEnabled,
                    shizukuActive = shizukuActive,
                    shizukuPermitted = shizukuPermitted,
                    profiles = profiles,
                    selectedProfileName = selectedProfileName,
                    useLatestKsu = useLatestKsu,
                    latestKsuTag = latestKsuTag,
                    autoRootOnBoot = autoRootOnBoot,
                    rmgStatus = rmgStatus,
                    suManagers = suManagers,
                    selectedManagerPackage = selectedManagerPackage,
                    disableModules = disableModules,
                    wacomProfiles = wacomProfiles,
                    wacomProfileOverride = wacomProfileOverride,
                    timerSamsungMode = timerSamsungMode,
                    timerForceProfile = timerForceProfile,
                    timerKeepPermissive = timerKeepPermissive,
                    timerSoftRestart = timerSoftRestart,
                    timerProfileOverride = timerProfileOverride,
                    timerCatalog = timerCatalog,
                    timerInfo = timerInfo,
                    timerSamsungManagerProblem = timerSamsungManagerProblem,
                    executionSheetVisible = sheetVisible,
                    executionSheetDismissible = sheetDismissible,
                    executionStagingOnly = executionStagingOnly,
                    logLines = logs,
                    runLogs = runLogs,
                    logViewerFile = logViewerFile,
                    logViewerContent = logViewerContent,
                    instantRootEnabled = instantRootEnabled,
                    instantRootInstalled = instantRootInstalled,
                    instantRootOfferVisible = instantRootOfferVisible,
                    keepInstantRootVisible = keepInstantRootVisible,
                    instantRootInstallVisible = instantRootInstallVisible,
                    instantRootLogVisible = instantRootLogVisible,
                    instantRootLogContent = instantRootLogContent,
                    superuserNeededVisible = superuserNeededVisible,
                    injectConfirmVisible = injectConfirmVisible,
                    newMethodBootEnabled = newMethodBootEnabled,
                    newMethodAutoSoftReboot = newMethodSoftReboot,
                    newMethodProgress = newMethodProgress,
                    newMethodStage = newMethodStage,
                    ksudNextProfiles = ksudNextProfiles,
                    ksudNextProfileId = ksudNextProfileId,
                    ksudClassicProfiles = ksudClassicProfiles,
                    ksudClassicProfileId = ksudClassicProfileId,
                    ksudCheckState = ksudCheckState,
                    ksudUpdateRunning = ksudUpdateRunning,
                    ksudUpdateLog = ksudUpdateLog,
                    ksudUpdateSheetVisible = ksudUpdateSheetVisible,
                    ksudUpdateProgress = ksudUpdateProgress,
                    ksudUpdateStage = ksudUpdateStage,
                    appUpdateState = appUpdateState,
                    appUpdateSheetVisible = appUpdateSheetVisible,
                    appUpdateBannerDismissedTag = appUpdateBannerDismissedTag,
                    autoCheckAppUpdates = autoCheckAppUpdates,
                    settingsScrollTarget = settingsScrollTarget,
                ),
                actions = actions,
            )
        }
        setupSystemBars()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        setupSystemBars()
    }

    override fun onDestroy() {
        appDownloadJob?.cancel()
        instantRootPollJob?.cancel()
        super.onDestroy()
        Shizuku.removeRequestPermissionResultListener(this)
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
    }

    override fun onResume() {
        super.onResume()
        checkInstantRootLanding()
        maybeWakeHelper()
        // Auto-advance AppUpdater when returning from "Allow install unknown apps" Settings
        val curUpd = appUpdateState
        if (curUpd is AppUpdateUiState.PermissionRequired && packageManager.canRequestPackageInstalls()) {
            appUpdateState = AppUpdateUiState.ReadyToInstall(
                release = curUpd.release,
                apkPath = curUpd.apkPath,
                shaSummary = curUpd.shaSummary,
                downgradeWarning = curUpd.downgradeWarning,
            )
        }
        // Refresh Shizuku & live device/root telemetry off the main thread
        refreshTelemetryAndRoot()
    }

    override fun onRequestPermissionResult(requestCode: Int, result: Int) {
        permissionTick++
        lifecycleScope.launch {
            val (active, perm) = withContext(Dispatchers.IO) {
                engine.shizukuBinderActive() to engine.shizukuPermissionGranted()
            }
            shizukuActive = active
            shizukuPermitted = perm
            refreshTimerInfo()
        }
    }

    // ------------------------------------------------------------------
    // Telemetry, App Updater & Smart ksud Check
    // ------------------------------------------------------------------

    private fun refreshTelemetryAndRoot() {
        if (telemetryRefreshing) return
        telemetryRefreshing = true
        lifecycleScope.launch {
            try {
                val snap = DeviceInfoPanel.collectSnapshot(this@MainActivity)
                val probe = withContext(Dispatchers.IO) {
                    val active = engine.shizukuBinderActive()
                    val perm = engine.shizukuPermissionGranted()
                    val managers = runCatching { SuManagers.installed(this@MainActivity) }.getOrDefault(emptyList())
                    val saved = SuManagers.savedPackage(this@MainActivity)
                    val samsungProblem = TimerEngine.samsungManagerProblem(this@MainActivity)
                    TelemetryProbe(active, perm, managers, saved, samsungProblem)
                }
                telemetry = snap
                shizukuActive = probe.active
                shizukuPermitted = probe.permitted
                suManagers = probe.managers
                val installed = probe.managers
                selectedManagerPackage = when {
                    probe.saved != null && installed.any { it.packageName == probe.saved } -> probe.saved
                    selectedManagerPackage != null && installed.any { it.packageName == selectedManagerPackage } -> selectedManagerPackage
                    else -> installed.firstOrNull()?.packageName
                }
                timerSamsungManagerProblem = probe.samsungProblem
                engine.setRootedLive(snap.rootedLive)
                refreshTimerInfo()
            } finally {
                telemetryRefreshing = false
            }
        }
    }

    private fun checkAppUpdates(forceRefresh: Boolean, openSheet: Boolean) {
        if (openSheet) appUpdateSheetVisible = true
        val cur = appUpdateState
        if (cur is AppUpdateUiState.Downloading || cur is AppUpdateUiState.Verifying) return
        if (!forceRefresh && (cur is AppUpdateUiState.ReadyToInstall || cur is AppUpdateUiState.PermissionRequired)) return
        val gen = ++appUpdateGen
        if (forceRefresh || cur is AppUpdateUiState.Idle) {
            appUpdateState = AppUpdateUiState.Checking
        }
        lifecycleScope.launch {
            val result = AppUpdater.checkLatest(this@MainActivity, forceRefresh = forceRefresh)
            if (gen != appUpdateGen) return@launch
            val live = appUpdateState
            if (live is AppUpdateUiState.Downloading || live is AppUpdateUiState.Verifying) return@launch
            appUpdateState = result
            if (result is AppUpdateUiState.ReadyToInstall) {
                if (AppUpdater.pendingInstallTag(this@MainActivity) == result.release.tag) {
                    AppUpdater.setPendingInstallTag(this@MainActivity, "")
                    appUpdateSheetVisible = true
                }
            } else if (result is AppUpdateUiState.Available) {
                engine.appendLog("[AppUpdate] New UniRoot Next release available: ${result.release.tag}")
            }
        }
    }

    private fun startAppUpdateDownload() {
        val release = when (val st = appUpdateState) {
            is AppUpdateUiState.Available -> st.release
            is AppUpdateUiState.UpToDate -> st.release
            is AppUpdateUiState.Error -> st.release
            else -> null
        } ?: return

        val gen = ++appUpdateGen
        appDownloadJob?.cancel()
        appUpdateState = AppUpdateUiState.Downloading(release, 0L, release.apkSizeBytes, 0L)
        engine.appendLog("[AppUpdate] Downloading ${release.apkName} (${release.tag})…")

        appDownloadJob = lifecycleScope.launch {
            try {
                val finalState = AppUpdater.downloadAndVerify(
                    context = this@MainActivity,
                    release = release,
                    onProgress = { read, total, speed ->
                        runOnUiThread {
                            if (gen == appUpdateGen) {
                                appUpdateState = AppUpdateUiState.Downloading(release, read, total, speed)
                            }
                        }
                    },
                    onVerifying = { shaOk, sigOk ->
                        runOnUiThread {
                            if (gen == appUpdateGen) {
                                appUpdateState = AppUpdateUiState.Verifying(release, shaOk, sigOk)
                            }
                        }
                    },
                )
                if (gen != appUpdateGen) return@launch
                // Advance generation so any already-queued runOnUiThread callback cannot overwrite finalState
                appUpdateGen++
                appUpdateState = finalState
                if (finalState is AppUpdateUiState.ReadyToInstall) {
                    engine.appendLog("[AppUpdate] Verified ${release.tag} (${finalState.shaSummary})")
                } else if (finalState is AppUpdateUiState.Error) {
                    engine.appendLog("[AppUpdate] Error: ${finalState.message}")
                }
            } catch (_: CancellationException) {
                engine.appendLog("[AppUpdate] Download cancelled")
            }
        }
    }

    private fun checkKsudUpdates(forceRefresh: Boolean) {
        val classic = !ksuNextMode
        val localVer = if (classic) KsudClassicProfiles.highestVersion(this) else KsudNextProfiles.highestVersion(this)
        if (forceRefresh || ksudCheckState is KsudUpdateCheckState.Idle) {
            ksudCheckState = KsudUpdateCheckState.Checking(localVer)
        }
        lifecycleScope.launch {
            val result = DfKsudUpdater.checkLatest(this@MainActivity, classic = classic, forceRefresh = forceRefresh)
            // Ignore stale response if user switched flavor while request was in flight
            if (classic == !ksuNextMode) {
                ksudCheckState = result
            }
        }
    }

    // ------------------------------------------------------------------
    // Profiles, Manager & Logs Helpers
    // ------------------------------------------------------------------

    private fun matchProfileForActiveFlavor(): String? {
        val suffix = if (ksuNextMode) " Next" else ""
        val matched = engine.detectDevice().matchedProfileName
        return matched?.let { m ->
            engine.profileByName(m + suffix)?.name ?: engine.profileByName(m)?.name
        } ?: profiles.firstOrNull { it.name.startsWith("RMG · ") }?.name
    }

    private fun refreshProfiles() {
        val flavor = if (ksuNextMode) "kernelsu_next" else "kernelsu"
        profiles = engine.profiles.filter { it.flavor == flavor }
        if (selectedProfileName == null || profiles.none { it.name == selectedProfileName }) {
            val matched = matchProfileForActiveFlavor()
            selectedProfileName = matched
            autoMatched = matched != null && matched == engine.detectDevice().matchedProfileName?.let { m ->
                val suffix = if (ksuNextMode) " Next" else ""
                engine.profileByName(m + suffix)?.name ?: engine.profileByName(m)?.name
            }
        }
    }

    private fun checkRootMyGalaxy(silent: Boolean) {
        lifecycleScope.launch {
            rmgStatus = engine.checkRootMyGalaxy()
            refreshProfiles()
            if (!silent) Toast.makeText(this@MainActivity, rmgStatus, Toast.LENGTH_LONG).show()
        }
    }

    private fun openActiveManager() {
        val pkg = if (rootMethod.needsShizuku) {
            selectedManager()?.packageName
        } else {
            val (installed, p) = engine.isKsuManagerInstalled(ksuNextMode)
            if (installed) p else null
        }
        if (pkg.isNullOrBlank()) {
            Toast.makeText(this, R.string.manager_not_installed, Toast.LENGTH_LONG).show()
            return
        }
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { startActivity(intent) }
        } else {
            Toast.makeText(this, R.string.manager_not_installed, Toast.LENGTH_LONG).show()
        }
    }

    private fun restartKsuManager() {
        val (installed, pkg) = engine.isKsuManagerInstalled(ksuNextMode)
        if (!installed) {
            Toast.makeText(this, R.string.manager_not_installed, Toast.LENGTH_LONG).show()
            return
        }
        lifecycleScope.launch {
            val stopped = engine.forceStopKsuManager(pkg)
            delay(if (stopped) 800L else 200L)
            val activity = if (pkg.startsWith("com.rifsxd")) {
                "com.rifsxd.ksunext.ui.MainActivity"
            } else {
                "me.weishu.kernelsu.ui.MainActivity"
            }
            val started = engine.startManagerViaShizuku(pkg, activity)
            if (!started) {
                val intent = packageManager.getLaunchIntentForPackage(pkg)
                if (intent != null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { startActivity(intent) }
                }
            }
        }
    }

    private fun downloadLatestKsu() {
        val profile = engine.profileByName(selectedProfileName) ?: run {
            Toast.makeText(this, R.string.no_profile_selected, Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val result = engine.fetchLatestKsuFor(profile)
            engine.appendLog("[KernelSU] $result")
            latestKsuTag = engine.latestKsuTag()
            Toast.makeText(this@MainActivity, result, Toast.LENGTH_LONG).show()
        }
    }

    private fun resetProfiles() {
        engine.resetProfiles()
        refreshProfiles()
        selectedProfileName = matchProfileForActiveFlavor()
        Toast.makeText(this, R.string.reset_done, Toast.LENGTH_SHORT).show()
    }

    private fun copyLogs() {
        val text = engine.logLines.value.joinToString("\n")
        copyTextToClipboard("uniroot-log", text, R.string.action_copy)
    }

    private fun copyTextToClipboard(label: String, text: String, toastRes: Int) {
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, toastRes, Toast.LENGTH_SHORT).show()
    }

    private fun shareRunLog(file: File) {
        runCatching {
            val uri: Uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, file.name))
        }
    }

    // ------------------------------------------------------------------
    // Root Execution Pipelines (New Method & Old Method)
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // Wacom HID / POSIX timer (Shizuku shell methods)
    // ------------------------------------------------------------------

    private data class StartupData(
        val wacom: List<WacomProfileOption>,
        val ksudNext: List<KsudNextProfile>,
        val ksudNextSel: String,
        val ksudClassic: List<KsudClassicProfiles.ClassicProfile>,
        val ksudClassicSel: String,
        val logs: List<RunLogFile>,
        val samsungProblem: String?,
        val helperInstalled: Boolean,
    )

    private data class TelemetryProbe(
        val active: Boolean,
        val permitted: Boolean,
        val managers: List<SuManager>,
        val saved: String?,
        val samsungProblem: String?,
    )

    private fun selectRootMethod(method: ExploitMethod) {
        if (engine.running.value) return
        if (rootMethod == method) return
        rootMethod = method
        newMethod = method == ExploitMethod.DirtyFrag
        engine.exploitMethod = method
        if (method == ExploitMethod.Wacom || method == ExploitMethod.Timer) {
            // Boot auto-root and instant-root staging are DirtyFrag/Legacy only.
            if (newMethodBootEnabled) {
                newMethodBootEnabled = false
                getSharedPreferences("uniroot_prefs", MODE_PRIVATE)
                    .edit().putBoolean("new_method_boot_enabled", false).apply()
            }
            if (autoRootOnBoot) {
                autoRootOnBoot = false
                engine.autoRootOnBoot = false
            }
            syncBootReceiverEnabled()
        }
        when (method) {
            ExploitMethod.DirtyFrag -> {
                engine.appendLog("[Method] DirtyFrag (CVE-2026-43284) selected")
                checkKsudUpdates(forceRefresh = false)
            }
            ExploitMethod.Legacy -> engine.appendLog("[Method] Legacy profiles selected")
            ExploitMethod.Wacom -> engine.appendLog(
                "[Method] Wacom HID (CVE-2026-99491) selected — Shizuku UID 2000 required · BETA / experimental (untested; report issues at https://github.com/MahanYTT/UniRoot-Next/issues)",
            )
            ExploitMethod.Timer -> {
                engine.appendLog(
                    "[Method] POSIX CPU timer (CVE-2026-98260) selected — Shizuku UID 2000 required · BETA / experimental (untested; report issues at https://github.com/MahanYTT/UniRoot-Next/issues)",
                )
                refreshTimerCatalog()
            }
        }
        refreshTimerInfo()
        refreshTelemetryAndRoot()
    }

    private fun selectedManager(): SuManager? =
        suManagers.firstOrNull { it.packageName == selectedManagerPackage } ?: suManagers.firstOrNull()

    /** A pinned profile's own samsung_mode wins over the mode switch. */
    private fun timerEffectiveSamsung(): Boolean =
        timerCatalog?.selected()?.samsung ?: timerSamsungMode

    private fun refreshTimerCatalog() {
        val samsung = timerSamsungMode
        val pin = timerProfileOverride
        lifecycleScope.launch {
            val cat = withContext(Dispatchers.IO) {
                runCatching { TimerEngine.catalog(this@MainActivity, samsung, pin) }.getOrNull()
            }
            if (samsung == timerSamsungMode && pin == timerProfileOverride) {
                timerCatalog = cat
                refreshTimerInfo()
            }
        }
    }

    private fun refreshTimerInfo() {
        val gen = ++timerInfoGen
        if (rootMethod != ExploitMethod.Timer || ShizukuShell.unavailableReason() != null) {
            timerInfo = null
            return
        }
        val samsung = timerEffectiveSamsung()
        lifecycleScope.launch {
            val info = withContext(Dispatchers.IO) {
                runCatching { TimerEngine.info(samsung) }.getOrNull()
            }
            if (gen == timerInfoGen && rootMethod == ExploitMethod.Timer) timerInfo = info
        }
    }

    private fun showBlockedExecution(message: String, requestShizuku: Boolean = false) {
        engine.clearLogs()
        sheetVisible = true
        sheetDismissible = true
        executionStagingOnly = false
        newMethodProgress = 0
        newMethodStage = "Blocked"
        engine.appendLog("[!] $message")
        if (requestShizuku && ShizukuShell.binderActive() && !ShizukuShell.permissionGranted()) {
            engine.appendLog("[!] Requesting Shizuku permission…")
            engine.requestShizukuPermission()
        }
    }

    private fun launchWacomDeploy() {
        if (engine.running.value) return
        val unavailable = ShizukuShell.unavailableReason()
        if (unavailable != null) {
            showBlockedExecution(unavailable, requestShizuku = true)
            return
        }
        engine.clearLogs()
        sheetVisible = true
        sheetDismissible = false
        executionStagingOnly = true
        newMethodProgress = 5
        newMethodStage = "Staging Wacom payload…"
        engine.appendLog("[Wacom] Preparing payload in ${WacomEngine.WORK}… [BETA / experimental — untested; report issues at https://github.com/MahanYTT/UniRoot-Next/issues]")
        lifecycleScope.launch {
            engine.setRunning(true)
            var ok = false
            try {
                ok = withContext(Dispatchers.IO) {
                    WacomEngine.deploy(this@MainActivity) { line ->
                        engine.appendLog(line.trimEnd())
                    }
                }
                newMethodProgress = if (ok) 100 else 98
                newMethodStage = if (ok) "Wacom payload staged" else "Wacom staging failed"
                Toast.makeText(
                    this@MainActivity,
                    if (ok) "Wacom payload staged" else "Wacom staging failed — see log",
                    Toast.LENGTH_SHORT,
                ).show()
            } catch (e: Exception) {
                engine.appendLog("[!] Wacom staging error: ${e.message ?: e.javaClass.simpleName}")
                newMethodProgress = 98
                newMethodStage = "Wacom staging failed"
            } finally {
                engine.setRunning(false)
                sheetDismissible = true
            }
        }
    }

    private fun launchWacom() {
        if (engine.running.value) return
        val unavailable = ShizukuShell.unavailableReason()
        if (unavailable != null) {
            showBlockedExecution(unavailable, requestShizuku = true)
            return
        }
        val manager = selectedManager()
        if (manager == null) {
            showBlockedExecution("No KernelSU manager selected. Install KernelSU / KernelSU-Next / SukiSU and pick it on the Home tab.")
            return
        }
        engine.clearLogs()
        val label = "Wacom HID · ${manager.label}"
        engine.beginRunLog(label)
        val t0 = android.os.SystemClock.elapsedRealtime()
        sheetVisible = true
        sheetDismissible = false
        executionStagingOnly = false
        newMethodProgress = 5
        newMethodStage = "Deploying Wacom payload…"
        engine.appendLog(
            "[Wacom] Wacom HID engine (CVE-2026-99491) — manager ${manager.label} (${manager.packageName}) · " +
                "profile=${wacomProfileOverride} · disable_modules=$disableModules",
        )
        lifecycleScope.launch {
            engine.setRunning(true)
            var status = "Failed"
            try {
                val result = withContext(Dispatchers.IO) {
                    WacomEngine.run(
                        context = this@MainActivity,
                        manager = manager,
                        profileOverride = wacomProfileOverride,
                        disableModules = disableModules,
                        onLog = { line -> engine.appendLog(line.trimEnd()) },
                        onProgress = { pct, stage ->
                            runOnUiThread {
                                newMethodProgress = pct.coerceIn(0, 100)
                                if (stage.isNotEmpty()) newMethodStage = stage
                            }
                        },
                    )
                }
                engine.appendLog("[Wacom] Finished: outcome=${result.outcome} rc=${result.rc} — ${result.message}")
                when (result.outcome) {
                    WacomOutcome.ROOTED -> {
                        newMethodProgress = 100
                        newMethodStage = "Phone rooted ✓"
                        status = "Success"
                        engine.markRooted("Wacom", null)
                        Toast.makeText(this@MainActivity, R.string.phone_rooted_toast, Toast.LENGTH_LONG).show()
                        refreshTelemetryAndRoot()
                    }
                    WacomOutcome.PARKED -> {
                        newMethodProgress = 99
                        newMethodStage = "Exploit parked — reboot required before next run"
                        status = "Parked"
                        Toast.makeText(
                            this@MainActivity,
                            result.message.ifBlank { "Exploit parked — reboot required before next run" },
                            Toast.LENGTH_LONG,
                        ).show()
                        refreshTelemetryAndRoot()
                    }
                    WacomOutcome.FAILED -> {
                        newMethodProgress = 98
                        newMethodStage = "Wacom exploit failed"
                        status = "Failed"
                        Toast.makeText(
                            this@MainActivity,
                            "Wacom exploit failed" + if (result.message.isNotBlank()) ": ${result.message}" else "",
                            Toast.LENGTH_LONG,
                        ).show()
                        refreshTelemetryAndRoot()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Crash"
                engine.appendLog("[!] Wacom unexpected error: ${e.javaClass.simpleName}: ${e.message}")
                newMethodProgress = 98
                newMethodStage = "Wacom exploit failed"
                Toast.makeText(this@MainActivity, "Wacom exploit failed", Toast.LENGTH_LONG).show()
            } finally {
                engine.setRunning(false)
                sheetDismissible = true
                runCatching { engine.endRunLog(status, label, android.os.SystemClock.elapsedRealtime() - t0) }
                runLogs = engine.listRunLogs()
            }
        }
    }

    private fun launchTimerDeploy(forceBinary: Boolean) {
        if (engine.running.value) return
        val unavailable = ShizukuShell.unavailableReason()
        if (unavailable != null) {
            showBlockedExecution(unavailable, requestShizuku = true)
            return
        }
        val samsung = timerEffectiveSamsung()
        engine.clearLogs()
        sheetVisible = true
        sheetDismissible = false
        executionStagingOnly = true
        newMethodProgress = 2
        newMethodStage = "Staging timer exploit…"
        engine.appendLog(
            "[Timer] Preparing POSIX timer (CVE-2026-98260) [BETA / experimental — untested] — " +
                (if (samsung) "Samsung chain" else "generic shell") +
                (if (forceBinary) " · force reinstall binary" else ""),
        )
        lifecycleScope.launch {
            engine.setRunning(true)
            var ok = false
            try {
                val result = withContext(Dispatchers.IO) {
                    TimerEngine.deploy(
                        context = this@MainActivity,
                        samsungMode = samsung,
                        forceBinary = forceBinary,
                        onLog = { line -> engine.appendLog(line.trimEnd()) },
                        onProgress = { pct, stage ->
                            runOnUiThread {
                                newMethodProgress = pct.coerceIn(0, 100)
                                if (stage.isNotEmpty()) newMethodStage = stage
                            }
                        },
                    )
                }
                ok = result.ok
                newMethodProgress = if (result.ok) 100 else 98
                newMethodStage = if (result.ok) "Timer staged: ${result.message}" else "Timer staging failed"
                Toast.makeText(
                    this@MainActivity,
                    if (result.ok) "Timer staged (${result.confCount} profiles)" else "Timer staging failed — see log",
                    Toast.LENGTH_SHORT,
                ).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                engine.appendLog("[!] Timer staging error: ${e.message ?: e.javaClass.simpleName}")
                newMethodProgress = 98
                newMethodStage = "Timer staging failed"
            } finally {
                engine.setRunning(false)
                sheetDismissible = true
                if (ok) refreshTimerInfo()
            }
        }
    }

    private fun launchTimer() {
        if (engine.running.value) return
        val unavailable = ShizukuShell.unavailableReason()
        if (unavailable != null) {
            showBlockedExecution(unavailable, requestShizuku = true)
            return
        }
        val samsung = timerEffectiveSamsung()
        if (samsung) {
            val problem = TimerEngine.samsungManagerProblem(this)
            timerSamsungManagerProblem = problem
            if (problem != null) {
                showBlockedExecution(problem)
                return
            }
        }
        engine.clearLogs()
        val label = "POSIX Timer (${if (samsung) "Samsung" else "generic"})"
        engine.beginRunLog(label)
        val t0 = android.os.SystemClock.elapsedRealtime()
        sheetVisible = true
        sheetDismissible = false
        executionStagingOnly = false
        newMethodProgress = 2
        newMethodStage = if (samsung) "Starting Samsung timer chain…" else "Starting timer exploit…"
        engine.appendLog(
            "[Timer] POSIX CPU timer (CVE-2026-98260) [BETA / experimental — untested] — " +
                (if (samsung) "Samsung chain" else "generic shell") +
                " · profile=${timerProfileOverride.ifBlank { "auto" }}" +
                (if (timerForceProfile) " · force" else "") +
                (if (timerKeepPermissive) " · keep-permissive" else "") +
                (if (timerSoftRestart) " · soft-restart" else ""),
        )
        engine.appendLog("[Timer] This backend is experimental — report issues at https://github.com/MahanYTT/UniRoot-Next/issues")
        lifecycleScope.launch {
            engine.setRunning(true)
            var status = "Failed"
            try {
                val result = withContext(Dispatchers.IO) {
                    TimerEngine.run(
                        context = this@MainActivity,
                        samsungMode = samsung,
                        profileOverride = timerProfileOverride,
                        forceProfile = timerForceProfile,
                        keepPermissive = timerKeepPermissive,
                        softRestart = timerSoftRestart,
                        onLog = { line -> engine.appendLog(line.trimEnd()) },
                        onProgress = { pct, stage ->
                            runOnUiThread {
                                newMethodProgress = pct.coerceIn(0, 100)
                                if (stage.isNotEmpty()) newMethodStage = stage
                            }
                        },
                    )
                }
                engine.appendLog("[Timer] Finished: outcome=${result.outcome} rc=${result.rc} — ${result.message}")
                when (result.outcome) {
                    TimerOutcome.ROOTED -> {
                        newMethodProgress = 100
                        newMethodStage = "Phone rooted ✓"
                        status = "Success"
                        engine.markRooted("Timer", null)
                        Toast.makeText(this@MainActivity, R.string.phone_rooted_toast, Toast.LENGTH_LONG).show()
                        refreshTelemetryAndRoot()
                        refreshTimerInfo()
                    }
                    TimerOutcome.PARKED -> {
                        newMethodProgress = 99
                        newMethodStage = "Exploit parked — reboot required before next run"
                        status = "Parked"
                        Toast.makeText(
                            this@MainActivity,
                            result.message.ifBlank { "Exploit parked — reboot required before next run" },
                            Toast.LENGTH_LONG,
                        ).show()
                        refreshTelemetryAndRoot()
                    }
                    TimerOutcome.FAILED -> {
                        newMethodProgress = 98
                        newMethodStage = "Timer exploit failed"
                        status = "Failed"
                        Toast.makeText(
                            this@MainActivity,
                            "Timer exploit failed" + if (result.message.isNotBlank()) ": ${result.message}" else "",
                            Toast.LENGTH_LONG,
                        ).show()
                        refreshTelemetryAndRoot()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Crash"
                engine.appendLog("[!] Timer unexpected error: ${e.javaClass.simpleName}: ${e.message}")
                newMethodProgress = 98
                newMethodStage = "Timer exploit failed"
                Toast.makeText(this@MainActivity, "Timer exploit failed", Toast.LENGTH_LONG).show()
            } finally {
                engine.setRunning(false)
                sheetDismissible = true
                runCatching { engine.endRunLog(status, label, android.os.SystemClock.elapsedRealtime() - t0) }
                runLogs = engine.listRunLogs()
            }
        }
    }

    private fun launchNewMethod() {
        if (engine.running.value) return
        engine.clearLogs()
        val flavorLabel = if (ksuNextMode) "KernelSU Next" else "KernelSU"
        val profileLabel = "DirtyFrag ($flavorLabel)"
        engine.beginRunLog(profileLabel)
        val t0 = android.os.SystemClock.elapsedRealtime()
        sheetVisible = true
        sheetDismissible = false
        executionStagingOnly = false
        newMethodProgress = 5
        newMethodStage = "Loading DF engine…"
        engine.appendLog("[NewMethod] DirtyFrag engine (CVE-2026-43284) — $flavorLabel")
        lifecycleScope.launch {
            engine.setRunning(true)
            var rc = -1
            var active = true
            var engineSuccess = false
            var bootMarked = false
            try {
                rc = withContext(Dispatchers.IO) {
                    DfEngine.run(
                        this@MainActivity,
                        ksuNextMode,
                        newMethodSoftReboot,
                        { line ->
                            engine.appendLog(line.trimEnd())
                            if (line.contains("***SUCCESS***")) {
                                engineSuccess = true
                                if (!bootMarked) {
                                    bootMarked = true
                                    NewMethodBootReceiver.markBootSucceeded(this@MainActivity)
                                }
                            }
                            // ksud's emulated soft-reboot can kill the app before the
                            // coroutine's finally block runs. Finalize at the engine's
                            // last line so a successful root never ends up as "interrupted".
                            if (engineSuccess && line.contains("* cache dropped")) {
                                if (!bootMarked) {
                                    bootMarked = true
                                    NewMethodBootReceiver.markBootSucceeded(this@MainActivity)
                                }
                                runCatching {
                                    engine.endRunLog("Success", profileLabel,
                                        android.os.SystemClock.elapsedRealtime() - t0)
                                }
                            }
                        },
                        { pct, stage ->
                            runOnUiThread {
                                if (active) {
                                    newMethodProgress = pct
                                    if (stage.isNotEmpty()) newMethodStage = stage
                                }
                            }
                        },
                    )
                }
                active = false
                engine.appendLog("[NewMethod] DF rc=$rc")
                if (rc == 0) {
                    newMethodProgress = 100
                    newMethodStage = "Phone rooted ✓"
                    if (!bootMarked) {
                        bootMarked = true
                        NewMethodBootReceiver.markBootSucceeded(this@MainActivity)
                    }
                    engine.markRooted("DF", if (ksuNextMode) "kernelsu_next" else "kernelsu")
                    Toast.makeText(this@MainActivity, R.string.phone_rooted_toast, Toast.LENGTH_LONG).show()
                    refreshTelemetryAndRoot()
                    // Finalize run log before a zygote soft reboot terminates the app process.
                    runCatching {
                        engine.endRunLog(
                            "Success",
                            profileLabel,
                            android.os.SystemClock.elapsedRealtime() - t0,
                        )
                    }
                    if (ksuNextMode) {
                        val postStatus = withContext(Dispatchers.IO) {
                            DfEngine.finishNextPostRoot(newMethodSoftReboot) { line ->
                                engine.appendLog(line)
                            }
                        }
                        runCatching {
                            engine.updateFinalizedRunLog(
                                "Success",
                                profileLabel,
                                android.os.SystemClock.elapsedRealtime() - t0,
                            )
                        }
                        if (postStatus == DfEngine.PostRootStatus.SU_DENIED) {
                            newMethodProgress = 95
                            newMethodStage = "Grant SU in KernelSU Next Manager"
                            Toast.makeText(
                                this@MainActivity,
                                "Grant UniRoot Next superuser in KernelSU Next Manager for cleanup & soft reboot",
                                Toast.LENGTH_LONG,
                            ).show()
                        } else if (postStatus == DfEngine.PostRootStatus.FAILED) {
                            newMethodProgress = 95
                            newMethodStage = "Root active — post-root cleanup/soft reboot failed"
                        }
                        if (!newMethodSoftReboot || postStatus != DfEngine.PostRootStatus.OK) {
                            delay(2_000)
                            restartKsuManager()
                        }
                    } else if (newMethodSoftReboot) {
                        engine.appendLog("[NewMethod] Auto soft reboot scheduled by ksud…")
                    } else {
                        delay(4_000)
                        restartKsuManager()
                    }
                } else {
                    val (msgRes, stageLabel) = when (rc) {
                        1 -> R.string.new_method_rc_ksud to "ksud exited with error (rc=1)"
                        2 -> R.string.new_method_rc_timeout to "Timed out / check log (rc=2)"
                        3 -> R.string.new_method_rc_patch to "Device may not be vulnerable (rc=3)"
                        df.root.DFBridge.RC_LOG_BUFFER_OFF -> R.string.new_method_rc_logbuffer to "Log buffer is Off"
                        else -> R.string.new_method_failed to "Failed (rc=$rc)"
                    }
                    newMethodStage = stageLabel
                    Toast.makeText(this@MainActivity, msgRes, Toast.LENGTH_LONG).show()
                }
            } finally {
                active = false
                engine.setRunning(false)
                sheetDismissible = true
                runCatching {
                    engine.endRunLog(
                        if (rc == 0) "Success" else "Failed",
                        profileLabel,
                        android.os.SystemClock.elapsedRealtime() - t0,
                    )
                }
                runLogs = engine.listRunLogs()
            }
        }
    }

    private fun launchRun() {
        if (engine.running.value) return
        val profile = engine.profileByName(selectedProfileName) ?: return
        val wantShizuku = RootEngine.profileNeedsShizuku(profile.name) || profile.useShizuku

        if (wantShizuku) {
            if (!engine.shizukuBinderActive()) {
                engine.clearLogs()
                sheetVisible = true
                sheetDismissible = true
                executionStagingOnly = false
                newMethodProgress = 0
                newMethodStage = "Blocked"
                engine.appendLog("[!] Shizuku binder is NOT active.")
                engine.appendLog("[!] Start Shizuku (wireless debugging) first, then run again.")
                return
            }
            if (!engine.shizukuPermissionGranted()) {
                engine.appendLog("[!] Shizuku permission missing — accepting the prompt, run again after.")
                engine.requestShizukuPermission()
                sheetVisible = true
                sheetDismissible = true
                return
            }
            shizukuEnabled = true
        }

        engine.setLastRunProfile(profile.name)
        engine.clearLogs()
        sheetVisible = true
        sheetDismissible = false
        executionStagingOnly = false
        newMethodProgress = 0
        newMethodStage = ""
        if (autoMatched) engine.appendLog("[Mode] Profile auto-detected for this device")
        engine.appendLog("[Mode] " + (if (shizukuEnabled || wantShizuku) "Shizuku (shell UID 2000)" else "Local (app context)"))

        lifecycleScope.launch {
            engine.setRunning(true)
            var status = "Crash"
            try {
                status = engine.runExecutionPipeline(profile, shizukuEnabled || wantShizuku)
                engine.appendLog("[Pipeline] Finished: $status")
                runLogs = engine.listRunLogs()
                if (status == "Success") {
                    withContext(Dispatchers.IO) { engine.refreshRootedLive() }
                    refreshTelemetryAndRoot()
                    delay(1200)
                    sheetVisible = false
                    refreshInstantRootState()
                    val offer = !engine.instantRootEnabled &&
                        !instantRootInstalled && InstantRoot(this@MainActivity).assetsAvailable()
                    if (offer) {
                        instantRootOfferVisible = true
                    } else {
                        delay(12_000)
                        restartKsuManager()
                    }
                }
            } catch (e: Exception) {
                engine.appendLog("[Error] Unexpected: ${e.javaClass.simpleName}: ${e.message}")
                android.util.Log.e("UniRoot", "pipeline failed", e)
                runCatching { engine.abandonActiveRunLog() }
                runLogs = engine.listRunLogs()
            } finally {
                engine.setRunning(false)
                sheetDismissible = true
            }
        }
    }

    // ------------------------------------------------------------------
    // Instant Root (DFReroot second stage — preserved 100%)
    // ------------------------------------------------------------------

    private fun refreshInstantRootState() {
        instantRootEnabled = engine.instantRootEnabled
        instantRootInstalled = InstantRoot(this).isHelperInstalled()
        syncBootReceiverEnabled()
    }

    private fun syncBootReceiverEnabled() {
        val enabled = !rootMethod.needsShizuku && (newMethodBootEnabled || instantRootEnabled)
        val cn = ComponentName(this, NewMethodBootReceiver::class.java)
        runCatching {
            packageManager.setComponentEnabledSetting(
                cn,
                if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
    }

    private fun checkInstantRootLanding() {
        if (rootMethod.needsShizuku) return
        val stage = engine.instantRootSetupStage
        if (stage != RootEngine.INSTANT_STAGE_INJECTED && stage != RootEngine.INSTANT_STAGE_QUIET) return
        val installed = InstantRoot(this).isHelperInstalled()
        if (installed) {
            engine.instantRootEnabled = true
            engine.instantRootSetupStage = ""
            engine.instantRootPrompted = true
            refreshInstantRootState()
            wakeHelperOnce()
            Toast.makeText(this, R.string.instant_root_install_ready, Toast.LENGTH_LONG).show()
            engine.appendLog("[InstantRoot] " + getString(R.string.instant_root_root_current_boot))
        } else if (!instantRootInstallVisible) {
            instantRootInstallVisible = true
        }
    }

    private fun maybeWakeHelper() {
        if (rootMethod.needsShizuku) return
        if (!engine.instantRootEnabled || !instantRootInstalled) return
        val prefs = getSharedPreferences("uniroot_prefs", MODE_PRIVATE)
        if (prefs.getBoolean("helper_woken", false)) return
        wakeHelperOnce()
    }

    private fun wakeHelperOnce() {
        runCatching {
            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    runCatching { InstantRoot(this@MainActivity).unstopHelper() }
                }
            }
            val wake = Intent().setClassName(
                InstantRoot.PKG_REROOT,
                InstantRoot.PKG_REROOT + ".MainActivity",
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(wake)
            getSharedPreferences("uniroot_prefs", MODE_PRIVATE)
                .edit().putBoolean("helper_woken", true).apply()
            lifecycleScope.launch {
                delay(1_500)
                runCatching {
                    startActivity(
                        Intent(this@MainActivity, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    )
                }
            }
        }
    }

    private fun enableInstantRoot() {
        if (rootMethod.needsShizuku) {
            Toast.makeText(this, R.string.instant_root_unsupported_method, Toast.LENGTH_LONG).show()
            return
        }
        val instant = InstantRoot(this) { line -> engine.appendLog(line) }
        if (Build.VERSION.SDK_INT >= 33) {
            runCatching { requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 102) }
        }
        if (!Settings.canDrawOverlays(this)) {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
                )
            }
        }
        instantRootPollJob?.cancel()
        instantRootPollJob = lifecycleScope.launch {
            instant.record(getString(R.string.instant_root_setup_start))
            instant.record(getString(R.string.instant_root_setup_su_wait))
            var suOut = withContext(Dispatchers.IO) { instant.suId(timeoutSec = 8) }
            if (suOut == null) {
                superuserNeededVisible = true
                for (i in 1..48) {
                    delay(5_000)
                    suOut = withContext(Dispatchers.IO) { instant.suId(timeoutSec = 8) }
                    if (suOut != null) break
                }
                superuserNeededVisible = false
            }
            if (suOut == null) {
                instant.record("[InstantRoot] Superuser was not granted in time — allow UniRoot Next in KernelSU (Next) > Superuser, then press Enable again.")
                instant.record(getString(R.string.instant_root_setup_failed))
                Toast.makeText(this@MainActivity, R.string.instant_root_need_root, Toast.LENGTH_LONG).show()
                return@launch
            }
            instant.record("[InstantRoot] Superuser OK")
            Toast.makeText(this@MainActivity, R.string.instant_root_su_ok, Toast.LENGTH_SHORT).show()
            runCatching {
                startActivity(
                    Intent(this@MainActivity, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                )
            }
            delay(1_000)
            if (instant.isHelperInstalled()) {
                withContext(Dispatchers.IO) { instant.setHelperEnabled(true) }
                when (rootMethod) {
                    ExploitMethod.DirtyFrag -> {
                        withContext(Dispatchers.IO) {
                            runCatching {
                                df.root.DFBridge.stageKsud(
                                    this@MainActivity, ksuNextMode, if (ksuNextMode) false else newMethodSoftReboot,
                                    object : df.root.IReporter { override fun report(msg: String?) {} },
                                    null,
                                )
                                val rootFile = df.root.DFBridge.stagedBinaryFile(this@MainActivity, ksuNextMode)
                                if (rootFile.isFile) {
                                    instant.stageProfileKsud(
                                        rootFile.absolutePath,
                                        if (ksuNextMode) "kernelsu_next" else "kernelsu",
                                    )
                                }
                            }
                        }
                    }
                    ExploitMethod.Legacy -> {
                        val usedProfile = engine.profileByName(selectedProfileName)
                        if (usedProfile != null && usedProfile.pathKsud.isNotBlank()) {
                            withContext(Dispatchers.IO) {
                                instant.stageProfileKsud(usedProfile.pathKsud, usedProfile.flavor)
                            }
                        }
                    }
                    else -> instant.record("[InstantRoot] ${rootMethod.storageKey} does not support instant-root staging")
                }
                engine.instantRootEnabled = true
                engine.instantRootPrompted = true
                refreshInstantRootState()
                wakeHelperOnce()
                instant.record("[InstantRoot] Helper already installed — instant root is ON (no reboot needed).")
                Toast.makeText(this@MainActivity, R.string.instant_root_switch_on_toast, Toast.LENGTH_LONG).show()
                return@launch
            }
            pendingInstant = instant
            injectConfirmVisible = true
        }
    }

    private fun continueInstantRootSetup() {
        if (rootMethod.needsShizuku) {
            Toast.makeText(this, R.string.instant_root_unsupported_method, Toast.LENGTH_LONG).show()
            return
        }
        val instant = pendingInstant ?: InstantRoot(this) { line -> engine.appendLog(line) }
        pendingInstant = null
        lifecycleScope.launch {
            Toast.makeText(this@MainActivity, R.string.instant_root_injecting, Toast.LENGTH_SHORT).show()
            val ok = withContext(Dispatchers.IO) { instant.stageApks() && instant.inject() }
            if (!ok) {
                instant.record(getString(R.string.instant_root_setup_failed))
                return@launch
            }
            when (rootMethod) {
                ExploitMethod.DirtyFrag -> {
                    val staged = withContext(Dispatchers.IO) {
                        runCatching {
                            df.root.DFBridge.stageKsud(
                                this@MainActivity, ksuNextMode, if (ksuNextMode) false else newMethodSoftReboot,
                                object : df.root.IReporter { override fun report(msg: String?) {} },
                                null,
                            )
                        }
                        val rootFile = df.root.DFBridge.stagedBinaryFile(this@MainActivity, ksuNextMode)
                        if (rootFile.isFile) instant.stageProfileKsud(rootFile.absolutePath, if (ksuNextMode) "kernelsu_next" else "kernelsu")
                        else false
                    }
                    instant.record(
                        if (staged) "[InstantRoot] new method ksud staged to /data/system/dfreroot-ksud"
                        else "[InstantRoot] new method ksud staging failed — helper will use its bundled fallback",
                    )
                }
                ExploitMethod.Legacy -> {
                    val usedProfile = engine.profileByName(selectedProfileName)
                    val ksudSrc = usedProfile?.pathKsud
                    if (usedProfile != null && !ksudSrc.isNullOrBlank()) {
                        val staged = withContext(Dispatchers.IO) {
                            instant.stageProfileKsud(ksudSrc, usedProfile.flavor)
                        }
                        instant.record(
                            if (staged) "[InstantRoot] profile ksud staged to /data/system/dfreroot-ksud ($ksudSrc)"
                            else "[InstantRoot] profile ksud staging failed — helper will use its bundled fallback",
                        )
                    }
                }
                else -> instant.record("[InstantRoot] ${rootMethod.storageKey} does not support instant-root staging")
            }
            engine.instantRootSetupStage = RootEngine.INSTANT_STAGE_INJECTED
            engine.instantRootEnabled = true
            engine.instantRootPrompted = true
            if (engine.autoRootOnBoot) {
                engine.autoRootOnBoot = false
                autoRootOnBoot = false
            }
            refreshInstantRootState()
            runCatching {
                val nm = getSystemService(NotificationManager::class.java)
                if (nm.getNotificationChannel("auto_root") == null) {
                    nm.createNotificationChannel(
                        NotificationChannel("auto_root", "Auto-root", NotificationManager.IMPORTANCE_DEFAULT),
                    )
                }
                val open = (packageManager.getLaunchIntentForPackage(packageName)
                    ?: Intent(this@MainActivity, MainActivity::class.java))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                val n = Notification.Builder(this@MainActivity, "auto_root")
                    .setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentTitle("UniRoot Next — Instant Root")
                    .setContentText(getString(R.string.instant_root_soft_reboot_notif))
                    .setAutoCancel(true)
                    .setOngoing(true)
                    .setContentIntent(
                        PendingIntent.getActivity(
                            this@MainActivity, 3, open,
                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                        ),
                    )
                    .build()
                nm.notify(45, n)
            }
            instant.record(getString(R.string.instant_root_setup_reboot))
            delay(1_000)
            Toast.makeText(this@MainActivity, R.string.instant_root_restarting, Toast.LENGTH_LONG).show()
            delay(4_000)
            Toast.makeText(this@MainActivity, R.string.instant_root_launch_after, Toast.LENGTH_LONG).show()
            delay(4_000)
            Toast.makeText(this@MainActivity, R.string.instant_root_launch_after, Toast.LENGTH_LONG).show()
            delay(4_000)
            withContext(Dispatchers.IO) { instant.softReboot() }
        }
    }

    private fun uninstallHelper() {
        val instant = InstantRoot(this) { line -> engine.appendLog(line) }
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { instant.uninstallAll() }
            engine.instantRootEnabled = false
            engine.instantRootSetupStage = ""
            refreshInstantRootState()
            Toast.makeText(
                this@MainActivity,
                if (ok) R.string.instant_root_uninstalled else R.string.instant_root_need_root,
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun disableInstantRoot() {
        engine.instantRootEnabled = false
        engine.instantRootSetupStage = ""
        refreshInstantRootState()
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { InstantRoot(this@MainActivity).setHelperEnabled(false) }
            engine.appendLog(if (ok) "[InstantRoot] Helper disabled" else "[InstantRoot] Helper not disabled (no root right now)")
        }
        Toast.makeText(this, R.string.instant_root_disabled_toast, Toast.LENGTH_LONG).show()
    }

    private fun disableRoot() {
        newMethodBootEnabled = false
        getSharedPreferences("uniroot_prefs", MODE_PRIVATE)
            .edit().putBoolean("new_method_boot_enabled", false).apply()
        engine.instantRootEnabled = false
        engine.instantRootSetupStage = ""
        if (engine.autoRootOnBoot) {
            engine.autoRootOnBoot = false
            autoRootOnBoot = false
        }
        refreshInstantRootState()
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { InstantRoot(this@MainActivity).setHelperEnabled(false) }
        }
        Toast.makeText(this, R.string.instant_root_disabled_toast, Toast.LENGTH_LONG).show()
    }

    private fun applyInstantRootEnabled(enabled: Boolean) {
        if (enabled && rootMethod.needsShizuku) {
            Toast.makeText(this, R.string.instant_root_unsupported_method, Toast.LENGTH_LONG).show()
            return
        }
        if (enabled && engine.autoRootOnBoot) {
            engine.autoRootOnBoot = false
            autoRootOnBoot = false
            Toast.makeText(this, R.string.autoroot_disabled_for_instant, Toast.LENGTH_LONG).show()
        }
        if (enabled && !instantRootInstalled) {
            enableInstantRoot()
            return
        }
        engine.instantRootEnabled = enabled
        refreshInstantRootState()
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { InstantRoot(this@MainActivity).setHelperEnabled(enabled) }
        }
        Toast.makeText(
            this,
            if (enabled) R.string.instant_root_switch_on_toast else R.string.instant_root_disabled_toast,
            Toast.LENGTH_LONG,
        ).show()
    }

    private fun setupSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = window.decorView.windowInsetsController ?: return
        val lightStatus = if (resources.getBoolean(R.bool.window_light_status_bar)) {
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
        } else 0
        val lightNavigation = if (resources.getBoolean(R.bool.window_light_navigation_bar)) {
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        } else 0
        controller.setSystemBarsAppearance(
            lightStatus or lightNavigation,
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
        )
    }
}
