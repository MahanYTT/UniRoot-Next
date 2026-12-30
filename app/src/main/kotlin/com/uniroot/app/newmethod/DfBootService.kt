package com.uniroot.app.newmethod

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shared boot-run executor used by both [DfBootService] (foreground
 * `shortService`, preferred path) and [DfBootJobService] (JobScheduler
 * fallback when a boot-time FGS is refused by Android 15+ or the OEM).
 *
 * The ENGINE IS UNTOUCHED (DfEngine / DFBridge / the proven 4.4.53 libs).
 * Orchestration:
 *  1. a partial WakeLock keeps the CPU awake (the dirtyfrag6 trick)
 *  2. settle for a few seconds after BOOT_COMPLETED
 *  3. run DfEngine; up to 4 attempts 20 s apart while /dev/df is absent
 *     (fits comfortably inside the 3-minute shortService window)
 *  4. every line lands in new-method-boot.log AND logcat (tag UniRootNM)
 */
internal object DfBootRunner {
    const val TAG = "UniRootNM"

    private const val SETTLE_DELAY_MS = 5_000L
    private const val MAX_ATTEMPTS = 4
    private const val RETRY_DELAY_MS = 20_000L
    private const val WAKELOCK_TIMEOUT_MS = 180_000L

    private val running = AtomicBoolean(false)

    /** Appends one timestamped line to the boot log and mirrors it to logcat. */
    fun bootLog(context: Context, line: String) {
        Log.i(TAG, line)
        runCatching {
            val dir = context.getExternalFilesDir(null) ?: return
            val ts = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            File(dir, "new-method-boot.log").appendText("$ts $line\n")
        }
    }

    /**
     * Runs the boot auto-root sequence once (guarded by [running]).
     * Returns true when the device is hooked (/dev/df present or rc == 0).
     */
    fun runBoot(context: Context, mode: String, isCancelled: () -> Boolean): Boolean {
        if (!running.compareAndSet(false, true)) {
            bootLog(context, "boot run already in progress — skip ($mode)")
            return false
        }
        val appContext = context.applicationContext
        val wl = appContext.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "UniRoot:dfboot")
        runCatching { wl.acquire(WAKELOCK_TIMEOUT_MS) }
        try {
            val prefs = appContext.createDeviceProtectedStorageContext()
                .getSharedPreferences(NewMethodBootReceiver.PREFS, Context.MODE_PRIVATE)
            val next = prefs.getBoolean(NewMethodBootReceiver.PREF_NEXT, true)
            val softReboot = prefs.getBoolean(NewMethodBootReceiver.PREF_AUTO_SOFT_REBOOT, true)

            bootLog(appContext, "=== boot run ($mode, next=$next, softReboot=$softReboot) ===")
            Thread.sleep(SETTLE_DELAY_MS)

            for (attempt in 1..MAX_ATTEMPTS) {
                if (isCancelled()) {
                    bootLog(appContext, "cancelled before attempt $attempt/$MAX_ATTEMPTS ($mode)")
                    return false
                }
                if (NewMethodBootReceiver.alreadySucceededThisBoot(appContext) || File("/dev/df").exists()) {
                    bootLog(appContext, "already rooted this boot — skipping")
                    return true
                }
                bootLog(appContext, "=== boot attempt $attempt/$MAX_ATTEMPTS ($mode) ===")
                var engineSuccess = false
                var bootMarked = false
                val rc = DfEngine.run(appContext, next, softReboot, { msg ->
                    val trimmed = msg.trim()
                    bootLog(appContext, trimmed)
                    // Persist the boot marker as soon as the engine reports success so Classic
                    // ksud's emulated_soft_reboot (which kills the app before DfEngine.run()
                    // returns) cannot trigger a second exploit run on the next BOOT_COMPLETED.
                    if (trimmed.contains("***SUCCESS***")) {
                        engineSuccess = true
                        if (!bootMarked) {
                            bootMarked = true
                            NewMethodBootReceiver.markBootSucceeded(appContext)
                        }
                    } else if (engineSuccess && !bootMarked && trimmed.contains("* cache dropped")) {
                        bootMarked = true
                        NewMethodBootReceiver.markBootSucceeded(appContext)
                    }
                }, { _, _ -> })
                bootLog(appContext, "=== attempt $attempt rc=$rc ===")
                if (rc == 0 || File("/dev/df").exists()) {
                    if (!bootMarked) {
                        NewMethodBootReceiver.markBootSucceeded(appContext)
                    }
                    if (next) {
                        val postStatus = DfEngine.finishNextPostRoot(softReboot, isCancelled) { msg ->
                            bootLog(appContext, msg.trim())
                        }
                        bootLog(appContext, "post-root status=$postStatus")
                        if (postStatus == DfEngine.PostRootStatus.SU_DENIED) {
                            notifySuGrantRequired(appContext)
                        }
                    }
                    return true
                }
                if (attempt < MAX_ATTEMPTS) {
                    var waited = 0L
                    while (waited < RETRY_DELAY_MS && !isCancelled()) {
                        Thread.sleep(1_000)
                        waited += 1_000
                    }
                    if (File("/dev/df").exists()) {
                        NewMethodBootReceiver.markBootSucceeded(appContext)
                        bootLog(appContext, "hooked between attempts — done")
                        if (next) {
                            val postStatus = DfEngine.finishNextPostRoot(softReboot, isCancelled) { msg ->
                                bootLog(appContext, msg.trim())
                            }
                            bootLog(appContext, "post-root status=$postStatus")
                            if (postStatus == DfEngine.PostRootStatus.SU_DENIED) {
                                notifySuGrantRequired(appContext)
                            }
                        }
                        return true
                    }
                }
            }
            bootLog(appContext, "giving up after $MAX_ATTEMPTS attempts (next reboot retries)")
            return false
        } catch (ie: InterruptedException) {
            if (isCancelled()) {
                bootLog(appContext, "cancelled ($mode)")
            } else {
                Log.w(TAG, "boot run interrupted", ie)
                bootLog(appContext, "interrupted ($mode): ${ie.message}")
            }
            return false
        } catch (t: Throwable) {
            Log.e(TAG, "boot run failed", t)
            bootLog(appContext, "exception: ${t.javaClass.simpleName}: ${t.message}")
            return false
        } finally {
            runCatching { wl.release() }
            running.set(false)
        }
    }

    private fun notifySuGrantRequired(context: Context) {
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val channelId = "df_boot_action"
            if (nm.getNotificationChannel(channelId) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        channelId,
                        "Boot root action required",
                        NotificationManager.IMPORTANCE_DEFAULT,
                    )
                )
            }
            val launchIntent = listOf("com.rifsxd.ksunext", "com.rifsxd.ksunext.debug")
                .firstNotNullOfOrNull { pkg -> context.packageManager.getLaunchIntentForPackage(pkg) }
                ?: context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?: Intent(context, com.uniroot.app.ui.MainActivity::class.java)
            val pi = PendingIntent.getActivity(
                context,
                0,
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val body = "Grant UniRoot Next root in KernelSU Next Manager to enable cleanup & soft reboot."
            val builder = Notification.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("UniRoot Next: Superuser required")
                .setContentText(body)
                .setStyle(Notification.BigTextStyle().bigText(body))
                .setContentIntent(pi)
                .setAutoCancel(true)
            nm.notify(7104, builder.build())
        }
    }
}

/**
 * Foreground service that runs the NEW method engine at boot — the SAME
 * process-priority pattern as the OLD method's AutoRootService (which does
 * survive boot on this phone). A bare receiver thread gets its process
 * trimmed during the boot memory pressure; a foreground service does not.
 *
 * Uses foregroundServiceType "shortService" (Android 14+, 3-minute budget):
 * Android 15+ refuses a boot-time FGS launch of any *other* type for apps
 * targeting SDK 35+ (FGS_BOOT_COMPLETED_RESTRICTIONS). If starting the
 * foreground service fails anyway, [startOrSchedule] / [onStartCommand]
 * hand over to [DfBootJobService].
 */
class DfBootService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var destroyed = false
    private var latestStartId = -1
    private var activeWorker: Thread? = null
    private var activeCancel: AtomicBoolean? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        destroyed = false
        latestStartId = startId
        // Always call startForeground() on each startForegroundService() command so Android
        // never throws ForegroundServiceDidNotStartInTimeException when a new startId arrives.
        if (!startAsForeground()) {
            if (activeWorker == null) {
                DfBootJobService.schedule(applicationContext)
                runCatching { stopSelf(startId) }
            }
            return START_NOT_STICKY
        }
        // Coalesce overlapping start commands onto the active worker so a second start
        // never strips foreground status or stops the service while work is in flight.
        if (activeWorker != null) {
            DfBootRunner.bootLog(applicationContext, "DfBootService already running — coalescing startId=$startId")
            return START_NOT_STICKY
        }
        val runCancelled = AtomicBoolean(false)
        lateinit var workerThread: Thread
        workerThread = Thread({
            try {
                DfBootRunner.runBoot(applicationContext, "service") { runCancelled.get() }
            } finally {
                mainHandler.post {
                    if (!destroyed && activeWorker === workerThread) {
                        activeWorker = null
                        activeCancel = null
                        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                        if (latestStartId >= 0) {
                            runCatching { stopSelf(latestStartId) }
                        } else {
                            runCatching { stopSelf() }
                        }
                    }
                }
            }
        }, "uniroot-dfboot")
        activeWorker = workerThread
        activeCancel = runCancelled
        workerThread.start()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        destroyed = true
        activeCancel?.set(true)
        activeWorker?.interrupt()
        activeWorker = null
        activeCancel = null
        super.onDestroy()
    }

    private fun startAsForeground(): Boolean {
        return try {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "New method boot",
                        NotificationManager.IMPORTANCE_MIN))
            }
            val notif = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("UniRoot Next")
                .setContentText("Auto-start at boot…")
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
            true
        } catch (t: Throwable) {
            // Do NOT swallow: a refused boot FGS is exactly the Android 15+ case
            // the JobScheduler fallback exists for.
            Log.w(TAG, "startForeground failed: ${t.javaClass.simpleName}: ${t.message}", t)
            DfBootRunner.bootLog(applicationContext, "startForeground failed: ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    override fun onTimeout(startId: Int) {
        handleTimeout(startId)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleTimeout(startId)
    }

    private fun handleTimeout(startId: Int) {
        activeCancel?.set(true)
        activeWorker?.interrupt()
        activeWorker = null
        activeCancel = null
        val stopId = maxOf(startId, latestStartId)
        DfBootRunner.bootLog(applicationContext, "shortService timeout — stopping boot service")
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching { stopSelf(stopId) }
    }

    companion object {
        private const val TAG = DfBootRunner.TAG
        private const val CHANNEL = "dfboot"
        private const val NOTIF_ID = 1002

        fun startOrSchedule(context: Context) {
            try {
                context.startForegroundService(Intent(context, DfBootService::class.java))
            } catch (t: Throwable) {
                Log.w(TAG, "startForegroundService failed: ${t.javaClass.simpleName}: ${t.message}", t)
                DfBootRunner.bootLog(context.applicationContext,
                    "startForegroundService failed: ${t.javaClass.simpleName}: ${t.message}")
                DfBootJobService.schedule(context)
            }
        }
    }
}
