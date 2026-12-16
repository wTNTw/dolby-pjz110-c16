#!/usr/bin/env bash
set -eo pipefail
source <(sed -n '/^state() {/,/^n=0/p' dolby_payload/spat.sh)
publish() { echo "$1"; }
put() { cur=$1; publish "$cur"; }
cur=1
busy=0
for mask in 3f 60f 63f c003f 2d03f c063f 2d63f; do
  states=$(printf 'updateInputFormat() mIsDecContentProcEnabled: 1, channels: 0x%s, mCurrentDevice: 0x80, mAudioFlags: 0x0\n' "$mask" 3 | { follow || :; })
  [ "$states" = $'2\n1' ] || { echo "mask $mask: $states"; exit 1; }
done
echo 'Dolby shared-thread layout transitions passed'
