package com.uniroot.app.newmethod

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * JobScheduler fallback for boot auto-root. Used when the boot-time
 * foreground service is refused (Android 15+ FGS boot restrictions, OEM
 * battery policy, ...). Runs the same [DfBootRunner] sequence as
 * [DfBootService] with no dependency on foreground-service launch rules.
 */
class DfBootJobService : JobService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeWorker: Thread? = null
    private var activeCancel: AtomicBoolean? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (activeWorker != null) {
            DfBootRunner.bootLog(applicationContext, "DfBootJobService already running — skipping overlap")
            return false
        }
        val jobCancelled = AtomicBoolean(false)
        lateinit var workerThread: Thread
        workerThread = Thread({
            var ok = false
            try {
                ok = DfBootRunner.runBoot(applicationContext, "job") { jobCancelled.get() }
            } finally {
                DfBootRunner.bootLog(applicationContext, "job finished ok=$ok")
                mainHandler.post {
                    if (activeWorker === workerThread) {
                        activeWorker = null
                        activeCancel = null
                    }
                    if (!jobCancelled.get()) {
                        runCatching { jobFinished(params, false) }
                    }
                }
            }
        }, "uniroot-dfboot-job")
        activeWorker = workerThread
        activeCancel = jobCancelled
        workerThread.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        activeCancel?.set(true)
        activeWorker?.interrupt()
        activeWorker = null
        activeCancel = null
        return false
    }

    companion object {
        private const val TAG = DfBootRunner.TAG
        private const val JOB_ID = 1002

        fun schedule(context: Context) {
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            val cm = ComponentName(context, DfBootJobService::class.java)

            // minSdk is 31, so setExpedited is always available.
            val expedited = JobInfo.Builder(JOB_ID, cm)
                .setExpedited(true)
                .build()
            try {
                if (js.schedule(expedited) == JobScheduler.RESULT_SUCCESS) {
                    DfBootRunner.bootLog(context.applicationContext, "JobScheduler: expedited job scheduled")
                    return
                }
            } catch (t: Throwable) {
                Log.w(TAG, "expedited job schedule failed: ${t.javaClass.simpleName}: ${t.message}", t)
            }

            val fallback = JobInfo.Builder(JOB_ID, cm)
                .setOverrideDeadline(0L)
                .build()
            val res = runCatching { js.schedule(fallback) }.getOrDefault(JobScheduler.RESULT_FAILURE)
            DfBootRunner.bootLog(context.applicationContext, "JobScheduler: fallback job result=$res")
        }
    }
}
