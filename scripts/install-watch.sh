#!/usr/bin/env bash
# Installs the release build on the Galaxy Watch over wireless debugging.
# The debugging port changes every time wireless debugging is re-enabled, so it is discovered via mDNS.
set -euo pipefail
source "$(dirname "$0")/../env.sh"
apk="$(dirname "$0")/../wear/app/build/outputs/apk/release/app-armeabi-v7a-release.apk"
[ -f "$apk" ] || { echo "还没有构建：cd ~/opencode-watch/wear && ./gradlew :app:assembleRelease"; exit 1; }
serial="${WATCH_SERIAL:-}"
if [ -z "$serial" ]; then
  for _ in 1 2 3 4; do
    serial=$(timeout 8 avahi-browse -rtp _adb-tls-connect._tcp 2>/dev/null | awk -F';' '$1=="=" && $8 ~ /^[0-9]+\./ {print $8":"$9; exit}')
    [ -n "$serial" ] && break
    serial=$(timeout 8 adb mdns services 2>/dev/null | awk -F'\t' '$2 ~ /_adb-tls-connect/ {print $3; exit}')
    [ -n "$serial" ] && break
    sleep 2
  done
fi
[ -n "$serial" ] || { echo "找不到手表。请点亮手表，在 设置 → 开发者选项 里确认“无线调试”已开启，并和电脑在同一个 Wi-Fi。"; exit 1; }
echo "手表: $serial"
adb connect "$serial" | tail -1
adb -s "$serial" install -r "$apk"
adb -s "$serial" shell am start -n io.ocwatch.app/.MainActivity >/dev/null
echo "已安装并启动。"
