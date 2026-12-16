#!/usr/bin/env bash
set -eu
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir "$tmp/bin"
touch "$tmp/hrir.sh"
sed "s|^D=\"/data/adb/spk-eq\"|D=\"$tmp\"|" module/bin/spkeq >"$tmp/bin/spkeq"
getprop() {
  case "$1" in
    init.svc.mio-dolby-spat) echo "$monitor";;
    debug.mio.dolby.ac4mc) cat "$tmp/mc";;
  esac
}
setprop() {
  [ "$1" = debug.mio.dolby.ac4mc ] || return 1
  [ "$2" != 12 ] || [ "$fail" = 0 ] || return 1
  echo "$2" >"$tmp/mc"
}
export -f getprop setprop
export tmp monitor=stopped fail=0
mc() { bash "$tmp/bin/spkeq" dolby-stack set ac4_mc "$1"; }
echo 0 >"$tmp/mc"
printf 'FIX_SPAT=1\nAC4_MC=0\n' >"$tmp/dolby_stack.conf"
if mc 1 >/dev/null; then exit 1; fi
monitor=running
fail=1
if mc 1 >/dev/null; then exit 1; fi
grep -qx AC4_MC=0 "$tmp/dolby_stack.conf"
[ "$(cat "$tmp/mc")" = 0 ]
fail=0
mc 1
grep -qx AC4_MC=1 "$tmp/dolby_stack.conf"
[ "$(cat "$tmp/mc")" = 12 ]
monitor=stopped
mc 0
grep -qx AC4_MC=0 "$tmp/dolby_stack.conf"
[ "$(cat "$tmp/mc")" = 0 ]
