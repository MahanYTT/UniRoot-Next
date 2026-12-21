package com.uniroot.app.newmethod

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import java.util.concurrent.atomic.AtomicReference

/**
 * JobScheduler fallback for boot auto-root. Used when the boot-time
 * foreground service is refused (Android 15+ FGS boot restrictions, OEM
 * battery policy, ...). Runs the same [DfBootRunner] sequence as
 * [DfBootService] with no dependency on foreground-service launch rules.
 */
class DfBootJobService : JobService() {

    @Volatile private var cancelled = false
    private val worker = AtomicReference<Thread?>(null)

    override fun onStartJob(params: JobParameters): Boolean {
        cancelled = false
        val t = Thread({
            var ok = false
            try {
                ok = DfBootRunner.runBoot(applicationContext, "job") { cancelled }
            } finally {
                DfBootRunner.bootLog(applicationContext, "job finished ok=$ok")
                runCatching { jobFinished(params, false) }
            }
        }, "uniroot-dfboot-job")
        worker.set(t)
        t.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        cancelled = true
        worker.get()?.interrupt()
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
