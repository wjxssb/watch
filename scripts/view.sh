#!/usr/bin/env bash
# view.sh <serial> <out.png> <route> [arg] [scroll-steps]  — open a screen in a debug build and screenshot it.
set -euo pipefail
serial=$1; out=$2; route=$3; arg=${4:-}; scroll=${5:-0}
if [ -n "$arg" ]; then adb -s "$serial" shell am start -n io.ocwatch.app/.MainActivity --es ocw_route "$route" --es ocw_arg "$arg" >/dev/null
else adb -s "$serial" shell am start -n io.ocwatch.app/.MainActivity --es ocw_route "$route" >/dev/null; fi
sleep ${VIEW_WAIT:-3}
for _ in $(seq 1 "$scroll"); do adb -s "$serial" shell input swipe 219 300 219 120 250; sleep 0.5; done
"$(dirname "$0")/shot.sh" "$serial" "$out"
