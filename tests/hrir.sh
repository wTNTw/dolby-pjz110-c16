#!/usr/bin/env bash
set -eu
d=$(mktemp -d)
trap 'rm -rf "$d"' EXIT
cp dolby_payload/hrir.sh "$d"
cat >"$d/common.sh" <<'STUB'
BB=env
NM_DIR=$M
_conf_src(){ echo "$M/config"; }
STUB
mkdir "$d/bin"
printf '#!/bin/sh\ncat "%s/rules"\n' "$d" > "$d/bin/nm"
chmod +x "$d/bin/nm"
echo HRIR=2 >"$d/config"
check(){ [ "$(bash "$d/hrir.sh" status)" = "hrircfg 2 $1" ]; }
: >"$d/rules"
check 0
echo "/odm/etc/spatializer/SPAT_AUDIOX_ROOMMODEL_MUSIC.bin -> $d/hrir/d2.bin" >>"$d/rules"
check unknown
echo "/odm/etc/spatializer/SPAT_AUDIOX_ROOMMODEL_MOVIE.bin -> $d/hrir/d3.bin" >>"$d/rules"
check unknown
sed -i s/d3.bin/d2.bin/ "$d/rules"
check 2
rm "$d/rules"
check unknown
echo 'HRIR dual-path and query failure checks passed'
