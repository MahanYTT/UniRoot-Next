package com.uniroot.app.engine

import android.content.Context
import android.os.IBinder
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Wrapper around Shizuku's IRemoteProcess with lazy pipe streams and a
 * background waiter, so callers can poll a remote command, feed stdin and
 * still read a clean exit code without deadlocking.
 */
class ShellProcess(private val remote: IRemoteProcess) : Process() {

    private val exitLatch = CountDownLatch(1)
    private val waiterStarted = AtomicBoolean(false)

    @Volatile private var stdin: OutputStream? = null
    @Volatile private var stdout: InputStream? = null
    @Volatile private var stderr: InputStream? = null

    @Volatile private var exitCode: Int = 0
    @Volatile private var hasExit: Boolean = false
    @Volatile private var waitError: Throwable? = null

    private fun ensureWaiter() {
        if (!waiterStarted.compareAndSet(false, true)) return
        Thread({
            try {
                exitCode = remote.waitFor()
                hasExit = true
            } catch (t: Throwable) {
                waitError = t
            } finally {
                exitLatch.countDown()
            }
        }, "uniroot-remote-wait").apply { isDaemon = true }.start()
    }

    @Synchronized
    override fun getOutputStream(): OutputStream {
        stdin?.let { return it }
        return ParcelFileDescriptor.AutoCloseOutputStream(remote.outputStream).also { stdin = it }
    }

    @Synchronized
    override fun getInputStream(): InputStream {
        stdout?.let { return it }
        return ParcelFileDescriptor.AutoCloseInputStream(remote.inputStream).also { stdout = it }
    }

    @Synchronized
    override fun getErrorStream(): InputStream {
        stderr?.let { return it }
        return ParcelFileDescriptor.AutoCloseInputStream(remote.errorStream).also { stderr = it }
    }

    fun hasExited(): Boolean = hasExit

    override fun waitFor(): Int {
        ensureWaiter()
        exitLatch.await()
        waitError?.let { throw RuntimeException("waitFor failed", it) }
        return exitCode
    }

    override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
        ensureWaiter()
        return exitLatch.await(timeout, unit)
    }

    override fun exitValue(): Int {
        if (hasExit) return exitCode
        return try {
            remote.exitValue().also {
                exitCode = it
                hasExit = true
            }
        } catch (_: Throwable) {
            throw IllegalThreadStateException("process has not exited")
        }
    }

    override fun destroy() {
        runCatching { remote.destroy() }
    }

    override fun isAlive(): Boolean = !hasExit && runCatching { remote.alive() }.getOrDefault(!hasExit)
}

data class ShellOutput(
    val rc: Int,
    val text: String,
    val timedOut: Boolean = false,
) {
    val ok: Boolean get() = !timedOut && rc == 0
}

/** Shared Shizuku shell channel used by the Wacom HID and POSIX timer engines. */
object ShizukuShell {

    const val CWD = "/data/local/tmp"

    private val baseEnv = arrayOf(
        "PATH=/system/bin:/system/xbin:/data/adb/ksu/bin",
        "HOME=/data/local/tmp",
        "TMPDIR=/data/local/tmp",
    )

    fun binderActive(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun permissionGranted(): Boolean = runCatching {
        Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** Null when the shell channel can be used, otherwise a user-facing reason. */
    fun unavailableReason(): String? = when {
        !binderActive() -> "Shizuku is not running. Start Shizuku (Wireless Debugging) first."
        !permissionGranted() -> "Shizuku permission is not granted. Allow UniRoot Next in Shizuku first."
        else -> null
    }

    fun start(
        cmd: String,
        extraEnv: Map<String, String> = emptyMap(),
        cwd: String = CWD,
    ): ShellProcess {
        val binder: IBinder = Shizuku.getBinder()
            ?: throw IllegalStateException("Shizuku binder is null (server not running?)")
        if (!runCatching { binder.pingBinder() }.getOrDefault(false)) {
            throw IllegalStateException("Shizuku binder is dead")
        }
        val service = IShizukuService.Stub.asInterface(binder)
        val env = baseEnv.toMutableList()
        for ((key, value) in extraEnv) {
            env.removeAll { it.startsWith("$key=") }
            env.add("$key=$value")
        }
        val remote = service.newProcess(arrayOf("sh", "-c", cmd), env.toTypedArray(), cwd)
            ?: throw IllegalStateException("Shizuku refused to start a shell process")
        return ShellProcess(remote)
    }

    fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    suspend fun run(
        cmd: String,
        timeoutMs: Long = 30_000L,
        extraEnv: Map<String, String> = emptyMap(),
        cwd: String = CWD,
    ): ShellOutput = withContext(Dispatchers.IO) {
        var process: ShellProcess? = null
        try {
            val p = start(cmd, extraEnv, cwd)
            process = p
            val out = StringBuilder()
            val err = StringBuilder()
            val outReader = Thread {
                runCatching {
                    p.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            synchronized(out) { out.append(line).append('\n') }
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val errReader = Thread {
                runCatching {
                    p.errorStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            synchronized(err) { err.append(line).append('\n') }
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val finished = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching { p.destroy() }
                outReader.join(1_000L)
                errReader.join(1_000L)
                val text = (synchronized(out) { out.toString() } + synchronized(err) { err.toString() }).trimEnd()
                return@withContext ShellOutput(-2, text, timedOut = true)
            }
            val rc = runCatching { p.exitValue() }.getOrDefault(-1)
            outReader.join(2_000L)
            errReader.join(2_000L)
            val text = (synchronized(out) { out.toString() } + synchronized(err) { err.toString() }).trimEnd()
            ShellOutput(rc, text)
        } catch (ce: CancellationException) {
            runCatching { process?.destroy() }
            throw ce
        } catch (e: Exception) {
            runCatching { process?.destroy() }
            ShellOutput(-1, "${e.javaClass.simpleName}: ${e.message ?: ""}")
        }
    }
}

/** Atomic file staging over the Shizuku shell. */
object ShizukuStage {

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

    /**
     * Converts CRLF to LF. Windows checkouts with core.autocrlf=true would
     * otherwise ship shell scripts/conf files with \r, breaking mksh and the
     * on-device line-based parsers.
     */
    fun normalizeLfBytes(bytes: ByteArray): ByteArray {
        var hasCrLf = false
        for (i in 0 until bytes.size - 1) {
            if (bytes[i] == 0x0D.toByte() && bytes[i + 1] == 0x0A.toByte()) {
                hasCrLf = true
                break
            }
        }
        if (!hasCrLf) return bytes
        val out = ByteArrayOutputStream(bytes.size)
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i]
            if (b == 0x0D.toByte() && i + 1 < bytes.size && bytes[i + 1] == 0x0A.toByte()) {
                i++
                continue
            }
            out.write(b.toInt())
            i++
        }
        return out.toByteArray()
    }

    fun localAssetSha256(
        context: Context,
        assetPath: String,
        normalizeLf: Boolean = false,
    ): String? = runCatching {
        if (normalizeLf) {
            val bytes = context.assets.open(assetPath).use { it.readBytes() }
            sha256Hex(normalizeLfBytes(bytes))
        } else {
            context.assets.open(assetPath).use { input ->
                val md = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(65536)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
                md.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            }
        }
    }.getOrNull()

    /** Returns trimmed hash per requested relative name ("" when unreadable). */
    suspend fun remoteHashes(workDir: String, names: List<String>): Map<String, String> {
        if (names.isEmpty()) return emptyMap()
        val cmd = buildString {
            append("mkdir -p ${ShizukuShell.shellQuote(workDir)}")
            for (name in names) {
                val q = ShizukuShell.shellQuote("$workDir/$name")
                append(" && echo __H__ ${ShizukuShell.shellQuote(name)} \$(sha256sum $q 2>/dev/null | cut -d' ' -f1)")
            }
            append(" && echo __HASHES_OK__")
        }
        val out = ShizukuShell.run(cmd, 60_000L)
        if (!out.text.contains("__HASHES_OK__")) return emptyMap()
        val wanted = names.toSet()
        val result = mutableMapOf<String, String>()
        for (line in out.text.lineSequence()) {
            val parts = line.trim().split(" ", limit = 3)
            if (parts.size == 3 && parts[0] == "__H__") {
                val key = parts[1]
                val value = parts[2].trim()
                if (key in wanted && value.isNotEmpty()) result[key] = value
            }
        }
        return result
    }

    suspend fun stageAsset(
        context: Context,
        assetPath: String,
        dst: String,
        mode: String = "755",
        normalizeLf: Boolean = false,
    ): Long {
        if (!normalizeLf) {
            return context.assets.open(assetPath).use { input ->
                stageStream(input, dst, assetPath, mode, -1L)
            }
        }
        val bytes = context.assets.open(assetPath).use { normalizeLfBytes(it.readBytes()) }
        return stageBytes(bytes, dst, assetPath, mode)
    }

    suspend fun stageBytes(
        bytes: ByteArray,
        dst: String,
        label: String = dst,
        mode: String = "755",
    ): Long = bytes.inputStream().use { input ->
        stageStream(input, dst, label, mode, bytes.size.toLong())
    }

    /**
     * Streams [input] into a remote tmp file, checks chmod and byte size, then
     * atomically renames it over [dst]. Mirrors 1Root's deploy primitive.
     */
    suspend fun stageStream(
        input: InputStream,
        dst: String,
        label: String,
        mode: String,
        expectedBytes: Long,
    ): Long {
        val tmp = "$dst.tmp.${System.nanoTime().toString(16)}"
        var total = 0L
        val process = ShizukuShell.start("cat > ${ShizukuShell.shellQuote(tmp)}")
        val outDrain = Thread {
            runCatching {
                process.inputStream.use { stream ->
                    val b = ByteArray(4096)
                    while (stream.read(b) >= 0) { /* drain */ }
                }
            }
        }.apply { isDaemon = true; start() }
        val errDrain = Thread {
            runCatching {
                process.errorStream.use { stream ->
                    val b = ByteArray(4096)
                    while (stream.read(b) >= 0) { /* drain */ }
                }
            }
        }.apply { isDaemon = true; start() }
        try {
            process.outputStream.use { out ->
                val buffer = ByteArray(65536)
                while (true) {
                    val n = input.read(buffer)
                    if (n <= 0) break
                    out.write(buffer, 0, n)
                    total += n
                }
                out.flush()
            }
            if (!process.waitFor(120_000L, TimeUnit.MILLISECONDS)) {
                runCatching { process.destroy() }
                throw IllegalStateException("$label cat timed out")
            }
            val rc = runCatching { process.exitValue() }.getOrDefault(-1)
            if (rc != 0) throw IllegalStateException("$label cat rc=$rc")
        } catch (ce: CancellationException) {
            runCatching { process.destroy() }
            runCatching { ShizukuShell.run("rm -f ${ShizukuShell.shellQuote(tmp)}", 10_000L) }
            throw ce
        } catch (t: Throwable) {
            runCatching { process.destroy() }
            runCatching { ShizukuShell.run("rm -f ${ShizukuShell.shellQuote(tmp)}", 10_000L) }
            throw t
        } finally {
            outDrain.join(1_000L)
            errDrain.join(1_000L)
        }

        if (expectedBytes >= 0 && total != expectedBytes) {
            runCatching { ShizukuShell.run("rm -f ${ShizukuShell.shellQuote(tmp)}", 10_000L) }
            throw IllegalStateException("$label incomplete read: read=$total expected=$expectedBytes")
        }

        val verify = ShizukuShell.run(
            "chmod $mode ${ShizukuShell.shellQuote(tmp)} 2>&1; rc=\$?; " +
                "sz=\$(stat -c %s ${ShizukuShell.shellQuote(tmp)} 2>&1); " +
                "echo CHMOD_RC=\$rc; echo SIZE=\$sz",
            20_000L,
        )
        var chmodRc = -1
        var written = -1L
        for (line in verify.text.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("CHMOD_RC=")) {
                chmodRc = trimmed.substringAfter("CHMOD_RC=").trim().toIntOrNull() ?: -1
            } else if (trimmed.startsWith("SIZE=")) {
                written = trimmed.substringAfter("SIZE=").trim().toLongOrNull() ?: -1L
            }
        }
        if (chmodRc != 0 || written != total) {
            runCatching { ShizukuShell.run("rm -f ${ShizukuShell.shellQuote(tmp)}", 10_000L) }
            if (chmodRc != 0) throw IllegalStateException("$label chmod rc=$chmodRc")
            throw IllegalStateException("$label incomplete write: read=$total written=$written")
        }

        val mv = ShizukuShell.run(
            "mv -f ${ShizukuShell.shellQuote(tmp)} ${ShizukuShell.shellQuote(dst)} 2>&1; echo MV_RC=\$?",
            20_000L,
        )
        if (!mv.text.contains("MV_RC=0")) {
            runCatching { ShizukuShell.run("rm -f ${ShizukuShell.shellQuote(tmp)}", 10_000L) }
            throw IllegalStateException("$label rename failed")
        }
        return total
    }
}
