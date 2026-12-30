package com.uniroot.app.autoroot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import com.uniroot.app.R
import com.uniroot.app.engine.InstantRoot
import com.uniroot.app.engine.RootEngine
import com.uniroot.app.newmethod.NewMethodBootReceiver
import com.uniroot.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Auto-root on boot: BOOT_COMPLETED -> foreground service -> re-run the last
 * used profile once per fresh boot (boot-count guarded). The single ongoing
 * notification is a promoted live activity (Android 16 ProgressStyle ->
 * Samsung Now Bar / Live notifications) tracking the root stages, with a
 * Stop action. Toasts guide the user: "root starts in 1 minute" at boot,
 * "don't touch the phone" when the exploit runs, and the final result.
 */
class AutoRootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        // Featherweight: only raw prefs here — heavy init happens in the service IO scope.
        val prefs = context.getSharedPreferences("uniroot_prefs", Context.MODE_PRIVATE)
        // Wacom HID / POSIX timer are manual-only: never run boot auto-root or
        // instant-root staging for them. Older installs may not have
        // `exploit_method` yet; fall back to the legacy `root_method_new` flag.
        val storedMethod = prefs.getString("exploit_method", null)
            ?.takeIf { it in setOf("dirtyfrag", "legacy", "wacom", "timer") }
            ?: if (prefs.getBoolean("root_method_new", true)) "dirtyfrag" else "legacy"
        if (storedMethod == "wacom" || storedMethod == "timer") return
        // Instant root: the DFReroot helper re-roots the phone on its own at
        // boot. UniRoot only steps in ONCE, right after the setup soft reboot,
        // to install the system-UID helper (su is still alive then).
        val stage = prefs.getString("instant_root_setup_stage", "") ?: ""
        if (stage == RootEngine.INSTANT_STAGE_INJECTED || stage == RootEngine.INSTANT_STAGE_QUIET) {
            AutoRootService.postInstantRootTapNotification(context)
            return
        }
        // Legacy auto-root is only for the Legacy profiles path; DirtyFrag has
        // its own boot receiver (NewMethodBootReceiver).
        if (storedMethod != "legacy") return
        // Instant root boot re-root now runs through THE shared V3 engine
        // (NewMethodBootReceiver, enabled from the instant root toggle — see
        // MainActivity.syncBootReceiverEnabled). Nothing to do here; auto-root
        // below stays exactly as it was.
        if (prefs.getBoolean("instant_root_enabled", false)) return
        if (!prefs.getBoolean("auto_root_on_boot", false)) return
        if (prefs.getString("last_run_profile", null) == null) return
        if (prefs.getString("profiles_json", null) == null) return
        if (AutoRootService.alreadyRanThisBoot(context)) return

        AutoRootService.startOrSchedule(context)
    }
}

class AutoRootService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var engine: RootEngine
    private val mainHandler = Handler(Looper.getMainLooper())
    private var latestStartId = -1

    /** Toast from any thread (posted to the main looper). */
    private fun toast(text: String, long: Boolean = true) {
        val duration = if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
        mainHandler.post { runCatching { Toast.makeText(applicationContext, text, duration).show() } }
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (intent?.action == ACTION_STOP) {
            stopRequested = true
            hideOverlay()
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            runCatching { stopSelf(startId) }
            return START_NOT_STICKY
        }
        val prefsEarly = getSharedPreferences("uniroot_prefs", Context.MODE_PRIVATE)
        val earlyStage = prefsEarly.getString("instant_root_setup_stage", "") ?: ""
        val earlyInstant = prefsEarly.getBoolean("instant_root_enabled", false) ||
            earlyStage == RootEngine.INSTANT_STAGE_INJECTED || earlyStage == RootEngine.INSTANT_STAGE_QUIET
        ensureChannel()
        val preparingText =
            if (earlyInstant) getString(R.string.instant_root_preparing)
            else getString(R.string.autoroot_preparing)
        val startNotif = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("UniRoot Next")
            .setContentText(preparingText)
            .setOngoing(true)
            .build()
        val fgStarted = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, startNotif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
            } else {
                startForeground(NOTIF_ID, startNotif)
            }
            true
        }.getOrDefault(false)
        if (!fgStarted) {
            if (!running.get()) {
                AutoRootJobService.schedule(applicationContext)
                runCatching { stopSelf(startId) }
            }
            return START_NOT_STICKY
        }
        if (!running.compareAndSet(false, true)) {
            return START_NOT_STICKY
        }
        stopRequested = false
        if (!earlyInstant) {
            toast(getString(R.string.autoroot_start_toast), long = true)
        }
        scope.launch {
            var keepDetached = false
            try {
                // Instant root finish-setup: post a tap-through pointer notification.
                val prefs = getSharedPreferences("uniroot_prefs", Context.MODE_PRIVATE)
                val stage = prefs.getString("instant_root_setup_stage", "") ?: ""
                if (stage == RootEngine.INSTANT_STAGE_INJECTED || stage == RootEngine.INSTANT_STAGE_QUIET) {
                    postInstantRootTapNotification(this@AutoRootService)
                    return@launch
                }

                if (prefs.getBoolean("instant_root_enabled", false)) {
                    runCatching { InstantRoot(applicationContext).ensureNotificationPermission() }
                    toast(getString(R.string.instant_root_will_start))
                    watchInstantRoot()
                    return@launch
                }

                engine = RootEngine(applicationContext)
                runCatching { engine.initialize() }
                val profileName = engine.lastRunProfile()
                val profile = engine.profileByName(profileName) ?: return@launch

                // Once-per-boot guard using kernel boot_id (constant across soft reboots).
                if (alreadyRanThisBoot(applicationContext)) return@launch
                markRanThisBoot(applicationContext)

                val needsShizuku = RootEngine.profileNeedsShizuku(profile.name) || profile.useShizuku
                var status = "Crash"
                keepDetached = true
                updateLive(8, getString(R.string.autoroot_settling))
                if (!waitWithCancel(90_000L)) {
                    keepDetached = false
                    return@launch
                }

                if (needsShizuku) {
                    updateLive(12, getString(R.string.autoroot_waiting_shizuku))
                    if (!waitForShizuku(timeoutMs = 5 * 60_000L)) {
                        postResult(getString(R.string.autoroot_shizuku_missing), success = false)
                        return@launch
                    }
                    if (!engine.shizukuPermissionGranted()) {
                        postResult(getString(R.string.autoroot_permission_missing), success = false)
                        return@launch
                    }
                }

                if (engine.ksuModuleLoaded()) {
                    val loaded = engine.loadedKsuFlavor()
                    if (loaded != null && loaded != profile.flavor) {
                        hideOverlay()
                        postResult(getString(R.string.autoroot_flavor_changed), success = false)
                        return@launch
                    }
                }

                showOverlay(getString(R.string.autoroot_overlay_running))
                toast(getString(R.string.autoroot_dont_touch_until_done))
                launch {
                    delay(8_000L)
                    if (!stopRequested) toast(getString(R.string.autoroot_take_2min))
                }
                updateLive(20, getString(R.string.autoroot_running, profile.name))
                engine.clearLogs()
                engine.progressListener = { p, label -> updateLive(p, "Auto-root: $label") }
                var runAttempt = 0
                while (runAttempt < 3 && !stopRequested) {
                    if (runAttempt > 0) {
                        updateLive(10, getString(R.string.autoroot_retrying, runAttempt))
                        if (!waitWithCancel(10_000L)) break
                    }
                    engine.clearLogs()
                    status = engine.runExecutionPipeline(profile, needsShizuku)
                    if (status == "Success" || status == "Reboot required") break
                    runAttempt++
                }
                engine.progressListener = null

                if (status == "Success") {
                    engine.refreshRootedLive()
                    toast(getString(R.string.autoroot_run_success))
                    postResult(getString(R.string.autoroot_run_success), success = true)
                } else {
                    toast(getString(R.string.autoroot_run_failed))
                    postResult(getString(R.string.autoroot_run_failed), success = false)
                }
            } catch (e: Exception) {
                postResult("Auto-root error: ${e.message}", success = false)
            } finally {
                hideOverlay()
                running.set(false)
                runCatching {
                    stopForeground(if (keepDetached) STOP_FOREGROUND_DETACH else STOP_FOREGROUND_REMOVE)
                }
                runCatching {
                    if (latestStartId >= 0) stopSelf(latestStartId) else stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        handleTimeout(startId)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleTimeout(startId)
    }

    private fun handleTimeout(startId: Int) {
        stopRequested = true
        hideOverlay()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching { stopSelf(maxOf(startId, latestStartId)) }
    }

    /**
     * Instant-root boot: DFReroot re-roots ~1-2 min after boot. Watch for the
     * su channel to come back and confirm with a mini bottom popup.
     */
    /** Waits for DFReroot to restore root. True = root is back. */
    /** Watches for DFReroot to restore root and confirms with a mini popup. */
    private suspend fun watchInstantRoot() {
        // ONE notification — the live one (NOTIF_ID) — carries the whole
        // flow: will start -> scanning (2 s scan, exact timing) -> final
        // result posted by the caller after stopForeground. Toasts are a
        // best-effort bonus only.
        updateLive(15, getString(R.string.instant_root_will_start))
        if (!waitWithCancel(15_000L)) return
        val instant = InstantRoot(applicationContext)
        var elapsed = 0
        for (i in 1..450) {
            if (stopRequested) return
            val rooted = instant.rootSignals() || instant.suId(timeoutSec = 3) != null
            if (rooted) {
                // su just came up: grant notifications NOW if the user had
                // not, so the final notification is actually visible.
                val ns = instant.ensureNotificationPermission()
                android.util.Log.i("AutoRoot", "notification grant: $ns")
                toast(getString(R.string.phone_rooted_toast))
                postResult(getString(R.string.instant_root_rooted_notif), success = true)
                // Managers cache their "working" state: force-stop both so the
                // next open shows the fresh, live root.
                runCatching { instant.su("am force-stop me.weishu.kernelsu; am force-stop com.rifsxd.ksunext", timeoutSec = 20) }
                return
            }
            elapsed += 2
            if (elapsed % 10 == 0) {
                updateLive(
                    (20 + elapsed / 4).coerceAtMost(90),
                    getString(R.string.instant_root_scanning, elapsed),
                )
            }
            delay(2_000L)
        }
        // ~20 min without root: report it with instant-root wording.
        postResult(getString(R.string.instant_root_watch_failed), success = false)
    }

    private fun notifyBoot(text: String) = runCatching {
        ensureChannel(this)
        val manager = getSystemService(NotificationManager::class.java) ?: return@runCatching
        val open = selfLaunchIntent(this)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("UniRoot Next — Instant Root")
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this@AutoRootService, 4, open,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            .build()
        manager.notify(BOOT_NOTIF_ID, n)
    }.getOrDefault(Unit)

    /** Waits [totalMs] in 1 s steps; returns false as soon as the user pressed Stop. */
    private suspend fun waitWithCancel(totalMs: Long): Boolean {
        var waited = 0L
        while (waited < totalMs) {
            if (stopRequested) return false
            delay(1_000L)
            waited += 1_000L
        }
        return !stopRequested
    }

    private suspend fun waitForShizuku(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (stopRequested) return false
            if (Shizuku.pingBinder()) {
                if (engine.shizukuPermissionGranted()) return true
            }
            delay(5_000L)
        }
        return false
    }

    private var overlayView: View? = null
    private var lastBuilt: Notification? = null

    /** Always-on-top banner shown only while the exploit is actually running. */
    private fun showOverlay(text: String) {
        if (!AndroidSettings.canDrawOverlays(this)) return
        mainHandler.post {
            runCatching {
                val wm = getSystemService(WindowManager::class.java)
                overlayView?.let { runCatching { wm.removeView(it) } }
                val tv = TextView(this).apply {
                    this.text = text
                    setTextColor(-0x1)
                    setBackgroundColor(0xCC101820.toInt())
                    gravity = Gravity.CENTER
                    setPadding(32, 28, 32, 28)
                    textSize = 16f
                }
                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    android.graphics.PixelFormat.TRANSLUCENT,
                )
                params.gravity = Gravity.TOP
                wm.addView(tv, params)
                overlayView = tv
            }
        }
    }

    private fun hideOverlay() {
        mainHandler.post {
            overlayView?.let { v -> runCatching { getSystemService(WindowManager::class.java).removeView(v) } }
            overlayView = null
        }
    }

    /**
     * THE single notification: foreground service + promoted live activity
     * (Android 16 ProgressStyle -> Samsung Now Bar) + Stop action.
     */
    private fun ensureChannel() = ensureChannel(this)

    private fun postLive(progress: Int, text: String, withStop: Boolean) = runCatching {
        ensureChannel()
        val manager = getSystemService(NotificationManager::class.java)
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("UniRoot Next")
            .setContentText(text)
            .setOngoing(true)
        if (android.os.Build.VERSION.SDK_INT >= 36) {
            builder.setStyle(
                Notification.ProgressStyle()
                    .setProgress(progress.coerceIn(0, 100))
            )
            // Ask the system to promote this notification (Now Bar / lock screen).
            runCatching { builder.setRequestPromotedOngoing(true) }
            builder.extras.putBoolean("android.requestPromotedOngoing", true)
            runCatching { builder.setShortCriticalText(text) }
        } else {
            builder.setProgress(100, progress.coerceIn(0, 100), progress in 1..99)
        }
        if (withStop) {
            val stopIntent = PendingIntent.getService(
                this, 0,
                Intent(this, AutoRootService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                    getString(R.string.autoroot_stop),
                    stopIntent,
                ).build(),
            )
        }
        val notif = builder.build()
        lastBuilt = notif
        manager.notify(NOTIF_ID, notif)
    }.getOrDefault(Unit)

    private fun updateLive(progress: Int, text: String) {
        postLive(progress, text, withStop = true)
    }

    /** Updates the live notification with the final result and detaches it. */
    private fun postResult(text: String, success: Boolean) = runCatching {
        val manager = getSystemService(NotificationManager::class.java)
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(if (success) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
            .setContentTitle(if (success) "UniRoot Next — rooted" else "UniRoot Next — auto-root failed")
            .setContentText(text)
            .setAutoCancel(true)
        if (success) {
            // Open the manager of the flavor that was actually rooted
            // (recorded at root time) — never the other one.
            val next = getSharedPreferences("uniroot_prefs", Context.MODE_PRIVATE)
                .getString("loaded_flavor", "kernelsu_next") == "kernelsu_next"
            val candidates = if (next) listOf("com.rifsxd.ksunext", "com.rifsxd.ksunext.debug")
            else listOf("me.weishu.kernelsu", "me.weishu.kernelsu.pr")
            val launch = candidates.firstNotNullOfOrNull { pkg ->
                packageManager.getLaunchIntentForPackage(pkg)
            }
            launch?.let { intent ->
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val pi = PendingIntent.getActivity(
                    this, 1, intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                builder.addAction(
                    Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_manage),
                        getString(R.string.open_manager, if (next) "KernelSU Next" else "KernelSU"),
                        pi,
                    ).build(),
                )
            }
        }
        manager.notify(RESULT_NOTIF_ID, builder.build())
    }.getOrDefault(Unit)

    override fun onDestroy() {
        stopRequested = true
        hideOverlay()
        running.set(false)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "auto_root"
        private const val NOTIF_ID = 41
        private const val RESULT_NOTIF_ID = 42
        private const val BOOT_NOTIF_ID = 43
        private const val PREF_LAST_BOOT_ID = "auto_root_boot_id"
        const val ACTION_STOP = "com.uniroot.app.autoroot.STOP"
        @Volatile var stopRequested = false
        internal val running = AtomicBoolean(false)

        fun selfLaunchIntent(context: Context): Intent =
            (context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?: Intent(context, MainActivity::class.java))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

        fun ensureChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val existing = manager.getNotificationChannel(CHANNEL)
            when {
                existing == null -> manager.createNotificationChannel(
                    NotificationChannel(CHANNEL, "Auto-root", NotificationManager.IMPORTANCE_DEFAULT),
                )
                existing.importance < NotificationManager.IMPORTANCE_DEFAULT -> {
                    manager.deleteNotificationChannel(CHANNEL)
                    manager.createNotificationChannel(
                        NotificationChannel(CHANNEL, "Auto-root", NotificationManager.IMPORTANCE_DEFAULT),
                    )
                }
            }
        }

        fun postInstantRootTapNotification(context: Context) {
            runCatching {
                val manager = context.getSystemService(NotificationManager::class.java) ?: return
                ensureChannel(context)
                val open = selfLaunchIntent(context)
                val builder = Notification.Builder(context, CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentTitle(context.getString(R.string.instant_root_finish_title))
                    .setContentText(context.getString(R.string.instant_root_fallback))
                    .setAutoCancel(true)
                    .setContentIntent(
                        PendingIntent.getActivity(
                            context, 2, open,
                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                        ),
                    )
                manager.notify(RESULT_NOTIF_ID, builder.build())
            }
        }

        fun alreadyRanThisBoot(context: Context): Boolean {
            val prefs = context.getSharedPreferences("uniroot_prefs", Context.MODE_PRIVATE)
            val bootId = NewMethodBootReceiver.currentBootId()
            if (bootId != null) {
                return prefs.getString(PREF_LAST_BOOT_ID, null) == bootId
            }
            val bootCount = runCatching {
                AndroidSettings.Global.getInt(context.contentResolver, AndroidSettings.Global.BOOT_COUNT, -1)
            }.getOrDefault(-1)
            return bootCount >= 0 && prefs.getInt("auto_root_boot_count", -1) == bootCount
        }

        fun markRanThisBoot(context: Context) {
            val prefs = context.getSharedPreferences("uniroot_prefs", Context.MODE_PRIVATE)
            val bootId = NewMethodBootReceiver.currentBootId()
            val bootCount = runCatching {
                AndroidSettings.Global.getInt(context.contentResolver, AndroidSettings.Global.BOOT_COUNT, -1)
            }.getOrDefault(-1)
            prefs.edit().apply {
                if (bootId != null) putString(PREF_LAST_BOOT_ID, bootId)
                if (bootCount >= 0) putInt("auto_root_boot_count", bootCount)
            }.commit()
        }

        fun startOrSchedule(context: Context) {
            try {
                context.startForegroundService(Intent(context, AutoRootService::class.java))
            } catch (_: Throwable) {
                AutoRootJobService.schedule(context)
            }
        }
    }
}

/** JobScheduler fallback when Android 15+ blocks boot-time foreground service startup. */
class AutoRootJobService : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters): Boolean {
        if (!AutoRootService.running.compareAndSet(false, true)) return false
        AutoRootService.stopRequested = false
        scope.launch {
            try {
                val engine = RootEngine(applicationContext)
                runCatching { engine.initialize() }
                val profile = engine.profileByName(engine.lastRunProfile()) ?: return@launch
                if (AutoRootService.alreadyRanThisBoot(applicationContext)) return@launch
                AutoRootService.markRanThisBoot(applicationContext)
                val needsShizuku = RootEngine.profileNeedsShizuku(profile.name) || profile.useShizuku
                delay(90_000L)
                if (AutoRootService.stopRequested) return@launch
                if (needsShizuku) {
                    val deadline = System.currentTimeMillis() + 5 * 60_000L
                    var ready = false
                    while (System.currentTimeMillis() < deadline && !AutoRootService.stopRequested) {
                        if (Shizuku.pingBinder() && engine.shizukuPermissionGranted()) {
                            ready = true
                            break
                        }
                        delay(5_000L)
                    }
                    if (!ready) return@launch
                }
                if (engine.ksuModuleLoaded()) {
                    val loaded = engine.loadedKsuFlavor()
                    if (loaded != null && loaded != profile.flavor) return@launch
                }
                engine.clearLogs()
                engine.runExecutionPipeline(profile, needsShizuku)
            } finally {
                AutoRootService.running.set(false)
                runCatching { jobFinished(params, false) }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        AutoRootService.stopRequested = true
        scope.cancel()
        AutoRootService.running.set(false)
        return false
    }

    companion object {
        private const val JOB_ID = 1041

        fun schedule(context: Context) {
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            val cm = ComponentName(context, AutoRootJobService::class.java)
            val expedited = JobInfo.Builder(JOB_ID, cm).setExpedited(true).build()
            if (runCatching { js.schedule(expedited) == JobScheduler.RESULT_SUCCESS }.getOrDefault(false)) {
                return
            }
            val fallback = JobInfo.Builder(JOB_ID, cm).setOverrideDeadline(0L).build()
            runCatching { js.schedule(fallback) }
        }
    }
}

/**
 * Receives PackageInstaller session status for the helper install fired at
 * boot (soft-reboot finish-setup): starts the system confirm dialog when a
 * user action is pending, celebrates "Instant Root is set up" on success.
 */
class InstallStatusReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(
            android.content.pm.PackageInstaller.EXTRA_STATUS,
            android.content.pm.PackageInstaller.STATUS_FAILURE,
        )
        when (status) {
            android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm: Intent? = if (android.os.Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val started = confirm != null && runCatching { context.startActivity(confirm) }.isSuccess
                if (!started) {
                    AutoRootService.postInstantRootTapNotification(context)
                }
            }
            android.content.pm.PackageInstaller.STATUS_SUCCESS -> {
                val prefs = context.getSharedPreferences("uniroot_prefs", Context.MODE_PRIVATE)
                prefs.edit()
                    .putString("instant_root_setup_stage", "")
                    .putBoolean("instant_root_enabled", true)
                    .apply()
                val method = prefs.getString("exploit_method", null)
                if (method != "wacom" && method != "timer") {
                    runCatching {
                        context.packageManager.setComponentEnabledSetting(
                            ComponentName(context, NewMethodBootReceiver::class.java),
                            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                            PackageManager.DONT_KILL_APP,
                        )
                    }
                }
                Toast.makeText(
                    context,
                    context.getString(R.string.instant_root_install_ready),
                    Toast.LENGTH_LONG,
                ).show()
            }
            else -> {
                val msg = intent.getStringExtra(android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE)
                    ?: "failure $status"
                Toast.makeText(
                    context,
                    context.getString(R.string.instant_root_setup_failed) + " ($msg)",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }
}
