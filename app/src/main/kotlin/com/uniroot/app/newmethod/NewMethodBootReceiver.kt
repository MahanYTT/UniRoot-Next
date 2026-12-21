package com.uniroot.app.newmethod

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Boot auto-root for the NEW method — the receiver does ONE thing: start
 * [DfBootService] (foreground = the process survives the boot memory
 * pressure, the same pattern as the OLD method's AutoRootService). If the
 * foreground service cannot start (e.g. Android 15+ boot-FGS restrictions),
 * [DfBootService.startOrSchedule] falls back to [DfBootJobService].
 * All orchestration lives in [DfBootRunner]. The ENGINE IS UNTOUCHED.
 *
 * Only [Intent.ACTION_BOOT_COMPLETED] is handled: it is delivered after the
 * user's first unlock, so credential-encrypted app storage is already
 * available. The /dev/df guard prevents a second run after an emulated soft
 * reboot (the hook marker survives a userspace restart).
 *
 * The old auto-root (profiles / ghostlock, AutoRoot.kt) is untouched.
 */
class NewMethodBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (java.io.File("/dev/df").exists()) {
            Log.i(DfBootRunner.TAG, "boot receiver: /dev/df present — already hooked, skipping")
            return
        }
        DfBootService.startOrSchedule(context)
    }

    companion object {
        const val PREFS = "uniroot_newmethod"
        const val PREF_NEXT = "flavor_next"
        const val PREF_AUTO_SOFT_REBOOT = "auto_soft_reboot"
    }
}
