#!/system/bin/sh
# Run each feature in its own process before the Dolby gate. Never edit a system file.
umask 077
M=${0%/*}
M=${M%/*}
BB=/data/adb/ksu/bin/busybox
RP=/data/adb/ksu/bin/resetprop
CONF=/data/adb/spk-eq/compat.conf
JNI=/system/lib64/libbluetooth_jni.so
APK=/system/app/Bluetooth/Bluetooth.apk
XML=/system_ext/etc/Multimedia_Daemon_List.xml
ORIGINAL=a59613591cfde4c900b1c9486e8ae81a4780c939d91d5b2319ce9ca45853ea69
PATCHED=fcdab0d396666b606c42b59fb23a4e77f7145c91c69124a685c86d6ca881c99e

skip() { echo "SKIP $*"; exit 0; }
fail() { echo "FAIL $*"; exit 1; }
digest() { local s; s=$(sha256sum "$1") || return 1; echo "${s%% *}"; }
flag() {
    # No shell evaluation. Missing, malformed or duplicate settings disable that feature.
    [ "$(sed -n "s/^$1=//p" "$CONF")" = 1 ]
}
legacy_enabled() {
    local old=/data/adb/modules/$1
    [ -d "$old" ] && [ ! -e "$old/disable" ]
}
set_true() {
    [ "$(getprop "$1")" = true ] && return 0
    "$RP" -n "$1" true && [ "$(getprop "$1")" = true ] || fail "property $1"
}
lhdc() {
    legacy_enabled op13_lhdc_unlock && skip 'legacy LHDC enabled'
    flag unlock_lhdc_v3 || flag unlock_lhdc_v5 || skip 'disabled'
    [ -x "$RP" ] || skip 'resetprop unavailable'
    [ "$(digest "$JNI")" = 5ea5e3c8a11a44246a2663cc08f43294a7e2e4e13d1a403e4e456f64bce3771d ] &&
    [ "$(digest "$APK")" = 9160d6b1242b31fe026a51a05564bc1141816ea12287f0625342951b4329a849 ] ||
        skip 'stock Bluetooth JNI/APK mismatch'
    set_true vendor.bluetooth.lhdc_codec.supported
    set_true persist.bluetooth.a2dp.lhdc
    mode=v3
    if flag unlock_lhdc_v5; then
        set_true persist.bluetooth.a2dp.lhdcv5
        set_true persist.vendor.bluetooth.3rd.lhdcv5.support
        mode=v5
    fi
    # .runtime may be copied on upgrade. Only attest to this boot, after all readbacks.
    boot=$(cat /proc/sys/kernel/random/boot_id) || fail 'boot id unavailable'
    echo "OK LHDC safe (stock JNI) boot=$boot mode=$mode"
}

salt() {
    legacy_enabled SaltMusicEnhance && skip 'legacy Salt enabled'
    flag salt_whitelist || skip 'disabled'
    # Operate in init's mount namespace, not in a private shell namespace.
    if [ "$(readlink /proc/self/ns/mnt)" != "$(readlink /proc/1/ns/mnt)" ]; then
        [ "$2" != entered ] || skip 'init namespace unavailable'
        exec "$BB" nsenter -t 1 -m /system/bin/sh "$0" salt entered
    fi
    awk -v t="$XML" '$5==t || $5=="/system" t {taken=1} END {exit taken}' /proc/self/mountinfo ||
        skip 'target already mounted or mountinfo unavailable'
    [ -f "$XML" ] && [ ! -L "$XML" ] && [ "$(digest "$XML")" = "$ORIGINAL" ] ||
        skip 'stock multimedia XML mismatch'
    label=u:object_r:system_file:s0
    [ "$(stat -c %C "$XML")" = "$label" ] || skip 'unexpected XML label'
    out="$M/.runtime/Multimedia_Daemon_List.patched.xml"
    tmp=$(mktemp "$out.XXXXXX") || fail 'mktemp'
    trap 'rm -f "$tmp"' EXIT
    awk -f "$M/merge/salt.awk" "$XML" > "$tmp" &&
        [ "$(digest "$tmp")" = "$PATCHED" ] || fail 'Salt output rejected'
    chown 0:0 "$tmp" && chmod 0644 "$tmp" && chcon "$label" "$tmp" &&
        [ "$(stat -c %C "$tmp")" = "$label" ] && mv -f "$tmp" "$out" || fail 'stage XML'
    [ "$(digest "$XML")" = "$ORIGINAL" ] || skip 'target changed while staging'
    mount -o bind "$out" "$XML" || fail 'bind'
    id=$(stat -Lc %d:%i "$out")
    if [ -n "$id" ] && [ "$(stat -Lc %d:%i "$XML")" = "$id" ] &&
        [ "$(digest "$XML")" = "$PATCHED" ]; then
        echo 'OK SaltPlayer com.salt.music sections=9'
    else
        # Only detach our own bind. Never unmount someone else's overlay.
        [ -n "$id" ] && [ "$(stat -Lc %d:%i "$XML")" = "$id" ] && umount "$XML"
        fail 'bind verification'
    fi
}

[ ! -e "$M/disable" ] && [ ! -e "$M/remove" ] || skip 'host disabled'
[ "$(getprop ro.product.model)" = PJZ110 ] &&
[ "$(getprop ro.build.version.sdk)" = 36 ] &&
[ "$(getprop ro.build.display.id)" = 'PJZ110_16.0.10.501(CN01)' ] &&
[ "$(getprop ro.build.fingerprint)" = 'OnePlus/PJZ110/OP5D0DL1:16/BP2A.250605.015/V.3205195-ced00f-d0523d:user/release-keys' ] ||
    skip 'firmware mismatch'
[ -f "$CONF" ] && [ ! -L "$CONF" ] || skip 'compat.conf missing'
case "$1" in
    lhdc) lhdc ;;
    salt) salt "$@" ;;
    *) fail 'unknown compatibility task' ;;
esac
