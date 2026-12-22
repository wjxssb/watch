#!/usr/bin/env bash
# install-watch.sh [app.apk]  — installs the release build on the Galaxy Watch over wireless debugging.
# The debugging port changes every time wireless debugging is re-enabled, so it is discovered via mDNS.
# Without an argument: this checkout's own release build (armeabi-v7a, the Galaxy Watch's userspace).
# Needs adb (Android platform-tools); the build toolchain (env.sh) only when adb is not on PATH already.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
command -v adb >/dev/null || source "$here/env.sh"
command -v adb >/dev/null || { echo "没有 adb：sudo apt install adb（或 android-sdk-platform-tools）"; exit 1; }
apk="${1:-$here/wear/app/build/outputs/apk/release/app-armeabi-v7a-release.apk}"
[ -f "$apk" ] || { echo "找不到安装包：$apk（自己编译：cd $here/wear && ./gradlew :app:assembleRelease）"; exit 1; }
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
if [ -z "$serial" ] && command -v nmap >/dev/null; then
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
# An app put on by adb runs uncompiled until the watch gets round to it overnight, and scrolling drops frames all day
# (measured 2026-12-21: "status=verify"). Its own profile is put in place first: without it there is nothing to compile by.
echo "正在为手表编译优化（约半分钟）…"
adb -s "$serial" shell am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE -n io.ocwatch.app/androidx.profileinstaller.ProfileInstallReceiver >/dev/null 2>&1 || true
sleep 2
timeout 120 adb -s "$serial" shell cmd package compile -m speed-profile -f io.ocwatch.app >/dev/null 2>&1 || echo "没有编译成功：不影响使用，头一天滚动可能不够顺。"
echo "已安装并启动。"
