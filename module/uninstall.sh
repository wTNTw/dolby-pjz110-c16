#!/system/bin/sh
# 卸载：停止常驻进程、恢复原厂 PA 寄存器、恢复音效中心、清理早期 preinit 目录与配置
M="${0%/*}"
[ -f "$M/common.sh" ] && . "$M/common.sh"
ID="${ID:-spk_eq_master}"
BB="${BB:-/data/adb/ksu/bin/busybox}"
R="$M/.runtime"
CENTER=com.oplus.audio.effectcenter

eq_pids() {
  grep -la 'DynEqService' /proc/[0-9]*/cmdline 2>/dev/null \
    | while read -r f; do
        [ -r "$f" ] || continue
        argv0=$( (tr '\0' '\n' < "$f") 2>/dev/null | sed -n '1p')
        case "$argv0" in
          app_process|app_process32|app_process64|*/app_process|*/app_process32|*/app_process64) ;;
          *) continue ;;
        esac
        p=${f#/proc/}; echo "${p%/cmdline}"
      done
}

for p in $(eq_pids); do
  kill "$p" 2>/dev/null
done
sleep 1
for p in $(eq_pids); do
  kill -9 "$p" 2>/dev/null
done

restore_reg05() {
  rw="$1"; att="$2"
  [ -w "$rw" ] || return 0
  echo "0x05" > "$rw" 2>/dev/null
  cur=$(cat "$rw" 2>/dev/null | sed -n 's/.*=0x\([0-9a-fA-F]*\).*/\1/p' | head -n 1)
  [ -n "$cur" ] || return 0
  hi=$(( (0x$cur) & 0xFC00 ))
  val=$(( hi | att ))
  printf '0x05 0x%04x\n' "$val" > "$rw" 2>/dev/null
}
# No register access on installations that never enabled PA boost.
if [ -f /data/adb/spk-eq/pa_written ]; then
  B=/sys/devices/platform/soc/9c0000.qcom,qupv3_i2c_geni_se/990000.i2c/i2c-4
  restore_reg05 "$B/4-0034/rw" 64
  restore_reg05 "$B/4-0035/rw" 48
fi

if [ "$(cat "$R/audioeffectcenter-disabled-by-module" 2>/dev/null)" = "$CENTER" ]; then
  (
    n=0
    while [ "$(getprop sys.boot_completed)" != 1 ] && [ "$n" -lt 120 ]; do n=$((n+1)); sleep 2; done
    sleep 10
    for try in 1 2 3 4 5; do
      "$BB" timeout -s TERM -k 2 10 pm enable --user 0 "$CENTER" >/dev/null 2>&1
      "$BB" timeout -s TERM -k 2 10 pm list packages -e --user 0 "$CENTER" 2>/dev/null | grep -qF "$CENTER" && break
      sleep 5
    done
  ) </dev/null >/dev/null 2>&1 &
fi

# 手动在运行中执行卸载时，尽力停止杜比守护并撤除运行时 NoMount 规则
for svc in mio-dolby-spat mio-dolby-log mio-dolby-codec mio-dolby-dms mio-dolby-hidl; do
  setprop ctl.stop "$svc" >/dev/null 2>&1 || true
done
if [ -n "$NM_DIR" ] && [ -x "$NM_DIR/bin/nm" ]; then
  "$BB" timeout 3 "$NM_DIR/bin/nm" rule list | while read -r target arrow real scope; do
    [ "$arrow" = '->' ] || continue
    case "$real" in "$M"/*) ;; *) continue ;; esac
    case "$scope" in
      '[UID: 0-9999]') "$BB" timeout 3 "$NM_DIR/bin/nm" rule del --uid-range 0-9999 "$target" ;;
      '') "$BB" timeout 3 "$NM_DIR/bin/nm" rule del "$target" ;;
    esac
  done
fi

# 卸载前先解除 early-init 挂载的两个 VINTF 清单，避免删掉 gate.sh 后系统等待杜比解码服务卡机
for t in /system_ext/etc/vintf/manifest.xml /vendor/etc/vintf/manifest/android.hardware.drm-service.clearkey.xml; do
  umount "$t" 2>/dev/null || umount -l "$t" 2>/dev/null || true
done

for p in /metadata/vold/ksu/$ID /metadata/watchdog/ksu/$ID /metadata/ksu/$ID; do
  if [ -d "$p" ] && [ ! -L "$p" ] && [ "$(readlink -f "$p")" = "$p" ]; then rm -rf "$p"; fi
done
/data/adb/ksud initrc refresh >/dev/null 2>&1 || true

rm -rf /data/adb/spk-eq /dev/.spkeq_dex
rm -f /data/vendor/audio/spkeq_params.bin /data/vendor/audio/spkeq_params.bin.tmp*
rm -f /data/local/tmp/spkeq.out /data/local/tmp/op13_spkeq_bt.dex /dev/op13_spkeq_notif.dex
