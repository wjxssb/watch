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
    # Each lookup may time out (avahi hangs when the watch is on another subnet); under pipefail that would end
    # the script with 124 before the fallback below ever runs, so a lookup that finds nothing is simply nothing.
    serial=$(timeout 8 avahi-browse -rtp _adb-tls-connect._tcp 2>/dev/null | awk -F';' '$1=="=" && $8 ~ /^[0-9]+\./ {print $8":"$9; exit}' || true)
    [ -n "$serial" ] && break
    serial=$(timeout 8 adb mdns services 2>/dev/null | awk -F'\t' '$2 ~ /_adb-tls-connect/ {print $3; exit}' || true)
    [ -n "$serial" ] && break
    sleep 2
  done
fi
# mDNS does not always cross to the watch (this machine is on two networks at once: 2026-12-03, the watch was on
# the Wi-Fi subnet while avahi saw nothing). Then the watch is found by its own open debugging port instead.
if [ -z "$serial" ]; then
  # Every network this machine is really on (its own /24s, docker's left out), woken so the watch answers ARP.
  bases=$(ip -4 -o addr show scope global | awk '$2 !~ /^(br-|docker|veth|tailscale|virbr|lo)/ {print $4}' | cut -d/ -f1 |
    grep -v '^172\.' | awk -F. '{print $1"."$2"."$3}' | sort -u)
  for base in $bases; do
    for n in $(seq 1 254); do ping -c1 -W1 "$base.$n" >/dev/null 2>&1 & done
  done
  wait 2>/dev/null || true
  keep=$(printf '%s\n' $bases | sed 's/\./\\./g' | paste -sd'|' -)
  hosts=$(ip neigh | awk '/REACHABLE|STALE/ {print $1}' | grep -E "^($keep)\." | sort -u)
  for h in $hosts; do
    port=$(timeout 90 nmap -Pn -p 30000-49999 --open -T4 "$h" 2>/dev/null | awk -F/ '/^[0-9]+\/tcp/ {print $1}' | head -4 || true)
    for p in $port; do
      if adb connect "$h:$p" 2>&1 | grep -q "^connected"; then
        model=$(adb -s "$h:$p" shell getprop ro.product.model 2>/dev/null | tr -d '\r')
        case "$model" in SM-L*|SM_L*) serial="$h:$p"; break 2;; *) adb disconnect "$h:$p" >/dev/null 2>&1;; esac
      fi
    done
  done
fi
[ -n "$serial" ] || { echo "找不到手表。请点亮手表，在 设置 → 开发者选项 里确认“无线调试”已开启，并和电脑在同一个 Wi-Fi。"; exit 1; }
echo "手表: $serial"
adb connect "$serial" | tail -1
adb -s "$serial" install -r "$apk"
adb -s "$serial" shell am start -n io.ocwatch.app/.MainActivity >/dev/null
echo "已安装并启动。"
