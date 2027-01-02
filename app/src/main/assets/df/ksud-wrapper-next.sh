#!/system/bin/sh
# NEW METHOD (fast) — KernelSU Next wrapper, exec'd by the DirtyFrag chain as
# "logcat" (root, vendor_modprobe ctx). The S938X Next ksud requires
# /data/local/tmp/.ksud-stage (hardcoded staging source, rename to /data/adb)
# which nothing creates in the DF chain — this wrapper prepares it from the
# app's persistent copy and runs a plain `late-load`. It first tries to execute
# the stage directly; only if DEFEX rejects execution from /data does it
# bind-mount the stage over /system/bin/atrace (REAL file, never a toybox
# symlink).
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
# the real ksud under /data/local/tmp.
if ! /system/bin/umount -l /system/bin/atrace; then
    /system/bin/rmdir "$ONCE" 2>/dev/null
    exit 1
fi
if ! /system/bin/cp -f "$REAL" /data/local/tmp/.ksud-stage; then
    /system/bin/rmdir "$ONCE" 2>/dev/null
    exit 1
fi
if ! /system/bin/chmod 755 /data/local/tmp/.ksud-stage; then
    /system/bin/rmdir "$ONCE" 2>/dev/null
    exit 1
fi
# Preferred path: execute the staged ksud directly. Avoids the shared atrace bind and its concurrent unmount
# race on devices where DEFEX permits execution from /data.
/data/local/tmp/.ksud-stage late-load
rc=$?
# DEFEX rejects a /data exec with EACCES (shell status 126/127) or SIGKILL (137). Only then fall back to the
# atrace bind; a normal ksud error must not run late-load a second time. The fallback still shares atrace with
# concurrent logcat calls, but the marker prevents an endless mount loop.
case "$rc" in
    126|127|137)
        if ! /system/bin/mount -o bind /data/local/tmp/.ksud-stage /system/bin/atrace; then
            /system/bin/rmdir "$ONCE" 2>/dev/null
            exit 1
        fi
        /system/bin/atrace late-load
        rc=$?
        ;;
esac
if [ "$rc" -ne 0 ]; then
    /system/bin/umount -l /system/bin/atrace
    /system/bin/rmdir "$ONCE" 2>/dev/null
fi
exit "$rc"
