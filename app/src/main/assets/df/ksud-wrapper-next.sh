#!/system/bin/sh
# NEW METHOD (fast) — KernelSU Next wrapper, exec'd by the DirtyFrag chain as
# "logcat" (root, vendor_modprobe ctx). The S938X Next ksud requires
# /data/local/tmp/.ksud-stage (hardcoded staging source, rename to /data/adb)
# which nothing creates in the DF chain — this wrapper prepares it from the
# app's persistent copy, bind-mounts the stage over /system/bin/atrace (REAL
# file, never a toybox symlink) and execs a plain `late-load`.
# Absolute paths only: no usable PATH in the modprobe context.
# One run per boot, see ksud-once-next.sh.
ONCE=/dev/dfll
REAL=/data/data/com.example.universalsystemporter/ksud-next-real
if [ -d "$ONCE" ]; then
    /system/bin/umount -l /system/bin/atrace
    exit 0
fi
[ -f "$REAL" ] || exit 1
# mkdir is the gate, as in ksud-once-next.sh: one of several logcat calls that reach this point together
# creates the marker and owns the one late-load, every other call returns at once. Every exit after a
# successful mkdir removes the marker so a failed run can be retried on the next logcat.
if ! /system/bin/mkdir "$ONCE" 2>/dev/null; then
    /system/bin/umount -l /system/bin/atrace
    exit 0
fi
# Take this file off atrace first so atrace is in a known state and the mount stack does not grow, then stage
# the real ksud under /data/local/tmp and mount that over atrace.
if ! /system/bin/umount -l /system/bin/atrace; then
    /system/bin/rmdir "$ONCE" 2>/dev/null
    exit 1
fi
if ! /system/bin/cp -f "$REAL" /data/local/tmp/.ksud-stage; then
    /system/bin/rmdir "$ONCE" 2>/dev/null
    exit 1
fi
/system/bin/chmod 755 /data/local/tmp/.ksud-stage
if ! /system/bin/mount -o bind /data/local/tmp/.ksud-stage /system/bin/atrace; then
    /system/bin/rmdir "$ONCE" 2>/dev/null
    exit 1
fi
/system/bin/atrace late-load
rc=$?
if [ "$rc" -ne 0 ]; then
    /system/bin/umount -l /system/bin/atrace
    /system/bin/rmdir "$ONCE" 2>/dev/null
fi
exit "$rc"
