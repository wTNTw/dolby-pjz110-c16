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

[ -f .local16/spk-eq-v4.1.zip ] || { echo "缺少 v4.1 基包，见 docs/COS16.md"; exit 1; }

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

# The Bluetooth helper is a separate process. Never merge its classes into the DSP dex.
mkdir -p "$WORK/bridge"
javac --release 17 -nowarn -cp "$AJ" -d "$WORK/bridge" src/SpkeqBtBridge.java
d8 --min-api 36 --lib "$AJ" --output "$WORK/bridge" "$WORK/bridge"/*.class
cp "$WORK/bridge/classes.dex" "$WORK/out/spkeq-btbridge.dex"

echo "[4/6] 组装 All-in-One NoMount 模块（集成杜比全栈 + 原生引擎，无第三方 App）"
PKG="$WORK/pkg"
mkdir -p "$PKG/bin" "$PKG/webroot" "$PKG/system/odm/lib64/soundfx"

"$CXX" -O2 -std=c++17 -Wall -Wextra -mbranch-protection=standard -static-libstdc++ \
  -Wl,-z,max-page-size=16384 tests/spatial-response.cpp -ldl -lbinder_ndk -o "$WORK/out/spatial-response"
"$STRIP" --strip-unneeded "$WORK/out/spatial-response"

echo "[5/6] 编译 SDK 36 NuPlayer 适配并核验原厂指令"
"$NDK_BIN/clang" --target=aarch64-linux-android36 -c port16/nuplayer16.S -o "$WORK/nu.o"
"$NDK_BIN/ld.lld" -T port16/nuplayer16.ld -nostdlib -static "$WORK/nu.o" -o "$WORK/nu.elf"
"$NDK_BIN/llvm-objcopy" -O binary --only-section=.text "$WORK/nu.elf" "$WORK/out/nuplayer16.bin"
python3 tools/stage_cos16.py "$PKG" "$WORK/out" "$NDK_BIN"

echo "[6/6] 打包 zip"
VER=$(grep '^version=' module/module.prop | cut -d= -f2)
OUT="spk-eq-${VER}.zip"
(cd "$PKG" && zip -r -q "$WORK/${OUT}" ./*)
mv -f "$WORK/${OUT}" .
sha256sum "$OUT"
