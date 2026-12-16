#!/usr/bin/env bash
# 一键编译（原生 arm64-v8a AIDL 时域引擎 + Java 守护服务）+ 组装 All-in-One NoMount 模块 zip
set -eo pipefail
cd "$(dirname "$0")"

SDK_ROOT=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/.local/opt/android-sdk}}
AJ=${ANDROID_JAR:-$SDK_ROOT/platforms/android-36/android.jar}
[ -f "$AJ" ] || { echo "找不到 android.jar，设 ANDROID_JAR 环境变量"; exit 1; }

BT_DIR="$SDK_ROOT/build-tools/$(ls "$SDK_ROOT/build-tools/" 2>/dev/null | sort -V | tail -1)"
export PATH="$BT_DIR:$PATH"
command -v d8 >/dev/null || { echo "找不到 d8，请安装 Android SDK build-tools"; exit 1; }

if [ -d "$HOME/.local/opt/jdk/bin" ]; then
  export PATH="$HOME/.local/opt/jdk/bin:$PATH"
fi

NDK_DIR=${ANDROID_NDK_HOME:-}
if [ -z "$NDK_DIR" ] && [ -d "$SDK_ROOT/ndk" ]; then
  LATEST_NDK=$(ls "$SDK_ROOT/ndk" 2>/dev/null | sort -V | tail -1)
  [ -n "$LATEST_NDK" ] && NDK_DIR="$SDK_ROOT/ndk/$LATEST_NDK"
fi
NDK_BIN="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin"
CXX="$NDK_BIN/aarch64-linux-android35-clang++"
STRIP="$NDK_BIN/llvm-strip"
[ -x "$CXX" ] || { echo "找不到 NDK clang++ ($CXX)，请安装 Android NDK"; exit 1; }

[ -d "dolby_payload/vendor" ] || { echo "找不到 dolby_payload/，请先准备杜比固件载荷"; exit 1; }

echo "[1/6] 编译原生 arm64-v8a AIDL 时域 DSP 引擎 (libspkeqaidl.so)"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/out"
"$CXX" -std=c++17 -O3 -Wall -Wextra -mbranch-protection=standard -fPIC -shared \
  -fvisibility=hidden -fvisibility-inlines-hidden -static-libstdc++ -Wl,--exclude-libs,ALL \
  -Wl,-z,max-page-size=16384 -Wl,-soname,libspkeqaidl.so \
  src/native/spkeq_effect_aidl.cpp \
  -o "$WORK/out"/libspkeqaidl.so \
  -lbinder_ndk -llog -ldl -lm
"$STRIP" --strip-unneeded "$WORK/out"/libspkeqaidl.so

"$CXX" -DVQE_ADAPTER -std=c++17 -O3 -Wall -Wextra -mbranch-protection=standard -fPIC -shared \
  -fvisibility=hidden -fvisibility-inlines-hidden -static-libstdc++ -Wl,--exclude-libs,ALL \
  -Wl,-z,max-page-size=16384 -Wl,-soname,libpjzvqeaidl.so \
  src/native/spkeq_effect_aidl.cpp \
  -o "$WORK/out"/libpjzvqeaidl.so \
  -lbinder_ndk -llog -ldl -lm
"$STRIP" --strip-unneeded "$WORK/out"/libpjzvqeaidl.so

echo "[2/6] 编译 Java 控制服务 (DynEqService.java)"
javac --release 17 -nowarn -cp "$AJ" -d "$WORK/out" src/DynEqService.java

echo "[3/6] 转 dex（打包全部内部类）"
d8 --min-api 30 --output "$WORK/out" "$WORK/out"/*.class

echo "[4/6] 组装 All-in-One NoMount 模块（集成杜比全栈 + 原生引擎，无第三方 App）"
PKG="$WORK/pkg"
mkdir -p "$PKG/bin" "$PKG/webroot" "$PKG/system/odm/lib64/soundfx"

# 1) 复制杜比全栈载荷，剔除废弃辅助产物，并将 odm/vendor/system_ext 放入标准 KernelSU system/ 结构
cp -a dolby_payload/. "$PKG/"
rm -f "$PKG/quiet.dex"
for part in odm vendor system_ext; do
  if [ -d "$PKG/$part" ]; then
    mkdir -p "$PKG/system/$part"
    cp -a "$PKG/$part/." "$PKG/system/$part/"
    rm -rf "$PKG/$part"
  fi
done

AC4_BIN="$SDK_ROOT/ndk/27.2.12479018/toolchains/llvm/prebuilt/linux-x86_64/bin"
[ -x "$AC4_BIN/clang" ] || AC4_BIN="$NDK_BIN"
bash src/ac4/build.sh "$AC4_BIN" "$WORK" "$PKG/system/system_ext/lib64/libcodec2_soft_ac4dec_dolby.so"
cp src/ac4/LICENSE "$PKG/LICENSE-ac4-renderer"

# 2) 复制本模块脚本、WebUI 与编译产物
cp "$WORK/out/libpjzvqeaidl.so" "$PKG/system/vendor/lib64/soundfx/"
cp module/*.sh module/module.prop "$PKG/"
"$CXX" -O2 -std=c++17 -Wall -Wextra -mbranch-protection=standard -static-libstdc++ \
  -Wl,-z,max-page-size=16384 tests/spatial-response.cpp -ldl -lbinder_ndk -o "$PKG/bin/spatial-response"
"$STRIP" --strip-unneeded "$PKG/bin/spatial-response"
cp module/bin/spkeq module/bin/route.awk "$PKG/bin/"
cp -r module/webroot/* "$PKG/webroot/"
cp "$WORK/out"/classes.dex "$PKG/spk-eq.dex"
cp "$WORK/out"/libspkeqaidl.so "$PKG/system/odm/lib64/soundfx/libspkeqaidl.so"

# 3) 合并 spkeq_native 进入 system/odm/etc/audio_effects_config.xml
XML_FILE="$PKG/system/odm/etc/audio_effects_config.xml"
python3 stage_spatial.py "$PKG"
awk '
  /<\/libraries>/ && !lib_done {
    print "        <library name=\"spkeq_native\" path=\"libspkeqaidl.so\"/>"
    print "        <library name=\"pjz_vqe\" path=\"libpjzvqeaidl.so\"/>"
    lib_done = 1
  }
  /<\/effects>/ && !eff_done {
    print "        <effect name=\"spkeq_native\" library=\"spkeq_native\" uuid=\"e5a71301-5b2e-11ef-8a01-0242ac130002\" type=\"e5a71300-5b2e-11ef-8a01-0242ac130002\"/>"
    print "        <effect name=\"pjz_vqe\" library=\"pjz_vqe\" uuid=\"64a0f614-7fa4-48b8-b081-d59dc954616f\" type=\"733fefa3-667e-44e4-a1a5-4a3d4c980f50\"/>"
    eff_done = 1
  }
  { print }
' "$XML_FILE" > "${XML_FILE}.new"
mv -f "${XML_FILE}.new" "$XML_FILE"
for lib in libspkeqaidl.so libswdapaidl.so libswgdpaidl.so; do grep -qF "$lib" "$XML_FILE"; done

echo "[5/6] 更新 files.tsv / labels.tsv / stock.conf 精确校验表"
# Both selectable XMLs must satisfy the same preinit size gate.
python3 - "$XML_FILE" "$PKG/bin" <<'PYXML'
from pathlib import Path
from xml.etree import ElementTree as ET
import sys
xml, out = map(Path,sys.argv[1:])
dolby = xml.read_bytes()
oplus = dolby.replace(b'libswspatializeraidl.so', b'libOplusSpatializerAidl_DKY.so').replace(
    b'ccd4cf09-a79d-46c2-9aae-06a1698d6c8f', b'de4d6aaf-4e9d-473d-8168-4ce92d50a637')
oplus = oplus.replace(b'        <!-- OPLUS SPATIALIZER-->', b'<!-- OPLUS SPATIALIZER-->', 1)
if len(oplus)>len(dolby): raise ValueError('spatial XML size')
oplus = oplus.ljust(len(dolby))
ET.fromstring(oplus)
(out/'dolby.xml').write_bytes(dolby)
(out/'oplus.xml').write_bytes(oplus)
PYXML
XML_SZ=$(wc -c < "$XML_FILE" | tr -d ' ')
SO_SZ=$(wc -c < "$PKG/system/odm/lib64/soundfx/libspkeqaidl.so" | tr -d ' ')
XML_SHA=$(sha256sum "$XML_FILE" | awk '{print $1}')

# 剔除 LunarisDolby.apk / privapp-permissions-dolby.xml，更新 audio_effects_config.xml 大小，并加入 libspkeqaidl.so
# Use staged artifacts for every size. gate.sh checks all rows before audio services start.
{
  while IFS=$'\t' read -r source target size label; do
    case "$source" in *LunarisDolby.apk|*privapp-permissions-dolby.xml|*/libspkeqaidl.so) continue ;; esac
    [ -f "$PKG/$source" ] && [ -n "$label" ] || { echo "Invalid manifest entry: $source" >&2; exit 1; }
    printf '%s\t%s\t%s\t%s\n' "$source" "$target" "$(stat -c %s "$PKG/$source")" "$label"
  done < "$PKG/files.tsv"
  printf 'system/odm/lib64/soundfx/libspkeqaidl.so\t/odm/lib64/soundfx/libspkeqaidl.so\t%s\tu:object_r:vendor_file:s0\n' "$SO_SZ"
  for so in libpjzvqeaidl.so libswvqe.so; do
    target="/vendor/lib64/soundfx/$so"
    printf 'system%s\t%s\t%s\tu:object_r:vendor_file:s0\n' "$target" "$target" "$(stat -c %s "$PKG/system$target")"
  done
} > "$PKG/files.tsv.new"
mv -f "$PKG/files.tsv.new" "$PKG/files.tsv"

awk -F '\t' -v OFS='\t' '
  /LunarisDolby\.apk|privapp-permissions-dolby\.xml|\/libspkeqaidl\.so$/ { next }
  { print }
  END {
    print "system/vendor/lib64/soundfx/libswvqe.so", "0644", "u:object_r:vendor_file:s0"
    print "system/vendor/lib64/soundfx/libpjzvqeaidl.so", "0644", "u:object_r:vendor_file:s0"
    print "system/odm/lib64/soundfx/libspkeqaidl.so", "0644", "u:object_r:vendor_file:s0"
  }
' "$PKG/labels.tsv" > "$PKG/labels.tsv.new"
mv -f "$PKG/labels.tsv.new" "$PKG/labels.tsv"

printf 'EFFECTS_AIO=%s\n' "$XML_SHA" >> "$PKG/stock.conf"

chmod -R u=rwX,go=rX "$PKG"
chmod 755 "$PKG"/*.sh "$PKG"/early/*.sh "$PKG/bin/spkeq" "$PKG/bin/spatial-response" "$PKG/atmosprobe"
chmod 644 "$PKG/bin/route.awk" "$PKG/system/odm/lib64/soundfx/libspkeqaidl.so" "$PKG/system/vendor/lib64/soundfx/libpjzvqeaidl.so"

echo "[6/6] 打包 zip"
VER=$(grep '^version=' module/module.prop | cut -d= -f2)
OUT="spk-eq-${VER}.zip"
(cd "$PKG" && zip -r -q "$WORK/${OUT}" ./*)
mv -f "$WORK/${OUT}" .
echo "完成: ${OUT} (xml_sz=${XML_SZ}, so_sz=${SO_SZ}, effects_aio=${XML_SHA})"
ls -lh "${OUT}"
sha256sum "${OUT}"
