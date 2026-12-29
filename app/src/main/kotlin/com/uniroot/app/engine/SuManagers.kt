package com.uniroot.app.engine

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.util.zip.ZipFile

data class SuManager(
    val packageName: String,
    val label: String,
    val versionName: String = "",
    val versionCode: Long = 0L,
)

/**
 * KernelSU-family manager discovery and persisted selection, shared by the
 * Wacom HID and POSIX timer pipelines. Detection scans non-system apps for a
 * bundled/installed `libksud.so`; known package ids are merged as fallbacks so
 * restricted package visibility cannot hide every manager.
 */
object SuManagers {

    private const val PREFS = "su_manager"
    private const val KEY_PACKAGE = "package"
    private const val KEY_DISABLE_MODULES = "disable_modules"

    private val KNOWN = listOf(
        "me.weishu.kernelsu",
        "com.derq31.kernelsu",
        "com.rifsxd.ksunext",
        "com.rifsxd.ksunext.debug",
        "com.kowx712.kernelsu",
        "com.sukisu.ultra",
        "com.resukisu.resukisu",
        "com.king.kernelsu",
        "com.dark.ksu.manager",
        "me.weishu.kernelsu.pr",
    )

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun packageInfo(context: Context, pkg: String): android.content.pm.PackageInfo? = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(pkg, 0)
        }
    }.getOrNull()

    private fun appInfo(context: Context, pkg: String): ApplicationInfo? = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getApplicationInfo(pkg, 0)
        }
    }.getOrNull()

    fun installed(context: Context): List<SuManager> {
        val pm = context.packageManager
        val found = linkedMapOf<String, SuManager>()
        runCatching {
            val apps = if (Build.VERSION.SDK_INT >= 33) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
            }
            for (app in apps) {
                if ((app.flags and ApplicationInfo.FLAG_SYSTEM) != 0) continue
                if (!hasKsud(app)) continue
                val info = packageInfo(context, app.packageName)
                val label = runCatching { app.loadLabel(pm).toString() }.getOrDefault(app.packageName)
                found[app.packageName] = SuManager(
                    packageName = app.packageName,
                    label = label.ifBlank { app.packageName },
                    versionName = info?.versionName?.trim().orEmpty(),
                    versionCode = info?.longVersionCode ?: 0L,
                )
            }
        }
        // Fallback ids: include when actually installed, even if the dynamic
        // ksud scan could not see the APK/native dir.
        for (pkg in KNOWN) {
            if (found.containsKey(pkg)) continue
            val info = packageInfo(context, pkg) ?: continue
            val app = appInfo(context, pkg)
            val label = runCatching {
                app?.loadLabel(pm)?.toString()
            }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: pkg.substringAfterLast('.')
            found[pkg] = SuManager(
                packageName = pkg,
                label = label,
                versionName = info.versionName?.trim().orEmpty(),
                versionCode = info.longVersionCode,
            )
        }
        return found.values.sortedWith(compareBy({ it.label.lowercase() }, { it.packageName }))
    }

    fun savedPackage(context: Context): String? = prefs(context).getString(KEY_PACKAGE, null)

    fun select(context: Context, packageName: String) {
        prefs(context).edit().putString(KEY_PACKAGE, packageName).apply()
    }

    fun clearSelection(context: Context) {
        prefs(context).edit().remove(KEY_PACKAGE).apply()
    }

    fun selected(context: Context): SuManager? {
        val saved = savedPackage(context) ?: return null
        val match = installed(context).firstOrNull { it.packageName == saved }
        if (match == null) clearSelection(context)
        return match
    }

    fun selectedPackage(context: Context): String? = selected(context)?.packageName

    fun ksudLib(context: Context, packageName: String): String? {
        val app = appInfo(context, packageName) ?: return null
        val lib = File(app.nativeLibraryDir ?: return null, "libksud.so")
        return if (lib.isFile) lib.absolutePath else null
    }

    /** App uid of the manager for the caller's user; kernel compares uid % 100000. */
    fun uid(context: Context, packageName: String): Int? = appInfo(context, packageName)?.uid

    fun disableModules(context: Context): Boolean =
        prefs(context).getBoolean(KEY_DISABLE_MODULES, false)

    fun setDisableModules(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DISABLE_MODULES, enabled).apply()
    }

    fun isKnownPackage(pkg: String): Boolean = pkg in KNOWN

    private fun hasKsud(app: ApplicationInfo): Boolean {
        val libDir = app.nativeLibraryDir
        if (!libDir.isNullOrEmpty() && File(libDir, "libksud.so").isFile) return true
        return apkHasKsud(app.sourceDir)
    }

    private fun apkHasKsud(path: String?): Boolean {
        if (path.isNullOrEmpty()) return false
        return runCatching {
            ZipFile(path).use { zip ->
                zip.getEntry("lib/arm64/libksud.so") != null ||
                    zip.getEntry("lib/arm64-v8a/libksud.so") != null
            }
        }.getOrDefault(false)
    }
}
