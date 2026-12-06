#!/usr/bin/env bash
# game-launch.sh on a PC without gpu-mode: there are no cards to hand over, so a game starts at once through its own
# launcher (Steam; Nexus at OCW_NEXUS_APP), and a Nexus game without OCW_NEXUS_APP is refused with the reason.
# Scratch home, scratch runtime folder, stand-in launchers (never the PC's own). Prints ok/FAIL; exit 1 on any.
set -u
here=$(cd "$(dirname "$0")/../scripts" && pwd)
home=$(mktemp -d)
trap 'rm -rf "$home"' EXIT
export HOME=$home XDG_CONFIG_HOME=$home/.config XDG_RUNTIME_DIR=$home/run XDG_STATE_HOME=$home/.local/state
# Never the desktop's session bus (no notification on the PC), never a gpu-mode or Nexus from the caller's environment.
unset DBUS_SESSION_BUS_ADDRESS OCW_GPU_MODE OCW_NEXUS_APP
export OCW_NEXUS_LAUNCHER_PATTERN="^$home/never( |\$)"
mkdir -p "$home/bin" "$home/run" "$home/.config/sunshine" "$home/.local/share/applications" "$home/.config/xodus-nexus/shortcuts"
printf '#!/bin/sh\necho "$*" >> "%s/steam-calls"\n' "$home" > "$home/bin/steam"
printf '#!/bin/sh\necho "$*" >> "%s/nexus-calls"\n' "$home" > "$home/bin/nexus-launcher"
chmod +x "$home/bin/steam" "$home/bin/nexus-launcher"
printf '#!/bin/sh\nexec x --nexus-profile %s --launch-game "$@"\n' "'$home/.config/xodus-nexus'" > "$home/.config/xodus-nexus/shortcuts/launch-game"
printf '[Desktop Entry]\nName=Race Game\nExec=/bin/sh "%s" "aaa111"\nX-Xodus-Nexus-Game=aaa111\n' "$home/.config/xodus-nexus/shortcuts/launch-game" \
  > "$home/.local/share/applications/xodus-nexus-game-dd-aaa111.desktop"
cat > "$home/.config/sunshine/apps.json" <<EOF
{"apps": [{"name": "Race Game", "detached": ["$here/game-launch.sh \"Race Game\" nexus"]},
          {"name": "City Game", "detached": ["$here/game-launch.sh \"City Game\" game steam://rungameid/4242"]}]}
EOF
fail=0
check() { if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1: got [$2] want [$3]"; fail=1; fi; }
field() { /usr/bin/python3 -I "$here/game-state.py" get | /usr/bin/python3 -I -c "import json,sys; d=json.load(sys.stdin); print(' '.join(str(d[k]) for k in sys.argv[1:]))" "$@"; }
launch() { PATH=$home/bin:$PATH "$here/game-launch.sh" "$@" >/dev/null 2>&1; }

launch "City Game" game steam://rungameid/4242; rc=$?
check "no gpu-mode: a Steam game starts at once (no confirmation from the watch)" "$rc $(cat "$home/steam-calls" 2>/dev/null)" "0 steam://rungameid/4242"
check "…under its own launch claim" "$(sed -n 1p "$home/run/opencode-watch/game-launching" 2>/dev/null)" "City Game"
# Each case on a fresh record (a refusal while a run is still said is kept as history only).
rm -f "$home/run/opencode-watch/game-launching" "$home/run/opencode-watch/game-state.json"

launch "Race Game" nexus; rc=$?
check "no gpu-mode and no OCW_NEXUS_APP: a Nexus game is refused" "$rc $([ -e "$home/nexus-calls" ]; echo $?)" "1 1"
check "…and the record says why" "$(field phase why)" "refused 没有设置 Nexus 启动器（OCW_NEXUS_APP）"
rm -f "$home/run/opencode-watch/game-launching"

OCW_NEXUS_APP=$home/bin/nexus-launcher launch "Race Game" nexus; rc=$?
check "with OCW_NEXUS_APP: Nexus starts that very game" "$rc $(cat "$home/nexus-calls" 2>/dev/null)" "0 --no-sandbox --nexus-profile $home/.config/xodus-nexus --launch-game aaa111"
exit $fail
