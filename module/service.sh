#!/system/bin/sh
# ==============================================================================
# 开机自启：一加13 全场景杜比 + 扬声器精校 v4.1
#   1. 立即设置 AC-4 / HRIR 实时参数；
#   2. 等待 boot_completed 后拉起 DynEqService 守护服务；
#   3. 后台执行杜比解码器与 HAL 稳定性校验、空间音频联动与游戏杜比自检。
# ==============================================================================
M="${0%/*}"
. "$M/common.sh"
R="$M/.runtime"
D=/data/adb/spk-eq
LOG=$D/boot.log
mkdir -p "$R" "$D"

log() { echo "$(date '+%m-%d %H:%M:%S')  $*" >> "$LOG"; }

eq_pids() {
  grep -la 'DynEqService' /proc/[0-9]*/cmdline 2>/dev/null \
    | while read -r f; do
        [ -r "$f" ] || continue
        argv0=$( (tr '\0' '\n' < "$f") 2>/dev/null | sed -n '1p')
        case "$argv0" in
          app_process|app_process32|app_process64|*/app_process|*/app_process32|*/app_process64) ;;
          *) continue ;;
        esac
        (tr '\0' ' ' < "$f") 2>/dev/null | grep -Eq ' --(post-notif|cancel-notif|dump-apps|set-bt-codec)([[:space:]]|$)' && continue
        p=${f#/proc/}; echo "${p%/cmdline}"
      done
}

if [ -f "$LOG" ] && [ "$(wc -c < "$LOG" 2>/dev/null || echo 0)" -gt 32768 ]; then
  tail -n 120 "$LOG" > "$LOG.tmp" && mv -f "$LOG.tmp" "$LOG"
fi

log "=== 一加13 全场景杜比 + 扬声器精校 v4.1 启动 ==="

P=$(preinit_dir)

# 1. AC-4 与 HRIR 规则（重启清空，每次开机恢复）
if [ -n "$P" ] && is_active && [ ! -e "$P/blocked" ] && [ ! -e "$M/disable" ] && [ ! -e "$M/remove" ]; then
  # Prepare IMS and tuning even if MC will only be enabled after boot.
  mc=0
  if [ "$(conf AC4_MC)" != 0 ] && [ "$(conf FIX_SPAT)" != 0 ]; then mc=12; fi
  ims=0
  if [ "$(conf AC4_IMS)" = 1 ]; then ims=1; fi
  t=$(conf_tune AC4_TUNE)
  [ -n "$t" ] || t=2
  setprop debug.mio.dolby.ac4ims "$ims" &&
    setprop debug.mio.dolby.ac4tune "$t" &&
    setprop debug.mio.dolby.ac4mc "$mc" &&
    log "AC4 props applied (mc=$mc ims=$ims tune=$t)" || log "AC4 property update failed"
  hrir_res=$(/system/bin/sh "$M/hrir.sh" 2>&1 | tail -n 1)
  log "HRIR: $hrir_res"
fi

# 2. 等待开机完成
i=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ $i -lt 120 ]; do
  sleep 1; i=$((i+1))
done
log "boot_completed 就绪（${i}s）"

# 未通过本次开机的检查时不能启动调音服务或触碰功放。
[ -n "$P" ] || { log "NO_PREINIT"; exit 0; }

if [ "$(getprop sys.boot_completed)" != 1 ]; then
  echo 'BOOT_NOT_COMPLETED'; note '开机没有完成'; exit 0
fi
if ! is_active || [ "$(getprop debug.mio.dolby.ready)" != 1 ] || [ -e "$P/blocked" ]; then
  why=$(cat "$P/skip" 2>/dev/null)
  set_status "未生效：${why:-没有运行早期检查}"
  echo "INACTIVE $why"
  note "本次开机杜比未生效：${why:-没有运行早期检查}"
  /system/bin/sh "$M/oplus-center.sh" restore
  exit 0
fi
[ ! -e "$M/disable" ] && [ ! -e "$M/remove" ] || exit 0

# 3. 清理旧实例并拉起 DynEqService（扬声器精校 + 杜比统一控制守护进程）
for round in 1 2 3; do
  pids=$(eq_pids)
  [ -z "$pids" ] && break
  for p in $pids; do
    kill -9 "$p" 2>/dev/null && log "清理旧实例 pid=$p"
  done
  sleep 1
done

cd "$D" || { log "ERROR: 无法进入 $D"; exit 1; }
nohup sh -c "CLASSPATH=$M/spk-eq.dex exec app_process /system/bin DynEqService" \
  > /data/local/tmp/spkeq.out 2>&1 < /dev/null &
log "DynEqService 已拉起 pid=$!"

sleep 3
if [ -n "$(eq_pids)" ]; then
  log "DynEqService 存活 OK (pid=$(eq_pids | tr '\n' ' '))"
else
  log "ERROR: DynEqService 未启动"
  cat /data/local/tmp/spkeq.out >> "$LOG" 2>/dev/null
fi

# 4. 杜比全栈开机稳定性校验（完全兼容 early/gate 熔断机制）
exec > "$R/service.log" 2>&1

set -- $(cat "$P/boot_try" 2>/dev/null)
echo "completed ${2:-1}" > "$P/boot_try.tmp" && mv -f "$P/boot_try.tmp" "$P/boot_try" && sync
set_status '已开机，正在检查稳定性'

tab=$(printf '\t')
sha() { set -- $(sha256sum "$1" 2>/dev/null); echo "$1"; }
. "$M/audio-health.sh"
# spkeq-reboot-guard v1: only a NEW shutdown signal can interrupt this window.
spk_since=$(date +%s)
spk_old_request=$(getprop sys.shutdown.requested)
spk_shutdown_started() {
  local req now f stamp
  case "$(getprop sys.powerctl)" in reboot|reboot,*|shutdown|shutdown,*) return 0 ;; esac
  req=$(getprop sys.shutdown.requested)
  if [ "$req" != "$spk_old_request" ]; then
    case "$req" in 0*|1*) return 0 ;; esac
  fi
  now=$(date +%s)
  case "$spk_since$now" in *[!0-9]*) return 1 ;; esac
  [ -n "$spk_since" ] && [ -n "$now" ] || return 1
  for f in /data/system/shutdown-checkpoints/checkpoints-*; do
    [ -f "$f" ] && [ ! -L "$f" ] || continue
    stamp=${f##*-}
    case "$stamp" in ''|*[!0-9]*) continue ;; esac
    [ "${#stamp}" = 13 ] || continue
    stamp=${stamp%???}
    [ "$stamp" -ge "$spk_since" ] && [ "$stamp" -le "$now" ] && [ $((now-stamp)) -le 30 ] || continue
    grep -q '^com.android.server.power.ShutdownThread.shutdownInner' "$f" 2>/dev/null && return 0
  done
  return 1
}
bad=
if [ -z "$(eq_pids)" ]; then
  bad='DynEqService 未运行'
elif ! audio_stable; then
  bad='开机稳定性观察期间音频进程退出或重启'
elif [ -z "$(eq_pids)" ]; then
  bad='DynEqService 在稳定性观察期间退出'
elif audio_crashed; then
  bad='本次开机有音频进程崩溃记录'
elif [ -e "$P/blocked" ]; then
  echo "BLOCKED $(cat "$P/blocked")"
  exit 1
fi
if [ -z "$bad" ]; then
  manifests=0
  while IFS="$tab" read -r source target stock ours label; do
    [ "$(sha "$target")" = "$ours" ] || { bad="系统清单没有保持替换：$target"; break; }
    manifests=$((manifests+1))
  done < "$P/vintf.tsv"
  [ -n "$bad" ] || [ "$manifests" = 2 ] || bad='双清单记录不完整'
fi

# Interrupted is neither STABLE nor a failed boot. Keep boot_try and crash protection.
case "$bad" in
  '开机稳定性观察期间音频进程退出或重启'|'DynEqService 未运行'|'DynEqService 在稳定性观察期间退出')
    if [ ! -e "$P/blocked" ] && spk_shutdown_started && ! audio_crashed; then
      echo "INTERRUPTED shutdown during stability check: $bad"
      log "稳定性检查被系统关机或重启中断，下次开机复查：$bad"
      exit 0
    fi
    ;;
esac

setprop ctl.start mio-dolby-crash
setprop ctl.start mio-dolby-log

if [ -n "$bad" ]; then
  echo "$bad" > "$P/blocked"
  sync
  set_status "不稳定，下次开机停用：$bad"
  echo "UNSTABLE $bad"
  note "开机检查未通过：$bad"
  exit 0
fi

if [ "$(conf FIX_SPAT)" != 0 ]; then
  setprop ctl.start mio-dolby-spat
fi
rm -f "$P/boot_try" "$P/rebooted"
sync
set_status '已生效'
echo 'STABLE'

[ ! -e "$M/disable" ] && [ ! -e "$M/remove" ] && [ ! -e "$M/update" ] || exit 0
if [ "$(conf FREEZE_OPLUS)" = 1 ]; then
  /system/bin/sh "$M/oplus-center.sh" disable
else
  /system/bin/sh "$M/oplus-center.sh" restore
fi
if [ "$(conf_tune ATMOS_GAME)" != 0 ]; then
  if dumpsys -t 3 audio 2>/dev/null | grep -Eq 'mode=(IN_CALL|IN_COMMUNICATION|RINGTONE)'; then
    echo "ATMOSCHECK_SKIP_IN_CALL"
  else
    /system/bin/sh "$M/atmoscheck.sh" | tail -n 1
  fi
fi
