package com.uniroot.app.engine

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * GitHub side of the app.
 *
 * - Root My Galaxy: reads the official support feed (targets-v3.json) from the
 *   Root-My-Galaxy-Payloads repository, matches the local device and downloads the
 *   pinned exploit + ksud artifacts, exactly like the Root My Galaxy app does.
 * - KernelSU / KernelSU Next: downloads the latest official ksud binary and the
 *   prebuilt LKM (.ko) matching the running kernel KMI from the selected flavor.
 */
class GitHubSupport(private val context: Context) {

    // ---------------------------------------------------------------------
    // Root My Galaxy support feed
    // ---------------------------------------------------------------------

    fun fetchRmgTargets(): List<RmgTarget> {
        val commit = downloadText(RMG_COMMIT_API, MAX_COMMIT_RESPONSE_BYTES)
            .let { JSONObject(it).getJSONObject("object").getString("sha") }
        require(commit.matches(Regex("[0-9a-f]{40}"))) { "Invalid RMG commit" }
        val manifest = downloadText("$RMG_RAW/$commit/support/targets-v3.json", MAX_MANIFEST_BYTES)
        val root = JSONObject(manifest)
        require(root.getInt("schemaVersion") == 3) { "Unsupported RMG feed schema" }
        val payloads = root.getJSONArray("payloads")
        return buildList {
            for (i in 0 until payloads.length()) {
                runCatching {
                    val p = payloads.getJSONObject(i)
                    val exploit = p.getJSONObject("exploit")
                    val kernelsu = p.getJSONObject("kernelsu")
                    add(RmgTarget(
                        payloadId = p.getString("payloadId"),
                        displayName = p.getString("displayName"),
                        models = p.getJSONArray("models").toStringList(),
                        kernelVersions = p.getJSONArray("kernelVersions").toStringList(),
                        exploitUrl = pin(exploit.getString("url"), commit),
                        exploitSize = exploit.getLong("size"),
                        ksudUrl = pin(kernelsu.getString("url"), commit),
                        ksudSize = kernelsu.getLong("size"),
                    ))
                }
            }
        }
    }

    /** Same matching rules as Root My Galaxy: exact model + exact three-part kernel version. */
    fun matchRmgTarget(targets: List<RmgTarget>, model: String, kernelVersion: String): RmgTarget? =
        targets.firstOrNull { t ->
            t.models.any { it.equals(model, ignoreCase = true) } && t.kernelVersions.contains(kernelVersion)
        }

    /**
     * Downloads the exploit (cve-2026-43499-app.so) and the KernelSU daemon of a
     * matched Root My Galaxy payload and turns them into a usable device profile
     * (Local mode: app payload run through the root helper, ksud late-load embeds
     * its own kernel module, so the .ko path reuses the ksud file).
     */
    fun downloadRmgProfile(target: RmgTarget): DeviceProfile {
        require(SAFE_ID_RE.matches(target.payloadId)) { "Invalid RMG payloadId: ${target.payloadId}" }
        val rmgRoot = File(context.filesDir, "rmg").apply { mkdirs() }
        val dir = File(rmgRoot, target.payloadId)
        require(dir.canonicalPath.startsWith(rmgRoot.canonicalPath + File.separator)) {
            "Unsafe RMG payload directory"
        }
        dir.mkdirs()
        val exploit = downloadArtifact(target.exploitUrl, target.exploitSize, File(dir, "cve-2026-43499-app.so"))
        val ksud = downloadArtifact(target.ksudUrl, target.ksudSize, File(dir, "ksud"))
        return DeviceProfile(
            name = "RMG · ${target.displayName}",
            kaslrOffset = "",
            pathSo = exploit.absolutePath,
            pathKo = ksud.absolutePath,
            pathKsud = ksud.absolutePath,
            deviceType = "samsung",
            pathCveNormal = null,
            pathCveRoot = null,
            flavor = "kernelsu",
        )
    }

    // ---------------------------------------------------------------------
    // KernelSU / KernelSU Next latest artifacts
    // ---------------------------------------------------------------------

    data class KsuLatest(
        val tag: String,
        val ksudFile: File,
        val koFile: File?,
    )

    /**
     * Downloads the latest ksud (aarch64-linux-android) and the LKM matching [kmi]
     * (e.g. "android15-6.6") from the official KernelSU releases:
     * "ksud-aarch64-linux-android" and "lkm-aarch64-<kmi>_kernelsu.ko".
     */
    fun fetchLatestKsu(kmi: String, destDir: File, log: (String) -> Unit): KsuLatest {
        val release = JSONObject(downloadText("https://api.github.com/repos/tiann/kernelSU/releases/latest", MAX_RELEASE_BYTES))
        val tag = release.getString("tag_name")
        val assets = release.getJSONArray("assets")
        var ksudUrl: String? = null
        var ksudSha: String? = null
        var koUrl: String? = null
        var koSha: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val digest = parseAssetSha256(a)
            when (a.getString("name")) {
                "ksud-aarch64-linux-android" -> {
                    ksudUrl = a.getString("browser_download_url")
                    ksudSha = digest
                }
                "lkm-aarch64-${kmi}_kernelsu.ko" -> {
                    koUrl = a.getString("browser_download_url")
                    koSha = digest
                }
            }
        }
        requireNotNull(ksudUrl) { "No ksud-aarch64-linux-android asset in $tag" }
        destDir.mkdirs()
        val ksudFile = downloadArtifact(ksudUrl, -1L, File(destDir, "ksud-kernelsu-latest"), expectedSha256 = ksudSha)
        log("[KernelSU] Downloaded ksud from KernelSU $tag")
        var koFile: File? = null
        if (koUrl != null) {
            koFile = downloadArtifact(koUrl, -1L, File(destDir, "kernelsu-kernelsu-latest.ko"), expectedSha256 = koSha)
            log("[KernelSU] Downloaded module $kmi from KernelSU $tag")
        } else {
            log("[KernelSU] KernelSU $tag publishes no prebuilt module for $kmi; keeping current .ko")
        }
        return KsuLatest(tag, ksudFile, koFile)
    }

    /** "6.6.127-android15-8-…" → "android15-6.6" (the GKI KMI used in asset names). */
    fun kmiFromKernel(kernel: String): String =
        DeviceInfoPanel.parseKmi(kernel) ?: ""

    /**
     * Downloads the official KernelSU manager APK from the latest GitHub
     * release ("KernelSU_v…-release.apk") so the full manager is one tap away.
     */
    fun downloadManagerApk(destDir: File): File {
        val release = JSONObject(downloadText("https://api.github.com/repos/tiann/kernelSU/releases/latest", MAX_RELEASE_BYTES))
        val tag = release.getString("tag_name")
        val assets = release.getJSONArray("assets")
        val apks = mutableListOf<Triple<String, String, String?>>() // name, url, sha256
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val name = a.getString("name")
            if (name.endsWith(".apk")) apks.add(Triple(name, a.getString("browser_download_url"), parseAssetSha256(a)))
        }
        val chosen = apks.firstOrNull { it.first.matches(Regex("KernelSU_v[0-9].*-release\\.apk")) }
            ?: apks.firstOrNull { !it.first.contains("debug", ignoreCase = true) }
        requireNotNull(chosen) { "No manager APK in $tag" }
        destDir.mkdirs()
        return downloadArtifact(chosen.second, -1L, File(destDir, "manager-kernelsu.apk"), expectedSha256 = chosen.third)
    }

    /** Leading three-part kernel version, same extraction as Root My Galaxy. */
    fun kernelThreePart(kernel: String): String {
        val m = Regex("(\\d+\\.\\d+\\.\\d+)").find(kernel) ?: return ""
        return m.groupValues[1]
    }

    // ---------------------------------------------------------------------
    // HTTP helpers
    // ---------------------------------------------------------------------

    private fun pin(url: String, commit: String): String {
        require(url.startsWith(RMG_RAW_MAIN)) { "Unexpected RMG artifact host" }
        return "$RMG_RAW/$commit/${url.removePrefix(RMG_RAW_MAIN)}"
    }

    private fun parseAssetSha256(asset: JSONObject): String? {
        if (asset.isNull("digest")) return null
        return asset.optString("digest", "")
            .removePrefix("sha256:")
            .trim()
            .takeIf { it.matches(Regex("[0-9a-fA-F]{64}")) }
            ?.lowercase()
    }

    private fun downloadArtifact(url: String, expectedSize: Long, dest: File, expectedSha256: String? = null): File {
        val tmp = File(dest.parentFile, dest.name + ".part")
        val conn = open(url)
        val sha = MessageDigest.getInstance("SHA-256")
        try {
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var total = 0L
                    val maxAllowed = if (expectedSize > 0) expectedSize else MAX_ARTIFACT_BYTES
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= maxAllowed) { "Artifact larger than expected" }
                        output.write(buffer, 0, n)
                        sha.update(buffer, 0, n)
                    }
                    output.fd.sync()
                    require(expectedSize < 0 || total == expectedSize) { "Incomplete download ($total/$expectedSize)" }
                }
            }
            if (expectedSha256 != null) {
                val actual = sha.digest().joinToString("") { "%02x".format(it) }
                require(actual.equals(expectedSha256, ignoreCase = true)) {
                    "SHA-256 mismatch for ${dest.name}"
                }
            }
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        } finally {
            conn.disconnect()
        }
        if (dest.exists()) dest.delete()
        require(tmp.renameTo(dest)) { "Cannot finalize ${dest.name}" }
        dest.setReadable(true, false)
        dest.setExecutable(true, false)
        return dest
    }

    private fun downloadText(url: String, maximum: Int): String {
        val conn = open(url)
        val bytes = try {
            conn.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(output.size() + n <= maximum) { "Response too large" }
                    output.write(buffer, 0, n)
                }
                output.toByteArray()
            }
        } finally {
            conn.disconnect()
        }
        return bytes.toString(Charsets.UTF_8)
    }

    private fun isAllowedGithubUrl(rawUrl: String): Boolean = runCatching {
        val u = URL(rawUrl)
        u.protocol.equals("https", ignoreCase = true) && u.host.lowercase() in ALLOWED_GITHUB_HOSTS
    }.getOrDefault(false)

    private fun open(url: String): HttpURLConnection {
        require(isAllowedGithubUrl(url)) { "Untrusted URL rejected: $url" }
        return (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "UniRoot/${unirootVersionName(context)}")
            connect()
            if (!isAllowedGithubUrl(this.url.toString())) {
                disconnect()
                throw IllegalArgumentException("Redirect to untrusted host rejected")
            }
            if (responseCode != HttpURLConnection.HTTP_OK) {
                val code = responseCode
                disconnect()
                throw IllegalArgumentException("HTTP $code for $url")
            }
        }
    }

    private fun unirootVersionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
    }.getOrDefault("?")

    private fun JSONArray.toStringList(): List<String> = buildList {
        for (i in 0 until length()) add(getString(i))
    }

    companion object {
        private const val RMG_COMMIT_API = "https://api.github.com/repos/BuSung-dev/Root-My-Galaxy-Payloads/git/ref/heads/main"
        private const val RMG_RAW = "https://raw.githubusercontent.com/BuSung-dev/Root-My-Galaxy-Payloads"
        private const val RMG_RAW_MAIN = "$RMG_RAW/main/"
        private const val MAX_COMMIT_RESPONSE_BYTES = 16 * 1024
        private const val MAX_MANIFEST_BYTES = 256 * 1024
        private const val MAX_RELEASE_BYTES = 512 * 1024
        private const val MAX_ARTIFACT_BYTES = 128L * 1024L * 1024L
        private val SAFE_ID_RE = Regex("^[A-Za-z0-9._-]+$")
        private val ALLOWED_GITHUB_HOSTS = setOf(
            "github.com",
            "api.github.com",
            "raw.githubusercontent.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
        )
    }
}
