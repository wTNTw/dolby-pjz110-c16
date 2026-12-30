#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
jar=${ANDROID_JAR:-${ANDROID_SDK_ROOT:-$HOME/.local/opt/android-sdk}/platforms/android-36/android.jar}
ver=$(sed -n 's/^version=//p' module/module.prop)
pkg="spk-eq-$ver.zip"
export PAYLOAD="$out/pkg"
python3 tests/check.py
unzip -q "$pkg" -d "$PAYLOAD"
javac --release 17 -nowarn -cp "$jar" -d "$out" src/DynEqService.java src/SpkeqBtBridge.java tests/BtBridge.java tests/Rotation.java tests/Scenes.java tests/DapProbe.java tests/LevelProbe.java tests/Silence.java tests/SpeakerSilence.java tests/SpeakerPresets.java tests/SpatialSilence.java tests/AndroidPlayer.java tests/Ac4Channels.java
java -ea -cp "$out:$jar" Scenes
java -ea -cp "$out:$jar" Rotation
java -ea -cp "$out:$jar" BtBridge
cc -std=c11 -O2 -DAC4_TEST -ffunction-sections -Wl,--gc-sections -Isrc/ac4 tests/ac4-motion.c -o "$out/ac4-motion"
"$out/ac4-motion"
g++ -std=c++17 -O3 -DREGRESSION -Isrc/native tests/dsp.cpp -o "$out/dsp"
"$out/dsp"
node --check module/webroot/app.js
node tests/stream-info.js
node tests/ac4-flat.js
bash -n module/bin/spkeq
bash tests/health.sh
bash tests/hrir.sh
bash tests/spat-monitor.sh
bash tests/ac4-switch.sh
for script in "$PAYLOAD"/*.sh "$PAYLOAD"/early/*.sh "$PAYLOAD"/merge/*.sh "$PAYLOAD/bin/spkeq"; do bash -n "$script"; done
python3 tests/install_upgrade.py "$pkg"
python3 tests/config.py
python3 tests/merged.py
java -ea -cp "$out:$jar" Scenes --dump-curves > "$out/curves.json"
if [ -n "${CURVES_OUT:-}" ]; then cp "$out/curves.json" "$CURVES_OUT"; fi
if [ -x "${CHROME_BIN:-/usr/bin/google-chrome}" ] && node -e 'require.resolve("playwright-core")' 2>/dev/null; then
  node tests/webui.js "$out/curves.json"
else
  echo 'SKIP browser: set CHROME_BIN and install playwright-core to run tests/webui.js'
fi
