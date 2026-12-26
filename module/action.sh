#!/system/bin/sh
# ==============================================================================
# KernelSU 模块卡片「执行」按钮 = 模块总开关（开 ↔ 关）
#
# 带并发锁、日志字节基线与三项状态核对（off 文件 + 进程存活 + 新日志）
# 完整参数/预设/实时频响曲线请在 KernelSU 模块页点击「打开」进入 WebUI。
# ==============================================================================
D=/data/adb/spk-eq
MODDIR=${0%/*}
OFF=$D/off
LOG=$D/service.log
LOCK=$D/.action.lock

mkdir -p "$D"

# ---- 原子并发锁（兼容无小数 -mmin 的 busybox/toybox，避免过期锁自锁） ----
if ! mkdir "$LOCK" 2>/dev/null; then
  stale=0
  if [ -d "$LOCK" ]; then
    now_s=$(date +%s 2>/dev/null || echo 0)
    mt_s=$(stat -c %Y "$LOCK" 2>/dev/null || echo 0)
    if [ "$now_s" -gt 0 ] && [ "$mt_s" -gt 0 ] && [ $((now_s - mt_s)) -gt 30 ]; then
      stale=1
    fi
  fi
  if [ "$stale" -eq 1 ]; then
    rm -rf "$LOCK"
    if ! mkdir "$LOCK" 2>/dev/null; then
      echo "! 上一次操作还没结束，请稍等 1 秒再点"
      exit 1
    fi
  else
    echo "! 上一次操作还没结束，请稍等 1 秒再点"
    exit 1
  fi
fi
trap 'rm -rf "$LOCK"' EXIT INT TERM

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

ensure_running() {
  [ "$(getprop debug.mio.dolby.ready)" = 1 ] && [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || return 1
  [ -n "$(eq_pids)" ] && return 0
  echo "  (服务未运行，正在拉起 v4.1 引擎)"
  cd "$D" 2>/dev/null || return 1
  nohup sh -c "CLASSPATH=$MODDIR/spk-eq.dex exec app_process /system/bin DynEqService" \
    > /data/local/tmp/spkeq.out 2>&1 < /dev/null &
  sleep 3
  [ -n "$(eq_pids)" ]
}

log_after() {
  [ -f "$LOG" ] || { echo ""; return; }
  cur_sz=$(wc -c < "$LOG" 2>/dev/null || echo 0)
  cur_sz=$((cur_sz + 0))
  if [ "$cur_sz" -lt "$1" ]; then
    tail -n 20 "$LOG" 2>/dev/null
  else
    tail -c +"$(( $1 + 1 ))" "$LOG" 2>/dev/null
  fi
}

STATUS="$D/status.json"

status_master_off() {
  sed -n 's/^[[:space:]]*"masterOff":[[:space:]]*\([a-z]*\).*/\1/p' "$STATUS" 2>/dev/null | head -n 1
}

status_reason() {
  sed -n 's/^[[:space:]]*"reason":[[:space:]]*"\([^"]*\)".*/\1/p' "$STATUS" 2>/dev/null | head -n 1
}

status_updated() {
  sed -n 's/^[[:space:]]*"updatedAt":[[:space:]]*\([0-9]*\).*/\1/p' "$STATUS" 2>/dev/null | head -n 1
}

wait_state() {
  base=$1
  want=$2
  base_ts=$3
  want_off="false"
  [ "$want" = "off" ] && want_off="true"
  i=0
  while [ $i -lt 8 ]; do
    sleep 1
    cur_off=$(status_master_off)
    cur_ts=$(status_updated)
    if [ "$cur_off" = "$want_off" ] && [ -n "$cur_ts" ] && [ "$cur_ts" != "$base_ts" ]; then
      return 0
    fi
    hit=$(log_after "$base" | grep -E "APPLY|UPDATE|BYPASS" | tail -1)
    [ -n "$hit" ] && return 0
    i=$((i+1))
  done
  echo "  (8 秒内未等到服务响应，可能服务已卡死)"
  return 1
}

ensure_running || { echo "! 服务启动失败"; cat /data/local/tmp/spkeq.out 2>/dev/null; exit 1; }
BASE=$(wc -c < "$LOG" 2>/dev/null || echo 0)
BASE=$((BASE + 0))
BASE_TS=$(status_updated)

if [ -f "$OFF" ]; then
  WANT=on
  echo "--- 模块当前【关闭】 → 正在开启 ---"
  rm -f "$OFF"
else
  WANT=off
  echo "--- 模块当前【开启】 → 正在关闭 ---"
  : > "$OFF"
fi

wait_state "$BASE" "$WANT" "$BASE_TS"
LAST=$(tail -1 "$LOG" 2>/dev/null)
NEW=$(log_after "$BASE" | grep -E "APPLY|UPDATE|BYPASS" | tail -1)
[ -n "$NEW" ] && echo "  $NEW"
CUR_OFF=$(status_master_off)
CUR_REASON=$(status_reason)

# ---- 三项最终状态核对 ----
OK=1
if [ "$WANT" = "on" ]; then
  [ -f "$OFF" ] && OK=0
else
  [ -f "$OFF" ] || OK=0
fi
[ -n "$(eq_pids)" ] || OK=0

if [ "$WANT" = "on" ]; then
  if [ "$CUR_OFF" = "false" ] && [ "$CUR_REASON" != "MASTER_OFF" ]; then
    case "$CUR_REASON" in
      ROUTE_OFF|MUSIC_DIRECT)
        echo "  提示：当前输出不是内置扬声器（$CUR_REASON），外放精校保持旁路（切回扬声器自动恢复）";;
    esac
  elif [ -z "$NEW" ]; then
    OK=0
  else
    case "$NEW" in
      *BYPASS*)
        case "$NEW" in
          *"总开关"*) OK=0;;
          *"非扬声器"*) echo "  提示：当前输出不是内置扬声器，已保持旁路（拔掉耳机自动恢复）";;
        esac;;
    esac
  fi
else
  if [ "$CUR_OFF" = "true" ]; then
    :
  else
    case "$NEW" in
      *BYPASS*) :;;
      *) OK=0;;
    esac
  fi
fi

echo
if [ "$WANT" = "on" ]; then
  if [ $OK -eq 1 ]; then
    case "$CUR_REASON" in
      ROUTE_OFF|MUSIC_DIRECT)
        echo "✓ 模块已开启（当前耳机/外接输出，外放精校待机）";;
      *)
        echo "✓ 模块已开启（v4.1 音效引擎生效中）";;
    esac
  else
    echo "✗ 开启失败，模块仍是关闭状态"
    echo "  最后一行日志：$LAST"
  fi
else
  if [ $OK -eq 1 ]; then
    echo "✓ 模块已关闭（音效全部旁路，恢复原厂听感）"
  else
    echo "✗ 关闭失败，模块仍在生效"
    echo "  最后一行日志：$LAST"
  fi
  echo "再点一次「执行」即可重新开启"
fi

echo
echo "提示：在 KernelSU 模块页点击「打开」可使用图形化调音 WebUI"
if [ -f "$D/engine.conf" ]; then
  echo "当前引擎配置："
  grep -v '^[[:space:]]*#' "$D/engine.conf" | grep -v '^[[:space:]]*$' | tr '\n' ' '
  echo
fi
exit 0
