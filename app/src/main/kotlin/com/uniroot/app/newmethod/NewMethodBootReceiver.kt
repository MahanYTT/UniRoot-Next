package com.uniroot.app.newmethod

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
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
 * available. [alreadySucceededThisBoot] (backed by `/system/bin/su`,
 * `/proc/sys/kernel/random/boot_id`, and [Settings.Global.BOOT_COUNT] fallback)
 * and the /dev/df guard prevent a second run after a soft reboot.
 *
 * The old auto-root (profiles / ghostlock, AutoRoot.kt) is untouched.
 */
class NewMethodBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        // Wacom HID / POSIX timer are manual-only methods and must never be
        // counted as DirtyFrag for boot auto-root or instant-root staging.
        val prefs = context.getSharedPreferences("uniroot_prefs", Context.MODE_PRIVATE)
        val storedMethod = prefs.getString("exploit_method", null)
            ?.takeIf { it in setOf("dirtyfrag", "legacy", "wacom", "timer") }
            ?: if (prefs.getBoolean("root_method_new", true)) "dirtyfrag" else "legacy"
        val setupStage = prefs.getString("instant_root_setup_stage", "") ?: ""
        if (setupStage == com.uniroot.app.engine.RootEngine.INSTANT_STAGE_INJECTED ||
            setupStage == com.uniroot.app.engine.RootEngine.INSTANT_STAGE_QUIET
        ) {
            Log.i(DfBootRunner.TAG, "boot receiver: instant root helper install pending — skipping DirtyFrag boot")
            return
        }
        val instantActive = prefs.getBoolean("instant_root_enabled", false)
        if (storedMethod == "wacom" || storedMethod == "timer") {
            Log.i(DfBootRunner.TAG, "boot receiver: $storedMethod selected — boot root disabled")
            return
        }
        if (storedMethod == "legacy" && !instantActive) {
            Log.i(DfBootRunner.TAG, "boot receiver: legacy selected without instant root — skipping DirtyFrag boot")
            return
        }
        if (alreadySucceededThisBoot(context) || java.io.File("/dev/df").exists()) {
            Log.i(DfBootRunner.TAG, "boot receiver: already rooted this boot — skipping")
            return
        }
        DfBootService.startOrSchedule(context)
    }

    companion object {
        const val PREFS = "uniroot_newmethod"
        const val PREF_NEXT = "flavor_next"
        const val PREF_AUTO_SOFT_REBOOT = "auto_soft_reboot"
        const val PREF_LAST_BOOT_ID = "last_success_boot_id"
        const val PREF_LAST_BOOT_COUNT = "last_success_boot_count"

        /**
         * Kernel boot UUID from `/proc/sys/kernel/random/boot_id` — constant across
         * `ctl.restart zygote` soft reboots (unlike `Settings.Global.BOOT_COUNT`,
         * which `system_server` increments on userspace restarts).
         */
        fun currentBootId(): String? = runCatching {
            java.io.File("/proc/sys/kernel/random/boot_id").readText().trim().ifEmpty { null }
        }.getOrNull()

        fun currentBootCount(context: Context): Int = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)

        fun alreadySucceededThisBoot(context: Context): Boolean {
            if (java.io.File("/system/bin/su").exists()) return true
            val prefs = context.createDeviceProtectedStorageContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val bootId = currentBootId()
            if (bootId != null) {
                return prefs.getString(PREF_LAST_BOOT_ID, null) == bootId
            }
            val bootCount = currentBootCount(context)
            return bootCount >= 0 && prefs.getInt(PREF_LAST_BOOT_COUNT, -1) == bootCount
        }

        /** Persists synchronously so a subsequent `ctl.restart zygote` never loses the marker. */
        fun markBootSucceeded(context: Context) {
            val bootId = currentBootId()
            val bootCount = currentBootCount(context)
            runCatching {
                val ed = context.createDeviceProtectedStorageContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                if (bootId != null) ed.putString(PREF_LAST_BOOT_ID, bootId)
                if (bootCount >= 0) ed.putInt(PREF_LAST_BOOT_COUNT, bootCount)
                ed.commit()
            }
        }
    }
}
