#!/usr/bin/env bash
# shot.sh <serial> <out.png>  — screenshot with the round-panel mask applied (what the wearer sees).
set -euo pipefail
serial=$1; out=$2
adb -s "$serial" exec-out screencap -p > "$out.raw.png"
s=$(identify -format '%w' "$out.raw.png"); h=$((s/2))
convert "$out.raw.png" -fill none -stroke '#2a2a30' -strokewidth $s -draw "circle $h,$h $h,-$h" "$out"
rm -f "$out.raw.png"
