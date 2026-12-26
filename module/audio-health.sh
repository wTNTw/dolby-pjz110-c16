#!/system/bin/sh
# Observe the current boot after sys.boot_completed. A service start timestamp
# alone cannot distinguish a framework restart during boot from a crash.
audio_snapshot() {
    local svc pid ticks
    for svc in hwservicemanager vendor.audio-hal-aidl audioserver mio-dolby-codec mio-dolby-hidl mio-dolby-dms; do
        pid=$(getprop "init.svc_debug_pid.$svc")
        case "$pid" in ''|*[!0-9]*) return 1 ;; esac
        [ "$(getprop "init.svc.$svc")" = running ] || return 1
        ticks=$(sed 's/.*) //' "/proc/$pid/stat" | cut -d' ' -f20)
        case "$ticks" in ''|*[!0-9]*) return 1 ;; esac
        echo "$svc $pid $ticks"
    done
}

audio_stable() {
    local initial current i
    initial=$(audio_snapshot) || return 1
    i=0
    while [ "$i" -lt 16 ]; do
        sleep 5
        current=$(audio_snapshot) || return 1
        [ "$current" = "$initial" ] || return 1
        i=$((i+1))
    done
}

audio_crashed() {
    # Only retain matching process names, never application crash reports.
    logcat -b crash -d -v brief 2>/dev/null | grep -Eq 'Cmdline: .*/(audiohalservice\.qti|audioserver|dolbycodecservice|vendor\.dolby\.dms\.service|vendor\.dolby\.hardware\.dms@2\.0-service)([[:space:]]|$)'
}
