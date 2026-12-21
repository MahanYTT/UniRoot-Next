package com.uniroot.app.newmethod

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Le moteur new méthode ÉPROUVÉ (base 4.4.7/4.4.8, validé on-device avec le
 * ksud Next 3.4.0) : port DFRoot — libexp / libexpnext, APIs publiques IpSec,
 * ksud bind-mounté par le natif. Même signature que GhostSamRunner.run pour
 * un échange de moteur sans toucher aux appelants (MainActivity, boot
 * receiver).
 *
 * Le ksud stagé suit la sélection de l'accueil : custom > profil
 * (KsudNextProfiles : 3.3.0 / 3.4.0…) > fallback df/ksud-new-next — voir
 * DFBridge.stageKsud.
 *
 * Progression : la barre avance EN CONTINU pendant le natif (ticker +1 palier
 * toutes les 700 ms jusqu'à 90) et saute en avant à chaque jalon réel rapporté
 * par le moteur (SA IpSec, SPI, ksud stagé) — l'étape courante s'affiche,
 * plus de barre figée qui saute à 100.
 */
object DfEngine {

    private const val TAG = "UniRoot-DirtyFrag"

    @Volatile private var stage: String = "Chargement moteur DF…"
    @Volatile private var milestone: Int = 12

    fun run(
        context: Context,
        ksuNext: Boolean,
        softReboot: Boolean,
        onLog: (String) -> Unit,
        onProgress: (Int, String) -> Unit,
    ): Int {
        val startedAt = SystemClock.elapsedRealtime()
        fun report(line: String) {
            Log.i(TAG, line)
            onLog(line)
        }
        report("[Device] model=${Build.MODEL}, kernel=${System.getProperty("os.version")}, build=${Build.DISPLAY}, patch=${Build.VERSION.SECURITY_PATCH}, abi=${Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"}")
        report("[Engine] flavor=${if (ksuNext) "next" else "classic"}, softReboot=$softReboot")
        if (ksuNext && df.root.DFBridge.isS23Kernel()) {
            report("[Engine] S23 kernel detected (5.15.197-android13) — using the proven S23 ksud path automatically")
        }
        val done = AtomicBoolean(false)
        var sawSignal6 = false
        stage = "Loading DF engine…"
        milestone = 12
        onProgress(milestone, stage)

        df.root.DFBridge.load(ksuNext)
        val flavor = if (ksuNext) "KernelSU Next" else "KernelSU"
        onLog("[Engine] app=v${com.uniroot.app.BuildConfig.VERSION_NAME}, flavor=$flavor, softReboot=$softReboot")
        stage = "DF engine ready ($flavor)"
        milestone = 25
        onProgress(milestone, stage)

        // Creeping bar while the native works — the wait is VISIBLE.
        val ticker = Thread({
            while (!done.get()) {
                onProgress(milestone, stage)
                if (milestone < 90) milestone++
                runCatching { Thread.sleep(700) }
            }
        }, "df-progress").apply { isDaemon = true; start() }

        val rc = try {
            // For KernelSU Next, keep ksud's built-in emulated_soft_reboot disabled during
            // late-load: ksud runs `stop; on_post_fs_data; start` before /system/bin/logcat
            // page cache is restored (which triggers recursive atrace bind-mounts -> ENOSPC)
            // and tearing down surfaceflinger can deadlock system_server on Android 17 / One UI 9.
            // Safe post-root cleanup and zygote soft reboot run via finishNextPostRoot() after rc=0.
            val bridgeSoftReboot = if (ksuNext) false else softReboot
            df.root.DFBridge.run(context, ksuNext, bridgeSoftReboot, object : df.root.IReporter {
                override fun report(msg: String?) {
                    if (msg.isNullOrBlank()) return
                    report(msg.trimEnd())
                    val line = msg.trim()
                    if (line.contains("signal 6")) sawSignal6 = true
                    when {
                        line.startsWith("encap port") -> {
                            stage = "IpSec SA allocated…"; if (milestone < 45) milestone = 45
                        }
                        line.startsWith("spi:") -> {
                            stage = "SPI ready, transform in place…"; if (milestone < 52) milestone = 52
                        }
                        line.startsWith("staged") -> {
                            stage = "ksud staged, arming exploit…"; if (milestone < 62) milestone = 62
                        }
                        line.startsWith("exception") -> {
                            stage = "Engine error (see log)"; milestone = 92
                        }
                    }
                }
            })
        } finally {
            done.set(true)
            ticker.join(1500)
        }
        report("[Engine] result=$rc, elapsedMs=${SystemClock.elapsedRealtime() - startedAt}, lastStage=$stage")
        if (rc == 0) {
            onProgress(100, "Phone rooted ✓")
        } else {
            val failStage = when (rc) {
                1 -> "ksud exited with error (rc=1)"
                2 -> "Timed out / check log (rc=2)"
                3 -> {
                    val detail = if (sawSignal6) " (unmodified crash_dump64 aborted with SIGABRT)" else ""
                    onLog("[Engine] Patch failed (rc=3)$detail — firmware/kernel is likely patched or mitigated against CVE-2026-43284.")
                    "Device may not be vulnerable (rc=3)"
                }
                df.root.DFBridge.RC_LOG_BUFFER_OFF -> "Log buffer is Off (Developer Options)"
                else -> "Failed (engine rc=$rc) — see log"
            }
            onProgress(milestone.coerceAtMost(90), failStage)
        }
        return rc
    }

    /**
     * Post-root cleanup and optional safe framework soft reboot for KernelSU Next.
     *
     * Runs after [run] returns 0:
     *  1. Waits briefly for daemonized `ksud late-load` to finish mounting modules.
     *  2. Unmounts the temporary `/system/bin/atrace` bind-mount and drops page cache
     *     so `/system/bin/logcat` returns to the stock ELF binary (preventing any
     *     recursive mount storm when logcat runs).
     *  3. When [softReboot] is true, restarts only `zygote` (`setprop ctl.restart zygote`),
     *     which restarts `system_server`, SystemUI, and apps cleanly without stopping
     *     `surfaceflinger` or breaking `apexservice`.
     *
     * Requires superuser access for this app in KernelSU Next Manager; returns false if
     * `su` is not yet granted.
     */
    fun finishNextPostRoot(softReboot: Boolean, onLog: (String) -> Unit): Boolean {
        fun report(line: String) {
            Log.i(TAG, line)
            onLog(line)
        }
        // Let daemonized ksud late-load finish metamodule::exec_mount_script & stages.
        runCatching { Thread.sleep(1_800L) }

        val cleanupOk = runSu(
            "nsenter -t 1 -m -- umount -l /system/bin/atrace 2>/dev/null; " +
                "umount -l /system/bin/atrace 2>/dev/null; " +
                "echo 3 > /proc/sys/vm/drop_caches"
        )
        if (!cleanupOk) {
            report("[Engine] Post-root cleanup/soft-reboot requires granting UniRoot Next superuser in KernelSU Next Manager.")
            return false
        }
        report("[Engine] Cleaned /system/bin/atrace mount and restored /system/bin/logcat page cache.")

        if (softReboot) {
            report("[Engine] Triggering safe framework soft reboot (ctl.restart zygote)…")
            runCatching { Thread.sleep(400L) }
            val restarted = runSu("setprop ctl.restart zygote")
            if (!restarted) {
                report("[Engine] Failed to trigger ctl.restart zygote.")
                return false
            }
        }
        return true
    }

    private fun runSu(cmd: String): Boolean = runCatching {
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        p.inputStream.bufferedReader().readText()
        p.waitFor() == 0
    }.getOrDefault(false)
}
