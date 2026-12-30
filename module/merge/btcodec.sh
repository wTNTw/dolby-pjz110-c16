# Sourced only by bin/spkeq btcodec. Do not evaluate arbitrary environment values as shell.
bt_android_env() {
    local spid
    spid=$(pidof system_server | awk '{print $1}')
    case "$spid" in ''|*[!0-9]*) return 1 ;; esac
    tr '\0' '\n' < "/proc/$spid/environ" | awk -F= '
      /^(ANDROID_(ROOT|ASSETS|DATA|STORAGE|ART_ROOT|I18N_ROOT|TZDATA_ROOT)|BOOTCLASSPATH|DEX2OATBOOTCLASSPATH)=/ {
          if (NF!=2 || $2 !~ /^[A-Za-z0-9_:.+@\/-]+$/) exit 1
          if ($1=="ANDROID_ROOT") root=1
          if ($1=="BOOTCLASSPATH") boot=1
          printf "export %s; ", $0
      }
      END {if (!root || !boot) exit 1}'
}

bt_error() { echo "ERR_BTCODEC $*"; exit 1; }
bt_restore() {
    [ "$touched" = 1 ] || return 0
    [ "$(getprop "$limit")" = false ] || return 0
    "$rp" -d "$limit" >/dev/null 2>&1 && [ -z "$(getprop "$limit")" ] || return 1
    touched=0
}

bt_apply() (
    save=1
    if [ "$1" = --nosave ]; then save=0; shift; fi
    high=0
    if [ "$1" = best ]; then
        [ "$#" = 1 ] || bt_error usage
        args=best
        high=1
    else
        [ "$#" -ge 1 ] && [ "$#" -le 4 ] && is_signed_int "$1" || bt_error invalid_type
        type=$1; sr=${2:-0}; bits=${3:-0}
        case "$sr$bits" in *[!0-9]*) bt_error invalid_mask ;; esac
        args="$type $sr $bits"
        if [ "$#" = 4 ]; then
            is_signed_int "$4" || bt_error invalid_quality
            args="$args $4"
        fi
        # Omitting s1 keeps the current quality, which may itself be 900/1000k.
        case "$type:$4" in 19:32775|19:32776|19:) high=1 ;; esac
    fi

    exec 8>"$D/btcodec.lock" || bt_error lock
    flock -n 0 <&8 || bt_error busy
    dir=/dev/.spkeq_dex
    bridge=$dir/spkeq-btbridge.dex
    src=$MODDIR/spkeq-btbridge.dex
    [ -s "$src" ] && [ ! -L "$src" ] || bt_error missing_bridge
    [ ! -L "$dir" ] && mkdir -p "$dir" && chmod 0755 "$dir" || bt_error stage_dir
    if [ -L "$bridge" ] || ! cmp -s "$src" "$bridge"; then
        tmp=$(mktemp "$dir/bridge.XXXXXX") || bt_error stage_tmp
        cp "$src" "$tmp" && chmod 0444 "$tmp" && mv -f "$tmp" "$bridge" ||
            { rm -f "$tmp"; bt_error stage_bridge; }
    fi
    runtime=$(bt_android_env) || bt_error android_runtime
    rp=/data/adb/ksu/bin/resetprop
    limit=persist.bluetooth.a2dp.limit_bitrate
    touched=0
    trap 'bt_restore' EXIT
    trap 'exit 1' HUP INT TERM
    # Leave pre-existing values (even defined empty values) alone.
    if [ "$high" = 1 ] && [ -x "$rp" ] && [ -z "$(getprop "$limit")" ] &&
       ! getprop | grep -qF "[$limit]:"; then
        touched=1
        "$rp" -n "$limit" false >/dev/null 2>&1 || bt_error limit_override
    fi
    result=$(/data/adb/ksu/bin/busybox timeout -k 1 13 su 1000 -c \
        "unset LD_LIBRARY_PATH; $runtime CLASSPATH=$bridge /system/bin/app_process /system/bin SpkeqBtBridge --set-bt-codec $args" 2>&1)
    rc=$?
    bt_restore || bt_error limit_cleanup
    trap - EXIT HUP INT TERM
    line=$(printf '%s\n' "$result" | grep -E '^OK_BTCODEC type=-?[0-9]+ srMask=[0-9]+ bitsMask=[0-9]+ s1=-?[0-9]+$')
    if [ "$rc" != 0 ] || [ -z "$line" ] || [ "$(printf '%s\n' "$line" | wc -l)" != 1 ]; then
        reason=$(printf '%s\n' "$result" | grep '^ERR_BTCODEC ' | tail -1)
        echo "${reason:-ERR_BTCODEC bridge_failed rc=$rc}"
        exit 1
    fi
    if [ "$save" = 1 ]; then
        printf '%s\n' "$line" | awk -F'[ =]' '{print $3,$5,$7,$9}' > "$D/bt_save_pref.tmp" &&
            chmod 0644 "$D/bt_save_pref.tmp" && mv -f "$D/bt_save_pref.tmp" "$D/bt_save_pref.flag" ||
            bt_error save_preference
    fi
    : > "$D/bt_refresh.flag"
    (sleep 1.1; : > "$D/bt_refresh.flag") 8>&- </dev/null >/dev/null 2>&1 &
    echo "$line"
)
