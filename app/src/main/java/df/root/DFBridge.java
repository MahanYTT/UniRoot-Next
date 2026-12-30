package df.root;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.net.IpSecAlgorithm;
import android.net.IpSecManager;
import android.net.IpSecTransform;

import dalvik.system.PathClassLoader;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.security.SecureRandom;

/**
 * "New method (fast)" engine — port of diabl0w/DFRoot (DirtyFrag CVE-2026-43284).
 * Public APIs only: IpSecManager allocates the socket + SPI + transform, the
 * native engine (libexp/libexpnext) patches the kernel page cache and ksud
 * is bind-mounted over logcat. No root, no Shizuku, no profile.
 *
 * NOTE: this is the EXACT 4.4.7 engine (the version whose manual Root now
 * was proven working on-device). The caller loads the native lib itself.
 */
public final class DFBridge {

    public static final int RC_LOG_BUFFER_OFF = 4;

    private static String loadedLib = null;
    private static String isolatedLib = null;
    private static Method isolatedNativeRunAll = null;

    private DFBridge() {}

    /** Reads an Android system property via reflection (android.os.SystemProperties is hidden). */
    private static String getSystemProperty(String key, String def) {
        try {
            Class<?> cls = Class.forName("android.os.SystemProperties");
            return (String) cls.getMethod("get", String.class, String.class).invoke(null, key, def);
        } catch (Exception e) {
            return def;
        }
    }

    /**
     * Loads the flavor-matching native engine. Both libexp.so and libexpnext.so
     * export Java_df_root_DFBridge_nativeRunAll, so the first flavor binds directly
     * in the app ClassLoader, while a live in-session switch to the opposite flavor
     * delegates nativeRunAll through an isolated child PathClassLoader so ART binds
     * the second .so cleanly without requiring an app restart.
     */
    public static synchronized void load(boolean next) {
        String want = next ? "expnext" : "exp";
        if (loadedLib == null) {
            System.loadLibrary(want);
            loadedLib = want;
        }
    }

    private static synchronized int invokeNativeEngine(
            Context context, boolean next, IReporter reporter, int encapPort, int spi,
            byte[] aesCbcKey, byte[] hmacKey, int icvLen, int senderPort, boolean softReboot
    ) throws Exception {
        load(next);
        String want = next ? "expnext" : "exp";
        if (want.equals(loadedLib)) {
            return nativeRunAll(reporter, encapPort, spi, aesCbcKey, hmacKey, icvLen, senderPort, softReboot);
        }
        if (isolatedNativeRunAll == null || !want.equals(isolatedLib)) {
            ApplicationInfo ai = context.getApplicationInfo();
            final ClassLoader parent = DFBridge.class.getClassLoader();
            PathClassLoader isolatedLoader = new PathClassLoader(
                    ai.sourceDir, ai.nativeLibraryDir, parent
            ) {
                @Override
                protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                    if ("df.root.DFBridge".equals(name)) {
                        Class<?> c = findLoadedClass(name);
                        if (c == null) {
                            c = findClass(name);
                        }
                        if (resolve) {
                            resolveClass(c);
                        }
                        return c;
                    }
                    return super.loadClass(name, resolve);
                }
            };
            Class<?> altBridge = isolatedLoader.loadClass("df.root.DFBridge");
            altBridge.getMethod("load", boolean.class).invoke(null, next);
            isolatedNativeRunAll = altBridge.getMethod(
                    "nativeRunAll",
                    IReporter.class, int.class, int.class,
                    byte[].class, byte[].class, int.class,
                    int.class, boolean.class
            );
            isolatedLib = want;
        }
        try {
            Object res = isolatedNativeRunAll.invoke(
                    null, reporter, encapPort, spi, aesCbcKey, hmacKey, icvLen, senderPort, softReboot
            );
            return (Integer) res;
        } catch (InvocationTargetException ite) {
            Throwable cause = ite.getTargetException();
            if (cause instanceof Exception) throw (Exception) cause;
            throw new RuntimeException(cause);
        }
    }

    public static native int nativeRunAll(IReporter reporter, int encapPort, int spi,
                                          byte[] aesCbcKey, byte[] hmacKey, int icvLen,
                                          int senderPort, boolean softReboot);

    /** One full privileged-free root run. Returns the engine rc (0 = rooted). */
    public static int run(Context context, boolean next, boolean softReboot, IReporter reporter) {
        try {
            // Already hooked this boot — nothing to do (same guard as DFRoot's ExploitRunner).
            if (new File("/dev/df").exists()) {
                reporter.report("already hooked, skipping\n");
                return 0;
            }

            // The DirtyFrag page-cache write relies on the log buffer; if the user set
            // Developer Options -> Log buffer size to Off (persist.log.tag starts with 'S')
            // the patch silently fails. Bail early with an actionable message (DFRoot does the same).
            String logTag = getSystemProperty("persist.log.tag", "");
            if (!logTag.isEmpty() && Character.toUpperCase(logTag.charAt(0)) == 'S') {
                reporter.report("ERROR: Developer Options -> 'Log buffer size' is set to Off.\n"
                        + "Change it to any other value and retry.\n");
                return RC_LOG_BUFFER_OFF;
            }

            IpSecManager ipsec = (IpSecManager) context.getSystemService(Context.IPSEC_SERVICE);
            if (ipsec == null) {
                reporter.report("ERROR: IpSecManager unavailable\n");
                return -1;
            }

            IpSecManager.UdpEncapsulationSocket encapSock = null;
            IpSecManager.SecurityParameterIndex spiObj = null;
            IpSecTransform transform = null;
            try {
                encapSock = ipsec.openUdpEncapsulationSocket();
                int encapPort = encapSock.getPort();
                reporter.report("encap port: " + encapPort + "\n");

                InetAddress loopback = InetAddress.getByName("127.0.0.1");
                spiObj = ipsec.allocateSecurityParameterIndex(loopback);
                int spiVal = spiObj.getSpi();
                reporter.report("spi: 0x" + Integer.toHexString(spiVal) + "\n");

                SecureRandom rng = new SecureRandom();
                byte[] aesKey = new byte[32]; rng.nextBytes(aesKey);
                byte[] hmacKey = new byte[32]; rng.nextBytes(hmacKey);

                IpSecAlgorithm enc = new IpSecAlgorithm(IpSecAlgorithm.CRYPT_AES_CBC, aesKey);

                int senderPort;
                try (DatagramSocket senderSock = new DatagramSocket()) {
                    senderPort = senderSock.getLocalPort();
                }

                transform = new IpSecTransform.Builder(context)
                        .setEncryption(enc)
                        .setIpv4Encapsulation(encapSock, senderPort)
                        .buildTransportModeTransform(loopback, spiObj);

                stageKsud(context, next, softReboot, reporter, null);

                // The Next ksud CLI rejects --soft-reboot: soft-reboot is handled inside
                // the staged Next ksud binary itself (late-load -> emulated_soft_reboot).
                boolean sb = next ? false : softReboot;
                return invokeNativeEngine(context, next, reporter, encapPort, spiVal, aesKey, hmacKey, 128 / 8, senderPort, sb);
            } finally {
                if (transform != null) {
                    try { transform.close(); } catch (Exception ignored) {}
                }
                if (spiObj != null) {
                    try { spiObj.close(); } catch (Exception ignored) {}
                }
                if (encapSock != null) {
                    try { encapSock.close(); } catch (Exception ignored) {}
                }
            }
        } catch (Exception e) {
            reporter.report("\nexception: " + e + "\n");
            return -1;
        }
    }

    /** Stages the flavor's ksud (user-patched custom first, then bundled). */
    public static void stageKsud(Context context, boolean next, IReporter reporter) throws IOException {
        stageKsud(context, next, true, reporter, null);
    }

    /**
     * Same, with an explicit ksud Next profile asset — the id of a file in
     * assets/df/ksud-next/ picked on the home page (see KsudNextProfiles).
     * null = auto: selected profile if any, else the legacy bundled ksud.
     */
    public static void stageKsud(Context context, boolean next, IReporter reporter,
                                 String ksudNextAsset) throws IOException {
        stageKsud(context, next, true, reporter, ksudNextAsset);
    }

    public static File stagedBinaryFile(Context context, boolean next) {
        File root = context.getFilesDir().getParentFile();
        if (next) {
            File real = new File(root, "ksud-next-real");
            if (real.isFile()) return real;
        }
        return new File(root, "ksud");
    }

    public static void stageKsud(Context context, boolean next, boolean softReboot,
                                 IReporter reporter, String ksudNextAsset) throws IOException {
        // S23 silent auto-detect: the DirtyFrag module embedded in libexp is built
        // for vermagic 5.15.202-android13-5.15.202_r00; the S23 (dm1q) runs
        // 5.15.197-android13-8-...AGZIF, so the module never loads there and the
        // run dies with "libc++: mutex acquired, forking" then rc=2. On exactly
        // that kernel the proven S23 path (3.3.0-s938x-proven ksud + wrapper) is
        // staged instead — silently, no user action needed.
        if (next && isS23Kernel()) {
            stageAsset(context, "df/ksud-next/3.3.0-s938x-proven",
                    new File(context.getFilesDir().getParentFile(), "ksud-next-real"), reporter);
            stageAsset(context, "df/ksud-wrapper-next.sh",
                    new File(context.getFilesDir().getParentFile(), "ksud"), reporter);
            return;
        }
        File root = context.getFilesDir().getParentFile();
        File ksudDest = new File(root, "ksud");
        File ksudNextReal = new File(root, "ksud-next-real");
        // User-patched ksud (Advanced -> Patch custom ko): wins over bundled.
        File custom = new File(root, next ? "ksud-custom-next" : "ksud-custom-classic");
        if (custom.isFile() && custom.length() > 100_000) {
            if (next) {
                copyFile(custom, ksudNextReal);
                stageAsset(context, "df/ksud-wrapper-next.sh", ksudDest, reporter);
            } else {
                ksudNextReal.delete();
                copyFile(custom, ksudDest);
            }
            reporter.report("staged CUSTOM ksud (" + custom.length() + " bytes)\n");
            return;
        }
        ksudNextReal.delete();
        if (!next) {
            // Classic flavor: the SELECTED classic profile wins (a ksud
            // downloaded by DfKsudUpdater = ksud-classic-latest); the bundled
            // universal is the fallback.
            java.io.File dynClassic = com.uniroot.app.newmethod.KsudClassicProfiles.selectedFile(context);
            if (dynClassic != null && dynClassic.isFile()) {
                copyFile(dynClassic, ksudDest);
                reporter.report("staged DYNAMIC classic ksud (" + dynClassic.getName()
                        + ", " + dynClassic.length() + " bytes)\n");
                return;
            }
            stageAsset(context, "df/ksud-new-classic", ksudDest, reporter);
            return;
        }
        // Next: profile chosen on the home page (e.g. 3.3.0 / 3.4.0 / 3.4.2), else
        // the bundled one.
        // DYNAMIC profile (downloaded+patched by DfKsudUpdater): a plain file
        // in filesDir/ksud-next — staged verbatim.
        java.io.File dyn = com.uniroot.app.newmethod.KsudNextProfiles.selectedFile(context);
        if (dyn != null && dyn.isFile()) {
            copyFile(dyn, ksudDest);
            applyNextSoftRebootMode(ksudDest, softReboot);
            reporter.report("staged DYNAMIC ksud " + dyn.getName()
                    + " (" + dyn.length() + " bytes, softReboot=" + softReboot + ")\n");
            return;
        }
        String asset = ksudNextAsset != null
                ? ksudNextAsset
                : com.uniroot.app.newmethod.KsudNextProfiles.resolveAsset(context);
        if (asset == null) asset = "df/ksud-new-next";
        if (asset.contains("3.3.0")) {
            // 3.3.0-s938x-proven requires /data/local/tmp/.ksud-stage via wrapper
            stageAsset(context, asset, new File(root, "ksud-next-real"), reporter);
            stageAsset(context, "df/ksud-wrapper-next.sh", ksudDest, reporter);
            return;
        }
        stageAsset(context, asset, ksudDest, reporter);
        applyNextSoftRebootMode(ksudDest, softReboot);
    }

    /**
     * True on the Galaxy S23 family (dm1q/dm3q/dm7q — SM-S91x/B-N/E): kernel
     * 5.15.197-android13-8-*, which the libexp DirtyFrag module (built for
     * 5.15.202-android13-5.15.202_r00) cannot load on.
     */
    public static boolean isS23Kernel() {
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/version"));
            String line = r.readLine();
            r.close();
            return line != null && line.contains("5.15.197-android13");
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Toggles the late-load -> emulated_soft_reboot transition in ksud Next 3.4.0 / 3.4.2
     * according to the user's "Auto soft reboot" switch. When softReboot is true, late-load
     * transitions directly into emulated_soft_reboot (switch_mnt_ns(1) -> stop -> on_post_fs_data
     * -> start -> on_services -> on_boot_completed) so Zygisk (Vector), LSPosed and global
     * module mounts start cleanly.
     */
    private static void applyNextSoftRebootMode(File ksudFile, boolean softReboot) {
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(ksudFile, "rw")) {
            long len = raf.length();
            // ksud Next 3.4.2 @ file offset 0x521238 (vaddr 0x522238)
            if (len > 0x52123cL) {
                raf.seek(0x521238L);
                int cur = Integer.reverseBytes(raf.readInt());
                if (cur == 0x97ffd7a4 || cur == 0x17fff6ac) {
                    int desired = softReboot ? 0x17fff6ac : 0x97ffd7a4;
                    if (cur != desired) {
                        raf.seek(0x521238L);
                        raf.writeInt(Integer.reverseBytes(desired));
                    }
                    return;
                }
            }
            // ksud Next 3.4.0 @ file offset 0x3af7c8 (vaddr 0x3b07c8)
            if (len > 0x3af7ccL) {
                raf.seek(0x3af7c8L);
                int cur = Integer.reverseBytes(raf.readInt());
                if (cur == 0x97ffd858 || cur == 0x17fff6fb) {
                    int desired = softReboot ? 0x17fff6fb : 0x97ffd858;
                    if (cur != desired) {
                        raf.seek(0x3af7c8L);
                        raf.writeInt(Integer.reverseBytes(desired));
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void copyFile(File src, File dest) throws IOException {
        File tmp = new File(dest.getPath() + ".tmp");
        try (InputStream in = new java.io.FileInputStream(src);
             OutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        }
        if (!tmp.renameTo(dest)) { tmp.delete(); throw new IOException("rename failed: " + dest); }
        dest.setExecutable(true, false);
    }

    private static void stageAsset(Context context, String asset, File dest, IReporter reporter) throws IOException {
        File tmp = new File(dest.getPath() + ".tmp");
        try (InputStream in = context.getAssets().open(asset);
             OutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        }
        if (!tmp.renameTo(dest)) { tmp.delete(); throw new IOException("rename failed: " + dest); }
        dest.setExecutable(true, false);
        reporter.report("staged " + asset + " -> " + dest.getAbsolutePath() + "\n");
    }
}
