#!/system/bin/sh
# PJZ110 16.0.10.501: patch a private copy of OpenSL ES before zygote starts.
# Mode 3 uses the GameExtImpl adapter, never a replacement AudioFlinger.
M=${0%/*}
. "$M/common.sh"
. "$M/atmosgame/stock.conf" || exit 1
L=/system/lib64/libwilhelm.so
GX=/system_ext/lib64/libgameextimpl.so
EXT="$M/atmosgame/libgameextimpl.so"
LABEL=u:object_r:system_lib_file:s0
v=$(conf_tune ATMOS_GAME)
[ -n "$v" ] || v=3
sha() { sha256sum "$1" 2>/dev/null | cut -d ' ' -f1; }
fail() { echo "ATMOS_GAME $v fail $*"; exit 1; }
nm() { "$BB" timeout 3 "$NM_DIR/bin/nm" rule "$@"; }

case "$1" in
    status|verify)
        now=0
        case "$(sha "$L")" in
            "$OUT_SHA1") now=1 ;;
            "$OUT_SHA2") now=2 ;;
            "$OUT_SHA3") [ "$(sha "$GX")" != "$GX_SHA" ] || now=3 ;;
        esac
        echo "atmosgame $v $now"
        exit 0 ;;
    '') ;;
    *) exit 2 ;;
esac
[ "$v" != 0 ] || { echo 'ATMOS_GAME 0 ok'; exit 0; }
[ "$(sha "$L")" = "$STOCK_SHA" ] || fail 'OpenSL ES 原厂校验失败'
rules=$(nm list) || fail '无法查询 NoMount 规则'
if echo "$rules" | grep -qF "$L -> "; then fail 'OpenSL ES 已被占用'; fi
case "$v" in
    1) want=$OUT_SHA1 ;;
    2) want=$OUT_SHA2 ;;
    3) want=$OUT_SHA3
       [ ! -e "$GX" ] && [ "$(sha "$EXT")" = "$GX_SHA" ] || fail '游戏扩展不匹配'
       if echo "$rules" | grep -qF "$GX -> "; then fail '游戏扩展已被占用'; fi ;;
    *) fail '游戏档位无效' ;;
esac
out="$M/atmosgame/libwilhelm$v.so"
if [ "$(sha "$out")" != "$want" ]; then
    temp="$out.tmp"
    trap 'rm -f "$temp"' EXIT
    rm -f "$temp"
    cp "$L" "$temp" || fail '复制失败'
    while read -r offset length bytes; do
        printf "$bytes" | "$BB" dd of="$temp" bs=1 seek="$offset" count="$length" conv=notrunc 2>/dev/null || fail 'OpenSL ES 写入失败'
    done < "$M/atmosgame/mode$v.tsv"
    [ "$(sha "$temp")" = "$want" ] && mv -f "$temp" "$out" || fail 'OpenSL ES 输出不匹配'
fi
map_one() {
    chown 0:0 "$2" && chmod 0644 "$2" && chcon "$LABEL" "$2" || return 1
    nm add "$1" "$2" >/dev/null || return 1
    [ "$(sha "$1")" = "$3" ] && [ "$(stat -c %C "$1")" = "$LABEL" ] && return 0
    nm del "$1" >/dev/null
    return 1
}
# Match the original spk_eq_master game policy: games must also see the extension.
if [ "$v" = 3 ]; then map_one "$GX" "$EXT" "$GX_SHA" || fail '游戏扩展注册失败'; fi
if ! map_one "$L" "$out" "$want"; then
    [ "$v" != 3 ] || nm del "$GX" >/dev/null
    fail 'OpenSL ES 注册失败'
fi
echo "ATMOS_GAME $v ok"
