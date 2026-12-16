#!/usr/bin/env bash
set -eu
. module/audio-health.sh
sleep() { :; }
audio_snapshot() { printf '%s\n' "service 42 100"; }
audio_stable
audio_snapshot() { return 1; }
if audio_stable; then exit 1; fi
changed=0
sleep() { changed=1; }
audio_snapshot() { echo "service 42 $changed"; }
if audio_stable; then exit 1; fi
logcat() { echo 'Cmdline: /vendor/bin/hw/audiohalservice.qti'; }
audio_crashed
logcat() { echo 'Cmdline: com.example.player'; }
if audio_crashed; then exit 1; fi
echo 'Boot stability, process change, missing process and audio crash tests passed'
