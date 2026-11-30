#!/usr/bin/env bash
# Games are known by their launcher's id in the environment, not by folder (scripts/game-procs.py). Stand-in processes
# in a scratch HOME: a Nexus game run from a temporary .xodus-chain folder, its preparing step, another Nexus game, and a
# Steam reaper without .exe. Prints ok/FAIL per check; exit 1 on any failure.
set -u
here=$(cd "$(dirname "$0")/../scripts" && pwd)
home=$(mktemp -d); pids=()
trap 'kill "${pids[@]}" 2>/dev/null; rm -rf "$home"' EXIT
mkdir -p "$home/.local/share/applications" "$home/.config/xodus-nexus/shortcuts"
printf '#!/bin/sh\nexec x --nexus-profile %s --launch-game "$@"\n' "'$home/.config/xodus-nexus'" > "$home/.config/xodus-nexus/shortcuts/launch-game"
for g in "Test Game:aaa111" "Other Game:bbb222"; do
  n=${g%%:*}; id=${g#*:}
  printf '[Desktop Entry]\nName=%s\nExec=/bin/sh "%s" "%s"\nX-Xodus-Nexus-Game=%s\n' "$n" "$home/.config/xodus-nexus/shortcuts/launch-game" "$id" "$id" \
    > "$home/.local/share/applications/xodus-nexus-game-dd-$id.desktop"
done
spawn() { local envset=$1 name=$2; env $envset bash -c "exec -a '$name' sleep 60" & pids+=($!); }
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-aaa111 'Z:\home\x\Games\Xodus Nexus\.xodus-chain-q1\game.exe'
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-aaa111 'xodus-cli'
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-bbb222 'Z:\home\x\Games\Xodus Nexus\Other-Game\other.exe'
spawn SteamAppId=4242 'reaper'
sleep 0.5
fail=0
check() { if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1: got [$2] want [$3]"; fail=1; fi; }
of() { HOME=$home /usr/bin/python3 -I "$here/game-procs.py" of "$1" | awk '{print $2}' | sort | tr '\n' ' '; }
check "a Nexus game from a temporary folder, with its preparing step" "$(of nexus:Test-Game)" "game.exe xodus-cli "
check "another Nexus game is not counted" "$(of nexus:Other-Game)" "other.exe "
check "any Nexus game" "$(of nexus)" "game.exe other.exe xodus-cli "
check "a Steam game from its reaper on" "$(of steam:4242)" "reaper "
check "an unknown Nexus game has nothing" "$(of nexus:No-Such)" ""
check "the launch id of a Nexus game" "$(HOME=$home /usr/bin/python3 -I "$here/game-procs.py" nexus-game 'Test Game')" "aaa111 $home/.config/xodus-nexus"
HOME=$home /usr/bin/python3 -I "$here/game-procs.py" nexus-game 'No Such' >/dev/null; check "no such Nexus game: exit 1" "$?" "1"
exit $fail
