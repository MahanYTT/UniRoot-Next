#!/system/bin/sh
# KernelSU Next launcher for every ksud that needs no staging directory. The engine bind-mounts this file
# over /system/bin/atrace and runs it. It first tries to execute the real ksud directly and only falls back
# to mounting it over /system/bin/atrace when DEFEX rejects execution from /data.
# Absolute paths only: no usable PATH in the modprobe context.
# Until the post-root cleanup, /system/bin/logcat still holds the launcher of the engine. Any root process
# that runs logcat in that time starts this file again, LSPosed for example, when its daemon fails to start and
# saves a crash log. Without the marker late-load then repeats without end, and every round stacks another bind
# mount on /system/bin/atrace until init stalls. /dev is empty after a real restart, so the marker limits
# late-load to one run per boot. A failed run removes it and its own mount again.
ONCE=/dev/dfll
REAL=/data/data/com.example.universalsystemporter/ksud-next-real
# Already ran (or running) this boot: drop the launcher's fresh atrace mount and leave.
if [ -d "$ONCE" ]; then
    /system/bin/umount -l /system/bin/atrace
    exit 0
fi
[ -f "$REAL" ] || exit 1
# mkdir is the gate. It is a single atomic step, so exactly one of several logcat calls that reach this point
# together creates the marker and owns the one late-load. Every other call fails with EEXIST and returns like
# the check above. This closes the window left by a separate test and mkdir, in which two calls could both
# enter the section below and unmount and remount each other's atrace bind.
if ! /system/bin/mkdir "$ONCE" 2>/dev/null; then
    /system/bin/umount -l /system/bin/atrace
    exit 0
fi
# This file is itself mounted over atrace. Take it off first so atrace is in a known state and the mount stack
# does not grow. Every exit after this point removes the marker so the run can be retried on the next logcat.
if ! /system/bin/umount -l /system/bin/atrace; then
    /system/bin/rmdir "$ONCE" 2>/dev/null
    exit 1
fi
# Preferred path: execute the real ksud directly. This avoids the shared atrace bind and its concurrent
# unmount race on devices where DEFEX permits execution from /data.
"$REAL" "$@"
rc=$?
# DEFEX rejects a /data exec with EACCES (shell status 126/127) or SIGKILL (137). Only then fall back to the
# atrace bind; a normal ksud error must not run late-load a second time. The fallback still shares atrace with
# concurrent logcat calls, but the marker prevents an endless mount loop.
case "$rc" in
    126|127|137)
        if ! /system/bin/mount -o bind "$REAL" /system/bin/atrace; then
            /system/bin/rmdir "$ONCE" 2>/dev/null
            exit 1
        fi
        /system/bin/atrace "$@"
        rc=$?
        ;;
esac
if [ "$rc" -ne 0 ]; then
    /system/bin/umount -l /system/bin/atrace
    /system/bin/rmdir "$ONCE" 2>/dev/null
fi
exit "$rc"
