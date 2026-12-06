#!/usr/bin/env bash
# scripts/check-hevc-crop.sh picks its VAAPI device: VAAPI_DEVICE, else sunshine.conf's adapter_name, else the first
# render node; a missing sunshine.conf is not an error. Stand-in java/javac/ffmpeg/ffprobe record what they were given
# (nothing is encoded). Prints ok/FAIL; exit 1 on any.
set -u
repo=$(cd "$(dirname "$0")/.." && pwd)
home=$(mktemp -d)
trap 'rm -rf "$home"' EXIT
mkdir -p "$home/opt/jdk-17/bin"
for t in javac java ffprobe; do printf '#!/bin/sh\nexit 0\n' > "$home/opt/jdk-17/bin/$t"; done
printf '#!/bin/sh\necho "$*" >> "%s/ffmpeg-calls"\nexit 0\n' "$home" > "$home/opt/jdk-17/bin/ffmpeg"
chmod +x "$home/opt/jdk-17/bin/"*
fail=0
check() { if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1: got [$2] want [$3]"; fail=1; fi; }
# The device the first encode was asked to use.
device() { : > "$home/ffmpeg-calls"; env -u VAAPI_DEVICE -u XDG_CONFIG_HOME HOME=$home OCW_OPT=$home/opt "$@" bash "$repo/scripts/check-hevc-crop.sh" >/dev/null 2>&1
  sed -n '1s/.*-vaapi_device \([^ ]*\).*/\1/p' "$home/ffmpeg-calls"; }
first=""; for n in /dev/dri/renderD*; do [ -e "$n" ] && { first=$n; break; }; done

if [ -n "$first" ]; then
  check "no sunshine.conf: the first render node (the script goes on)" "$(device)" "$first"
else
  env -u VAAPI_DEVICE HOME=$home OCW_OPT=$home/opt bash "$repo/scripts/check-hevc-crop.sh" >/dev/null 2>&1
  check "no sunshine.conf and no render node: says so (exit 2)" "$?" "2"
fi
mkdir -p "$home/.config/sunshine"; printf 'capture = kms\nadapter_name = /dev/dri/renderD999\n' > "$home/.config/sunshine/sunshine.conf"
check "sunshine.conf adapter_name" "$(device)" "/dev/dri/renderD999"
check "VAAPI_DEVICE wins" "$(device VAAPI_DEVICE=/dev/dri/renderD777)" "/dev/dri/renderD777"
exit $fail
