#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
jar=${ANDROID_JAR:-${ANDROID_SDK_ROOT:-$HOME/.local/opt/android-sdk}/platforms/android-36/android.jar}
javac --release 17 -nowarn -cp "$jar" -d "$out" src/DynEqService.java tests/Rotation.java tests/Scenes.java tests/DapProbe.java tests/LevelProbe.java tests/Silence.java tests/SpeakerSilence.java tests/SpeakerPresets.java tests/SpatialSilence.java tests/AndroidPlayer.java tests/Ac4Channels.java
java -ea -cp "$out:$jar" Scenes
java -ea -cp "$out:$jar" Rotation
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
for script in module/service.sh dolby_payload/spat.sh; do bash -n "$script"; done
python3 tests/check.py
python3 tests/config.py
java -ea -cp "$out:$jar" Scenes --dump-curves > "$out/curves.json"
if [ -x /usr/bin/google-chrome ] && [ -d /home/lizi/.npm/_npx/a1722018f28f9df2/node_modules/playwright-core ]; then
  NODE_PATH=/home/lizi/.npm/_npx/a1722018f28f9df2/node_modules node tests/webui.js "$out/curves.json"
fi
