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
            // late-load: running it before /system/bin/logcat page cache is restored triggers
            // recursive /system/bin/atrace bind-mounts (ENOSPC) that can leave surfaceflinger
            // stopped and system_server deadlocked on apexservice.
            // Post-root cleanup (drop_caches + atrace unmount) and clean soft reboot run via
            // finishNextPostRoot() after rc=0.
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

    enum class PostRootStatus {
        OK,
        SU_DENIED,
        CANCELLED,
        FAILED,
    }

    /**
     * Post-root cleanup and optional soft reboot for KernelSU Next.
     *
     * Runs after [run] returns 0:
     *  1. Waits briefly for daemonized `ksud late-load` to finish mounting modules.
     *  2. Verifies `su` access, drops page cache first so `/system/bin/logcat` returns
     *     to the stock ELF binary (stopping any new recursive `/system/bin/atrace`
     *     bind-mounts), loops `umount -l /system/bin/atrace` in PID 1's mount namespace
     *     and the current namespace, and verifies `/proc/1/mountinfo` has no residual
     *     `atrace` mounts.
     *  3. When [softReboot] is true:
     *     - If `atrace` mounts are confirmed clean and `/data/adb/ksud soft-reboot` is
     *       available (pre-probed via `--help`), invokes `/data/adb/ksud soft-reboot`
     *       (full `stop -> post-fs-data -> start -> services -> boot-completed`, enabling
     *       Zygisk / LSPosed / native daemon modules). Once invoked, never falls back to
     *       a second `ctl.restart zygote` on timeout/disconnect.
     *     - Otherwise falls back to `setprop ctl.restart zygote`.
     *
     * Respects [isCancelled] and thread interruption so a cancelled boot service/job
     * will not proceed to trigger a soft reboot.
     */
    fun finishNextPostRoot(
        softReboot: Boolean,
        isCancelled: () -> Boolean = { false },
        onLog: (String) -> Unit,
    ): PostRootStatus {
        fun report(line: String) {
            Log.i(TAG, line)
            onLog(line)
        }
        if (isCancelled() || Thread.currentThread().isInterrupted) return PostRootStatus.CANCELLED

        // Let daemonized ksud late-load finish metamodule::exec_mount_script & stages.
        try {
            Thread.sleep(1_800L)
        } catch (ie: InterruptedException) {
            Thread.currentThread().interrupt()
            report("[Engine] Post-root cleanup cancelled.")
            return PostRootStatus.CANCELLED
        }
        if (isCancelled()) {
            report("[Engine] Post-root cleanup cancelled.")
            return PostRootStatus.CANCELLED
        }

        if (!runSu("[ \"\$(id -u)\" = 0 ]")) {
            if (isCancelled() || Thread.currentThread().isInterrupted) {
                return PostRootStatus.CANCELLED
            }
            report("[Engine] Post-root cleanup/soft-reboot requires granting UniRoot Next superuser in KernelSU Next Manager.")
            return PostRootStatus.SU_DENIED
        }

        val cleanupOk = runSu(
            "echo 3 > /proc/sys/vm/drop_caches || exit 1; " +
                "i=0; while [ \$i -lt 256 ] && nsenter -t 1 -m -- umount -l /system/bin/atrace 2>/dev/null; do i=\$((i+1)); done; " +
                "i=0; while [ \$i -lt 256 ] && umount -l /system/bin/atrace 2>/dev/null; do i=\$((i+1)); done; " +
                "true"
        )
        if (!cleanupOk) {
            if (isCancelled() || Thread.currentThread().isInterrupted) {
                return PostRootStatus.CANCELLED
            }
            report("[Engine] Failed to restore /system/bin/logcat page cache or clean /system/bin/atrace mounts.")
            return PostRootStatus.FAILED
        }
        val atraceClean = runSu(
            "[ -r /proc/1/mountinfo ] && { grep -Fq ' /system/bin/atrace ' /proc/1/mountinfo; [ \$? -eq 1 ]; }"
        )
        if (atraceClean) {
            report("[Engine] Restored /system/bin/logcat page cache and verified /system/bin/atrace mounts are clean.")
        } else {
            report("[Engine] Restored /system/bin/logcat page cache, but /proc/1/mountinfo could not be verified clean (or residual /system/bin/atrace mount remains).")
        }

        if (softReboot) {
            if (isCancelled() || Thread.currentThread().isInterrupted) {
                report("[Engine] Soft reboot cancelled.")
                return PostRootStatus.CANCELLED
            }
            try {
                Thread.sleep(400L)
            } catch (ie: InterruptedException) {
                Thread.currentThread().interrupt()
                report("[Engine] Soft reboot cancelled.")
                return PostRootStatus.CANCELLED
            }
            if (isCancelled()) {
                report("[Engine] Soft reboot cancelled.")
                return PostRootStatus.CANCELLED
            }

            val canFullSoftReboot = atraceClean &&
                runSu("[ -x /data/adb/ksud ] && /data/adb/ksud soft-reboot --help >/dev/null 2>&1")
            if (isCancelled() || Thread.currentThread().isInterrupted) {
                report("[Engine] Soft reboot cancelled.")
                return PostRootStatus.CANCELLED
            }

            if (canFullSoftReboot) {
                // On Samsung One UI, `bootchecker` (class late_start, oneshot) stays alive for
                // ~60s+ after boot and is NOT stopped by `ksud soft-reboot`'s `stop` (which only
                // stops class main). If its countdown expires while `ksud soft-reboot` has reset
                // `sys.boot_completed=0` and restarted `bootanim`, `bootchecker` sets
                // `sys.init.updatable_crashing=1` (`bootchecker_timeout`), causing Android's
                // RollbackPackageHealthObserver to roll back staged Google Mainline updates and
                // trigger a second hard reboot.
                val stoppedBootchecker = runSu(
                    "if [ \"\$(getprop init.svc.bootchecker 2>/dev/null)\" = running ]; then " +
                        "setprop ctl.stop bootchecker 2>/dev/null || true; " +
                        "i=0; while [ \$i -lt 20 ] && [ \"\$(getprop init.svc.bootchecker 2>/dev/null)\" = running ]; do " +
                        "sleep 0.1 2>/dev/null || sleep 1; i=\$((i+1)); done; " +
                        "exit 0; " +
                        "fi; exit 1"
                )
                if (stoppedBootchecker) {
                    report("[Engine] Stopped running Samsung bootchecker before soft reboot.")
                }
                if (isCancelled() || Thread.currentThread().isInterrupted) {
                    report("[Engine] Soft reboot cancelled.")
                    return PostRootStatus.CANCELLED
                }
                report("[Engine] Triggering full KernelSU Next soft reboot (/data/adb/ksud soft-reboot)…")
                // Once invoked, ksud soft-reboot daemonizes and stops userspace; never issue a
                // second ctl.restart zygote on timeout or process disconnect.
                val ok = runSu("/data/adb/ksud soft-reboot", timeoutSec = 25L)
                if (!ok) {
                    report("[Engine] /data/adb/ksud soft-reboot returned non-zero or timed out (skipping duplicate zygote restart).")
                    return PostRootStatus.FAILED
                }
            } else {
                val reason = if (!atraceClean) {
                    "residual /system/bin/atrace mount detected"
                } else {
                    "/data/adb/ksud soft-reboot unavailable"
                }
                report("[Engine] $reason — falling back to ctl.restart zygote…")
                val restarted = runSu("setprop ctl.restart zygote")
                if (!restarted) {
                    report("[Engine] Failed to trigger ctl.restart zygote.")
                    return PostRootStatus.FAILED
                }
            }
        }
        return PostRootStatus.OK
    }

    private fun runSu(cmd: String, timeoutSec: Long = 15L): Boolean {
        var p: Process? = null
        return try {
            p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
            val proc = p
            val drain = Thread {
                runCatching { proc.inputStream.bufferedReader().readText() }
            }.apply { isDaemon = true; start() }
            val finished = proc.waitFor(timeoutSec, java.util.concurrent.TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return false
            }
            drain.join(1_000L)
            proc.exitValue() == 0
        } catch (ie: InterruptedException) {
            p?.destroyForcibly()
            Thread.currentThread().interrupt()
            false
        } catch (_: Throwable) {
            false
        }
    }
}
