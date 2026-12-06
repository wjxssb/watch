#!/usr/bin/env bash
# Checks HevcSpsCrop against this PC's own HEVC encoder (the one Sunshine uses: AMD VCN through VAAPI): every stream
# size the watch asks for is encoded, its SPS run through the watch's fix, and the result decoded. Passes when each
# decodes at exactly the asked size with the same pixels as the original cut to that size (no padding rows left).
set -euo pipefail
source "$(dirname "$0")/../env.sh"
here="$(cd "$(dirname "$0")" && pwd)"
# The device Sunshine encodes on (sunshine.conf adapter_name), else the first render node.
conf="${XDG_CONFIG_HOME:-$HOME/.config}/sunshine/sunshine.conf"
# (Each lookup may find nothing: a missing sunshine.conf or no render node is not an error under errexit/pipefail.)
dev=${VAAPI_DEVICE:-}
if [ -z "$dev" ] && [ -r "$conf" ]; then
  dev=$(sed -n 's/^[[:space:]]*adapter_name[[:space:]]*=[[:space:]]*//p' "$conf" | head -1) || dev=""
fi
if [ -z "$dev" ]; then
  for node in /dev/dri/renderD*; do [ -e "$node" ] && { dev=$node; break; }; done
fi
[ -n "$dev" ] || { echo "check-hevc-crop.sh: no VAAPI render node (/dev/dri/renderD*); set VAAPI_DEVICE" >&2; exit 2; }
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
javac -d "$tmp" "$here/../wear/app/src/main/java/com/limelight/binding/video/HevcSpsCrop.java" "$here/HevcCropCheck.java"
fail=0
for sz in 640x360 960x540 1920x1080 1280x720; do
  w=${sz%x*}; h=${sz#*x}
  ffmpeg -hide_banner -loglevel error -y -vaapi_device "$dev" -f lavfi -i "testsrc2=s=$sz:r=60" -frames:v 60 -g 20 \
    -vf 'format=nv12,hwupload' -c:v hevc_vaapi -bsf:v dump_extra -f hevc "$tmp/in.hevc"
  before=$(ffprobe -v error -show_entries frame=width,height -read_intervals %+#1 -of csv=p=0 "$tmp/in.hevc" | head -1)
  java -cp "$tmp" HevcCropCheck "$tmp/in.hevc" "$tmp/out.hevc" "$w" "$h" >/dev/null
  after=$(ffprobe -v error -show_entries frame=width,height -of csv=p=0 "$tmp/out.hevc" | sort -u | tr '\n' ' ')
  a=$(ffmpeg -v error -i "$tmp/in.hevc" -vf "crop=$w:$h:0:0" -f framemd5 - | grep -v '^#' | md5sum)
  b=$(ffmpeg -v error -i "$tmp/out.hevc" -f framemd5 - | grep -v '^#' | md5sum)
  if [ "$after" = "$w,$h " ] && [ "$a" = "$b" ]; then echo "ok   $sz (encoder: $before)"; else echo "FAIL $sz (encoder: $before, fixed: $after)"; fail=1; fi
done
exit $fail
