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
for g in "游戏甲:ccc333" "游戏乙:ddd444" "Twin:eee555" "Twin:fff666" "Boot Game:abc999"; do
  n=${g%%:*}; id=${g#*:}
  printf '[Desktop Entry]\nName=%s\nExec=/bin/sh "%s" "%s"\nX-Xodus-Nexus-Game=%s\n' "$n" "$home/.config/xodus-nexus/shortcuts/launch-game" "$id" "$id" \
    > "$home/.local/share/applications/xodus-nexus-game-dd-$id.desktop"
done
spawn() { local envset=$1 name=$2; env $envset bash -c "exec -a '$name' sleep 300" & pids+=($!); }
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-aaa111 'Z:\home\x\Games\Xodus Nexus\.xodus-chain-q1\game.exe'
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-aaa111 'xodus-cli'
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-bbb222 'Z:\home\x\Games\Xodus Nexus\Other-Game\other.exe'
spawn SteamAppId=4242 'reaper'
# Started from a game's environment but never the game: a browser, a shell, the Steam client.
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-aaa111 'chrome'
spawn SteamAppId=4242 'bash'
spawn SteamAppId=4242 'steam'
# The same game id under another Nexus profile.
spawn WINE_APPLICATION_ID=xodus-nexus-game-ee-aaa111 'Z:\home\x\other-profile\game.exe'
# A program under the folder of a name two Nexus games share.
spawn X=1 'Z:\home\x\Games\Xodus Nexus\Twin\twin.exe'
# A game whose launcher only prepares it (no program of its own yet).
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-ccc333 'xodus-cli'
sleep 0.5
fail=0
check() { if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1: got [$2] want [$3]"; fail=1; fi; }
of() { HOME=$home /usr/bin/python3 -I "$here/game-procs.py" of "$1" | awk '{print $2}' | sort | tr '\n' ' '; }
check "a Nexus game from a temporary folder, with its preparing step" "$(of nexus:Test-Game)" "game.exe xodus-cli "
check "another Nexus game is not counted" "$(of nexus:Other-Game)" "other.exe "
check "any Nexus game (never the browser started from one)" "$(of nexus)" "game.exe game.exe other.exe twin.exe xodus-cli xodus-cli "
check "a Steam game from its reaper on" "$(of steam:4242)" "reaper "
check "an unknown Nexus game has nothing" "$(of nexus:No-Such)" ""
check "the launch id of a Nexus game" "$(HOME=$home /usr/bin/python3 -I "$here/game-procs.py" nexus-game 'Test Game')" "aaa111 $home/.config/xodus-nexus"
HOME=$home /usr/bin/python3 -I "$here/game-procs.py" nexus-game 'No Such' >/dev/null; check "no such Nexus game: exit 1" "$?" "1"
check "a Chinese name is its own game" "$(HOME=$home /usr/bin/python3 -I "$here/game-procs.py" nexus-game '游戏甲' | cut -d' ' -f1)" "ccc333"
HOME=$home /usr/bin/python3 -I "$here/game-procs.py" nexus-game 'Twin' >/dev/null; check "a name two games share picks none" "$?" "1"
check "only preparing: listed for 退出" "$(of nexus:游戏甲)" "xodus-cli "
HOME=$home "$here/game-ctl.sh" has nexus:游戏甲; check "only preparing: not up yet (has)" "$?" "1"
HOME=$home "$here/game-ctl.sh" has nexus:Test-Game; check "its own program running: up (has)" "$?" "0"
HOME=$home /usr/bin/python3 -I "$here/game-procs.py" of nexus:Twin >/dev/null; check "an ambiguous name ends nothing, not even by folder" "$?" "1"
HOME=$home "$here/game-ctl.sh" preparing >/dev/null; check "a launcher preparing a game is seen (one game at a time)" "$?" "0"
check "a game kept by its ids" "$(of nexus-id:dd:aaa111)" "game.exe xodus-cli "
spawn X=1 'Z:\home\x\Games\Xodus Nexus\Test-Game\started-otherwise.exe'; sleep 0.3
check "kept ids keep the folder for a program with no id" "$(of nexus-id:dd:aaa111:Test-Game)" "game.exe started-otherwise.exe xodus-cli "
mv "$home/.local/share/applications/xodus-nexus-game-dd-bbb222.desktop" "$home/gone.desktop"
HOME=$home /usr/bin/python3 -I "$here/game-procs.py" of nexus:Other-Game >/dev/null; check "its shortcut gone while a Nexus game runs: not known" "$?" "3"
mv "$home/gone.desktop" "$home/.local/share/applications/xodus-nexus-game-dd-bbb222.desktop"
# 退出 itself, in a scratch runtime folder: the game and its preparing step end; what only inherited its id stays.
run=$(mktemp -d); trap 'kill "${pids[@]}" 2>/dev/null; rm -rf "$home" "$run"' EXIT
# Nexus's launcher stand-in (only it may be closed by these tests: never the real one).
fake=$home/fakebin; mkdir -p "$fake"; ln -s "$(command -v sleep)" "$fake/xodus-nexus.bin"
"$fake/xodus-nexus.bin" 600 & pids+=($!); nexus_pid=$!
export OCW_NEXUS_LAUNCHER_PATTERN="^$fake/xodus-nexus\\.bin( |\$)"
t0=$(date +%s)
HOME=$home XDG_RUNTIME_DIR=$run "$here/game-ctl.sh" stop nexus:Test-Game "Test Game" - >/dev/null; check "退出 finishes cleanly" "$?" "0"
# Its preparing step never ended by itself here: after the game's program, 30 s for it, then by force, and the
# launcher (its stand-in) closed so it starts afresh.
check "退出 gave the launcher its time to finish (>= 30 s)" "$(( $(date +%s) - t0 >= 30 ))" "1"
kill -0 "$nexus_pid" 2>/dev/null; check "a launcher forced to stop is closed (Nexus starts afresh)" "$?" "1"
# A game whose launcher finishes by itself once the game's program ends: quit without force, launcher left open.
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-ddd444 'Z:\home\x\Games\Xodus Nexus\.xodus-chain-q2\yi.exe'
jia=${pids[-1]}
env WINE_APPLICATION_ID=xodus-nexus-game-dd-ddd444 bash -c "exec -a xodus-cli bash -c 'while kill -0 $jia 2>/dev/null; do sleep 0.2; done; sleep 2'" & pids+=($!)
"$fake/xodus-nexus.bin" 600 & pids+=($!); nexus_pid=$!
sleep 0.5; t0=$(date +%s)
HOME=$home XDG_RUNTIME_DIR=$run "$here/game-ctl.sh" stop nexus:游戏乙 "游戏乙" - >/dev/null; check "a clean quit: done" "$?" "0"
check "a clean quit waits only for the launcher's own cleanup (< 10 s)" "$(( $(date +%s) - t0 < 10 ))" "1"
kill -0 "$nexus_pid" 2>/dev/null; check "a clean quit leaves the launcher open" "$?" "0"
# A bootstrap program that starts the game's real program as it is closed (GTA's launcher, then GTA5.exe): both get
# the graceful way, and the launcher, finishing by itself once the real one is gone, is never forced.
mkdir -p "$home/bin"
cat > "$home/bin/boot.sh" <<'BOOT'
trap 'bash -c "exec -a real.exe sleep 300" & echo $! > "$REALPID"; exit 0' TERM
while :; do sleep 0.2; done
BOOT
cat > "$home/bin/prep.sh" <<'PREP'
while [ ! -s "$REALPID" ] || kill -0 "$(cat "$REALPID")" 2>/dev/null; do sleep 0.2; done; sleep 1
PREP
env WINE_APPLICATION_ID=xodus-nexus-game-dd-abc999 REALPID=$home/real.pid bash -c "exec -a boot.exe bash $home/bin/boot.sh" & pids+=($!)
env WINE_APPLICATION_ID=xodus-nexus-game-dd-abc999 REALPID=$home/real.pid bash -c "exec -a xodus-cli bash $home/bin/prep.sh" & pids+=($!)
"$fake/xodus-nexus.bin" 600 & pids+=($!); nexus_pid=$!
sleep 0.5; t0=$(date +%s)
HOME=$home XDG_RUNTIME_DIR=$run "$here/game-ctl.sh" stop nexus:Boot-Game "Boot Game" - >/dev/null; check "a bootstrap then its real program: done" "$?" "0"
real=$(cat "$home/real.pid" 2>/dev/null); kill -0 "$real" 2>/dev/null; check "the real program started at the close was ended too" "$?" "1"
check "…the graceful way, without forcing the launcher (< 25 s)" "$(( $(date +%s) - t0 < 25 ))" "1"
kill -0 "$nexus_pid" 2>/dev/null; check "…and the launcher left open" "$?" "0"
check "退出 ended the game and its preparing step" "$(of nexus:Test-Game)" ""
alive=0; for p in "${pids[@]}"; do [ "$( (tr '\0' '\n' < /proc/$p/cmdline) 2>/dev/null | head -n 1)" = chrome ] && alive=1; done
check "退出 left the browser that inherited the id" "$alive" "1"
exit $fail
