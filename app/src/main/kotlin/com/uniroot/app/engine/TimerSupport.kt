package com.uniroot.app.engine

import org.json.JSONObject

/**
 * Pure text rules for timer kernel profiles: conf parsing, kernel matching,
 * rank selection, validation, pinned-mismatch notes and label extraction.
 */
object ProfileRules {

    const val RANK_NONE = -1
    const val RANK_FALLBACK = 1
    const val RANK_EXACT = 0

    fun isBlank(v: String?): Boolean = v == null || v.trim().isEmpty()

    private fun releaseMatches(configured: String?, running: String?): Boolean {
        if (isBlank(configured) || isBlank(running)) return false
        if (configured == running) return true
        return strip4k(configured!!) == strip4k(running!!)
    }

    private fun strip4k(release: String): String =
        if (release.endsWith("-4k")) release.substring(0, release.length - 3) else release

    private fun releasePrefixMatches(prefix: String?, running: String?): Boolean {
        if (isBlank(prefix) || isBlank(running)) return false
        val p = prefix!!
        val r = running!!
        if (!r.startsWith(p)) return false
        return r.length == p.length || r[p.length] == '-'
    }

    private fun identityMatches(
        fields: Map<String, String>,
        model: String,
        androidRelease: String,
        sdkInt: Int,
    ): Boolean {
        val wantModel = fields["device_model"]
        val wantRelease = fields["android_release"]
        val wantSdk = fields["sdk_int"]
        if (isBlank(wantModel) || isBlank(wantRelease)) return false
        if (wantModel != model) return false
        if (wantRelease != androidRelease) return false
        return isBlank(wantSdk) || wantSdk == sdkInt.toString()
    }

    fun readFields(text: String): Map<String, String> = fieldsFromText(text)

    fun fieldsFromText(text: String): Map<String, String> {
        val out = HashMap<String, String>()
        if (text.isEmpty()) return out
        for (line in text.split("\n")) putField(out, line)
        return out
    }

    private fun putField(out: MutableMap<String, String>, rawLine: String) {
        var line = rawLine
        val hash = line.indexOf('#')
        if (hash >= 0) line = line.substring(0, hash)
        val dsl = line.indexOf("//")
        if (dsl >= 0) line = line.substring(0, dsl)
        val eq = line.indexOf('=')
        if (eq < 0) return
        val key = line.substring(0, eq).trim()
        var value = line.substring(eq + 1).trim()
        if (value.length >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length - 1)
        }
        if (key.isNotEmpty() && value.isNotEmpty()) out[key] = value
    }

    private fun defaults(): HashMap<String, String> {
        val d = HashMap<String, String>()
        d["page_size"] = "4096"
        d["page_shift"] = "12"
        d["slab_order"] = "1"
        d["slab_size"] = "8192"
        d["linear_min"] = "0xffffff0000000000"
        d["linear_max"] = "0xffffffc000000000"
        d["cred_security_off"] = "0x80"
        d["cred_user_off"] = "0x88"
        d["cred_userns_off"] = "0x90"
        d["cred_ucounts_off"] = "0x98"
        d["cred_group_off"] = "0xa0"
        d["cred_euid_off"] = "0x18"
        d["cred_cap_off"] = "0x30"
        d["cred_cap_count"] = "5"
        d["fake_cred_off"] = "0x18"
        d["timer_alloc"] = "0x108"
        d["timer_node_off"] = "0x78"
        d["alloc_req_off"] = "0x10"
        d["task_alloc_bytes"] = "0x12c0"
        d["fullcap"] = "0x1ffffffffff"
        d["selinux_blob_off"] = "0x0"
        d["selinux_sid_kernel"] = "1"
        d["samsung_package"] = "me.weishu.kernelsu"
        return d
    }

    private val REQUIRED = arrayOf(
        "timer_site",
        "selinux_state",
        "task_cred_off",
        "copy_process_low21",
        "task_alloc_bytes",
        "ksu_kmi",
        "release",
        "cred_req",
        "cred_alloc",
        "root_user",
        "init_user_ns",
        "init_ucounts",
        "init_groups",
        "cred_security_off",
        "cred_user_off",
        "cred_userns_off",
        "cred_ucounts_off",
        "cred_group_off",
        "fake_cred_off",
        "cred_cap_off",
    )

    fun validate(fields: Map<String, String>): String? {
        val f = defaults()
        f.putAll(fields)
        if (isBlank(fields["release"]) && isBlank(fields["release_prefix"])) {
            return "no release or release_prefix"
        }
        f["release"] = if (isBlank(fields["release"])) fields["release_prefix"] ?: "" else fields["release"] ?: ""
        for (key in REQUIRED) {
            val value = f[key]
            if (isBlank(value)) return "missing $key"
            if (!isNonZero(value)) return "$key must not be zero"
        }
        if (!isPositive(f["cred_cap_count"])) return "cred_cap_count must be greater than zero"
        val pageSize = parse(f["page_size"]) ?: -1L
        val slab = parse(f["slab_size"]) ?: -1L
        if (pageSize <= 0 || (pageSize and (pageSize - 1)) != 0L) return "page_size is not a power of two"
        if (slab <= 0 || (slab and (slab - 1)) != 0L) return "slab_size is not a power of two"
        if (isSamsungProfile(f)) {
            val hash = f["defex_creds_hash"]
            if (isBlank(hash) || !isNonZero(hash)) return "samsung profile without defex_creds_hash"
            val pkg = f["samsung_package"]
            if (pkg != "me.weishu.kernelsu") {
                return "samsung profile targets " + (pkg ?: "no manager") +
                    "; Samsung mode requires me.weishu.kernelsu"
            }
        }
        return null
    }

    private fun isNonZero(value: String?): Boolean {
        if (isBlank(value)) return false
        val v = value!!.trim()
        if (v.startsWith("0x") || v.startsWith("0X") ||
            Character.isDigit(v[0]) || v[0] == '-'
        ) {
            val parsed = parse(v) ?: return false
            return parsed != 0L
        }
        return true
    }

    private fun parse(value: String?): Long? {
        if (value == null) return null
        val v = value.trim()
        return try {
            if (v.startsWith("0x") || v.startsWith("0X")) {
                java.lang.Long.parseUnsignedLong(v.substring(2), 16)
            } else if (v.startsWith("0") && v.length > 1) {
                java.lang.Long.parseUnsignedLong(v.substring(1), 8)
            } else {
                java.lang.Long.parseUnsignedLong(v)
            }
        } catch (e: NumberFormatException) {
            null
        }
    }

    private fun isPositive(value: String?): Boolean = (parse(value) ?: -1L) > 0L

    fun isSamsungProfile(fields: Map<String, String>): Boolean = fields["samsung_mode"] == "1"

    fun matchesKernel(fields: Map<String, String>, release: String, pageSize: Long): Boolean {
        if (!releaseMatches(fields["release"], release) &&
            !releasePrefixMatches(fields["release_prefix"], release)
        ) {
            return false
        }
        val wantPage = fields["page_size"]
        if (isBlank(wantPage)) return pageSize == 4096L
        val want = try {
            java.lang.Long.decode(wantPage!!.trim())
        } catch (t: Throwable) {
            return false
        }
        return want == pageSize
    }

    fun matchRank(
        fields: Map<String, String>,
        kind: String,
        release: String,
        pageSize: Long,
        samsungMode: Boolean,
        model: String,
        androidRelease: String,
        sdkInt: Int,
    ): Int {
        if (kind == "pushed") return RANK_NONE
        if (isSamsungProfile(fields) != samsungMode) return RANK_NONE
        if (!matchesKernel(fields, release, pageSize)) return RANK_NONE
        if (kind == "samsung") {
            if (isBlank(fields["device_model"])) return RANK_FALLBACK
            return if (identityMatches(fields, model, androidRelease, sdkInt)) RANK_EXACT else RANK_NONE
        }
        if (kind == "dirty") {
            return if (identityMatches(fields, model, androidRelease, sdkInt)) RANK_FALLBACK else RANK_NONE
        }
        return RANK_EXACT
    }

    fun pinnedProblem(confExists: Boolean): String? =
        if (confExists) null else "profile not found (was it removed by an update?)"

    fun pinnedMismatches(
        fields: Map<String, String>,
        samsung: Boolean,
        release: String,
        pageSize: Long,
        model: String,
        androidRelease: String,
        sdkInt: Int,
    ): List<String> {
        val out = ArrayList<String>()
        val confSamsung = isSamsungProfile(fields)
        if (confSamsung != samsung) {
            out.add(
                if (confSamsung) "Samsung profile while Samsung mode is off"
                else "generic profile while Samsung mode is on"
            )
        }
        if (!matchesKernel(fields, release, pageSize)) {
            out.add(
                "profile does not match this kernel (uname -r = $release, page size = $pageSize)"
            )
        }
        val confModel = fields["device_model"]
        if (!isBlank(confModel) && !identityMatches(fields, model, androidRelease, sdkInt)) {
            out.add(
                "device identity differs (conf=$confModel/${fields["android_release"]}, device=$model/$androidRelease)"
            )
        }
        return out
    }

    private fun isHeaderField(body: String): Boolean {
        val space = body.indexOf(' ')
        val colon = body.indexOf(':')
        return colon > 0 && colon <= 12 && (space < 0 || space > colon)
    }

    fun label(text: String, fallbackName: String): String {
        var profileLine: String? = null
        var device: StringBuilder? = null
        for (line in text.lineSequence()) {
            val t = line.trim()
            if (!t.startsWith("#")) {
                if (t.isNotEmpty()) break
                continue
            }
            val body = t.substring(1).trim()
            if (body.startsWith("Device:", ignoreCase = true)) {
                device = StringBuilder(body.substring(7).trim())
                continue
            }
            val dev = device
            if (dev != null) {
                val sofar = dev.toString()
                val listOpen = sofar.endsWith("/") || sofar.endsWith(",")
                if (body.isEmpty() || !listOpen || isHeaderField(body)) break
                dev.append(' ').append(body)
                continue
            }
            if (profileLine == null &&
                body.startsWith("TimerUAF kernel profile", ignoreCase = true)
            ) {
                var candidate = body.substring(23).trim()
                if (candidate.startsWith(":")) {
                    candidate = candidate.substring(1).trim()
                    if (candidate.isNotEmpty()) profileLine = candidate
                }
            }
        }
        val dev = device
        if (dev != null && dev.isNotEmpty()) return dev.toString()
        return profileLine ?: fallbackName
    }
}

/**
 * Turns one exploit run's console text into a failure signature, ported
 * verbatim from the upstream FailureClassifier.
 */
object FailureClassifier {

    const val RACY = 0
    const val STRONG = 1
    const val DETERMINISTIC = 2

    private const val MAX_SIGS = 6
    private const val FULL_PLANT_ATTEMPTS = 6
    private const val FORCE_LINES = 6

    data class Verdict(
        val ok: Boolean,
        val primary: String,
        val certainty: Int,
        val real: Boolean,
        val attempts: Int,
        val why: String,
    ) {
        fun certaintyName(): String = when (certainty) {
            DETERMINISTIC -> "structural"
            STRONG -> "strong"
            else -> "racy"
        }
    }

    private class Sig(
        val id: String,
        val certainty: Int,
        val require: String?,
        vararg val needles: String,
    )

    private val SIGS = arrayOf(
        // ---- structural
        Sig("conf_unreadable", DETERMINISTIC, null, "cannot open conf:"),
        Sig("conf_missing_fields", DETERMINISTIC, null, "conf missing required fields"),
        Sig("conf_release_mismatch", DETERMINISTIC, null, "conf release mismatch", "conf release prefix mismatch"),
        Sig("conf_page_mismatch", DETERMINISTIC, null, "conf page size mismatch"),
        Sig("conf_bad_slab", DETERMINISTIC, null, "conf page/slab size is not a power of two"),
        Sig(
            "conf_samsung_invalid", DETERMINISTIC, null,
            "samsung profile missing defex_creds_hash",
            "samsung profile targets",
            "--samsung requires a samsung_mode=1 profile",
        ),
        Sig("profile_selfcheck_failed", DETERMINISTIC, null, "[selfcheck] FAIL "),
        Sig("cpu_pin_denied", DETERMINISTIC, null, "cannot pin to cpu"),
        Sig("trace_event_disabled", DETERMINISTIC, "kmem:", "is not enabled ("),
        Sig("no_kmem_records", DETERMINISTIC, null, "holds no kmem_cache_alloc record"),
        Sig("timer_alloc_wrong", DETERMINISTIC, null, "none with bytes_req"),
        Sig("timer_site_wrong", DETERMINISTIC, null, "no call_site has low21", "text layout differs from the profile"),
        Sig("slab_geometry_wrong", DETERMINISTIC, null, "is not a multiple of timer_alloc"),
        Sig(
            "binary_old", DETERMINISTIC, null,
            "does not understand --conf",
            "BREAKING CHANGE: Chillet's Laboratory app is too old",
        ),
        Sig("binary_rejected", DETERMINISTIC, null, "installed exploit rejected for this kernel", "timer is not installed"),
        Sig("no_profile_matched", DETERMINISTIC, null, "kernel conf matched uname -r = "),
        Sig("profile_override_dropped", STRONG, null, "profile override ", "ignored: "),

        // ---- strong
        Sig("stage_write_failed", STRONG, null, "[-] stage "),
        Sig("selinux_write_failed", STRONG, null, "selinux write failed"),
        Sig("kaslr_missing", STRONG, null, "no KASLR slide"),
        Sig("child_task_missing", STRONG, null, "child task not leaked"),
        Sig("spray_pool_empty", STRONG, null, "no spray sockets"),
        Sig("base_calibration_failed", STRONG, null, "base calibration failed"),
        Sig("cred_leak_failed", STRONG, null, "cred leak failed"),
        Sig("page_events_missing", STRONG, null, "page event ids not found"),
        Sig("buffer_size_denied", STRONG, null, "buffer_size_kb write failed"),
        Sig("cred_write_lost", STRONG, null, "cred writes did not land", "child did not reach euid 0"),
        Sig("setuid_failed", STRONG, null, "not euid 0; not running a shell"),
        Sig(
            "child_died_in_endgame", STRONG, "child exit status=0",
            "child report missing",
            "child died before it could report",
        ),
        Sig("shell_exec_failed", STRONG, null, "shell exec failed errno="),
        Sig(
            "samsung_domain_failed", STRONG, null,
            "init-domain switch failed",
            "[samsung] bind mount failed",
            "[samsung] unshare failed",
        ),
        Sig("ksu_not_loaded", STRONG, null, "KernelSU did not load", "KernelSU failed"),
        Sig(
            "shizuku_unavailable", STRONG, null,
            "Shizuku did not start",
            "could not bind the Shizuku user service",
            "Shizuku permission is not granted",
        ),

        // ---- racy
        Sig("plant_exhausted", RACY, null, "no successful plant", "no euid plant"),
        Sig("plant_no_zombie", RACY, null, "no zombie; holding child"),
        Sig("plant_exec_succeeded", RACY, null, "exec succeeded (status="),
        Sig("plant_reap_odd", RACY, null, "reap status not SIGKILL"),
        Sig("plant_burst_missed", RACY, null, "burst missed; holding zombie"),
        Sig("plant_scan_missed", RACY, null, "victim not captured", "victim index missing"),
        Sig("fake_cred_spill", RACY, null, "fake cred spills"),
        Sig("plant_uid_not_zero", RACY, null, "left child uid=", "left child euid="),
        Sig(
            "plant_io_failed", RACY, null,
            "pipe failed", "fork failed", "ack failed",
            "exec tid not received", "timer go failed", "trigger never ready",
        ),
    )

    fun classify(text: String?, ok: Boolean): Verdict {
        val body = text ?: ""
        val attempts = attempts(body)
        if (ok) {
            return Verdict(true, "ok", RACY, false, attempts, "run reached its goal")
        }
        val forced = forceLines(body)
        if (forced.isNotEmpty()) {
            return Verdict(false, "profile_forced", DETERMINISTIC, true, attempts, forced.joinToString("\n"))
        }
        var matched = ArrayList<String>()
        val seen = LinkedHashSet<String>()
        val promoted = LinkedHashSet<String>()
        var primary: String? = null
        var certainty = RACY
        for (sig in SIGS) {
            if (!hits(body, sig)) continue
            if (!seen.add(sig.id)) continue
            matched.add(sig.id)
            if (primary == null || certainty < sig.certainty) {
                certainty = sig.certainty
                primary = sig.id
            }
        }
        if (matched.contains("plant_exhausted") && attempts >= FULL_PLANT_ATTEMPTS) {
            if (certainty < STRONG) {
                certainty = STRONG
                primary = "plant_exhausted"
            }
            promoted.add("plant_exhausted")
        }
        if (matched.size > MAX_SIGS) {
            matched = ArrayList(matched.subList(0, MAX_SIGS))
        }
        var strongSigs = 0
        for (id in matched) {
            val c = certaintyOf(id)
            if (c >= STRONG || promoted.contains(id)) strongSigs++
        }
        val real: Boolean
        val why: String
        if (matched.isEmpty()) {
            real = false
            why = "no known signature; run ended without root and without a recognised line"
        } else if (certainty == DETERMINISTIC) {
            real = true
            why = "structural gate $primary; fails identically on the next run"
        } else if (strongSigs >= 2) {
            real = true
            why = "$strongSigs independent failures in one run (cascade)"
        } else if (promoted.contains("plant_exhausted")) {
            real = true
            why = "all $attempts plant attempts lost; the free is not landing"
        } else {
            real = false
            why = "single $primary after $attempts plant attempt(s); not proof of anything on its own"
        }
        return Verdict(false, primary ?: "unknown_failure", certainty, real, attempts, why)
    }

    fun abortReason(text: String?): String? {
        if (text == null) return null
        var refusal: String? = null
        var last: String? = null
        for (line in text.split("\n")) {
            val t = line.trim()
            if (t.isEmpty()) continue
            if (t.startsWith("[-] ")) refusal = t
            if (!t.startsWith("=== start") && !t.startsWith("[+] ")) last = t
        }
        return refusal ?: last
    }

    private fun certaintyOf(id: String): Int {
        for (sig in SIGS) if (sig.id == id) return sig.certainty
        return RACY
    }

    private fun hits(body: String, sig: Sig): Boolean {
        if (sig.require != null && !body.contains(sig.require)) return false
        for (needle in sig.needles) if (body.contains(needle)) return true
        return false
    }

    private fun attempts(text: String): Int {
        var best = 0
        var i = 0
        val key = "plant attempt "
        while (true) {
            i = text.indexOf(key, i)
            if (i < 0) break
            var j = i + key.length
            var v = 0
            var n = 0
            while (j < text.length && Character.isDigit(text[j]) && n < 3) {
                v = v * 10 + (text[j] - '0')
                j++
                n++
            }
            if (n > 0 && v > best) best = v
            i = j
        }
        var k = 0
        while (true) {
            k = text.indexOf("] plant", k)
            if (k < 0) break
            var j = k + 7
            var v = 0
            var n = 0
            while (j < text.length && Character.isDigit(text[j]) && n < 2) {
                v = v * 10 + (text[j] - '0')
                j++
                n++
            }
            if (n > 0 && v + 1 > best) best = v + 1
            k = j
        }
        return best
    }

    private fun forceLines(body: String): List<String> {
        val out = ArrayList<String>()
        for (line in body.split("\n")) {
            val t = line.trim()
            if (!t.startsWith("[force] ")) continue
            if (out.size >= FORCE_LINES) break
            out.add(t)
        }
        return out
    }
}

data class TimerProfile(
    val name: String,
    val kind: String,
    val label: String,
    val release: String,
    val releasePrefix: String,
    val pageSize: String,
    val deviceModel: String,
    val androidRelease: String,
    val sdkInt: String,
    val ksuKmi: String,
    val samsung: Boolean,
    val automatic: Boolean,
    val matchesKernel: Boolean,
) {
    fun banner(): String {
        if (release.isNotEmpty()) return release
        return if (releasePrefix.isEmpty()) "?" else "$releasePrefix…"
    }

    fun identity(): String? {
        if (deviceModel.isEmpty()) return null
        val sb = StringBuilder(deviceModel)
        if (androidRelease.isNotEmpty()) sb.append(" / Android ").append(androidRelease)
        if (sdkInt.isNotEmpty()) sb.append(" / SDK ").append(sdkInt)
        return sb.toString()
    }

    fun pages(): String = try {
        val bytes = java.lang.Long.decode(pageSize)
        "${bytes / 1024}K"
    } catch (t: Throwable) {
        "?"
    }
}

data class TimerCatalog(
    val runningRelease: String,
    val runningPageSize: Long,
    val deviceModel: String,
    val androidRelease: String,
    val sdkInt: Int,
    val override: String,
    val profiles: List<TimerProfile>,
) {
    fun selected(): TimerProfile? = find(override)

    fun automatic(): TimerProfile? = profiles.firstOrNull { it.automatic }

    fun find(name: String): TimerProfile? {
        if (name.isEmpty()) return null
        return profiles.firstOrNull { it.name == name }
    }

    fun summary(): String {
        val pinned = selected()
        if (pinned != null) return "${pinned.label} (pinned)"
        val auto = automatic()
        if (auto != null) return "${auto.label} (auto)"
        return "No profile matched this kernel"
    }
}

object KernelProfiles {

    fun parse(raw: String?): TimerCatalog? {
        if (raw == null || raw.trim().isEmpty()) return null
        return try {
            val root = JSONObject(raw)
            if (root.optJSONArray("profiles") == null) return null
            val list = ArrayList<TimerProfile>()
            val array = root.optJSONArray("profiles")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val o = array.optJSONObject(i) ?: continue
                    list.add(profileFrom(o))
                }
            }
            TimerCatalog(
                runningRelease = root.optString("running_release", "?"),
                runningPageSize = root.optLong("running_page_size", 0L),
                deviceModel = root.optString("device_model", ""),
                androidRelease = root.optString("android_release", ""),
                sdkInt = root.optInt("sdk_int", 0),
                override = root.optString("override", ""),
                profiles = list,
            )
        } catch (t: Throwable) {
            null
        }
    }

    private fun profileFrom(o: JSONObject): TimerProfile {
        val name = o.optString("name", "")
        return TimerProfile(
            name = name,
            kind = o.optString("kind", "generic"),
            label = o.optString("label", name),
            release = o.optString("release", ""),
            releasePrefix = o.optString("release_prefix", ""),
            pageSize = o.optString("page_size", ""),
            deviceModel = o.optString("device_model", ""),
            androidRelease = o.optString("android_release", ""),
            sdkInt = o.optString("sdk_int", ""),
            ksuKmi = o.optString("ksu_kmi", ""),
            samsung = o.optBoolean("samsung", false),
            automatic = o.optBoolean("automatic", false),
            matchesKernel = o.optBoolean("matches_kernel", true),
        )
    }
}
