#!/usr/bin/env bash
# The one game record (scripts/game-state.py): actors' steps and the reconciler, with stand-in processes in a scratch
# home, a scratch Sunshine app list and a scratch runtime folder (never the PC's own). Prints ok/FAIL; exit 1 on any.
set -u
here=$(cd "$(dirname "$0")/../scripts" && pwd)
home=$(mktemp -d); pids=()
trap 'kill "${pids[@]}" 2>/dev/null; rm -rf "$home"' EXIT
export HOME=$home XDG_CONFIG_HOME=$home/.config XDG_RUNTIME_DIR=$home/run XDG_STATE_HOME=$home/.local/state
# Never the desktop's session bus (no notification pops up on the PC) and never the real Sunshine (its login is under
# the scratch home, so sunshine-close.py finds none).
unset DBUS_SESSION_BUS_ADDRESS
mkdir -p "$home/.local/share/applications" "$home/.config/xodus-nexus/shortcuts" "$home/.config/sunshine" "$home/run"
printf '#!/bin/sh\nexec x --nexus-profile %s --launch-game "$@"\n' "'$home/.config/xodus-nexus'" > "$home/.config/xodus-nexus/shortcuts/launch-game"
printf '[Desktop Entry]\nName=Race Game\nExec=/bin/sh "%s" "aaa111"\nX-Xodus-Nexus-Game=aaa111\n' "$home/.config/xodus-nexus/shortcuts/launch-game" \
  > "$home/.local/share/applications/xodus-nexus-game-dd-aaa111.desktop"
cat > "$home/.config/sunshine/apps.json" <<EOF
{"apps": [{"name": "Race Game", "detached": ["$here/game-launch.sh \"Race Game\" nexus"]},
          {"name": "City Game", "detached": ["$here/game-launch.sh \"City Game\" game steam://rungameid/4242"]},
          {"name": "桌面"}]}
EOF
fail=0
check() { if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1: got [$2] want [$3]"; fail=1; fi; }
get() { /usr/bin/python3 -I "$here/game-state.py" get; }
field() { get | /usr/bin/python3 -I -c "import json,sys; d=json.load(sys.stdin); print(' '.join(str(d[k]) for k in sys.argv[1:]))" "$@"; }
set_() { /usr/bin/python3 -I "$here/game-state.py" set "$@"; }
pid_id() { echo "$1:$(awk '{sub(/.*\) /,""); print $20}' /proc/$1/stat)"; }
spawn() { env "$1" bash -c "exec -a '$2' sleep 300" & pids+=($!); sleep 0.3; }

check "nothing yet: idle" "$(field phase)" "idle"
set_ launching "Race Game" watch "手表点了 Race Game"
check "a launch from the watch, nothing up yet: launching" "$(field phase app by)" "launching Race Game watch"
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-aaa111 xodus-cli; prep=${pids[-1]}
check "its launcher prepares it: preparing, still the watch's" "$(field phase by)" "preparing watch"
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-aaa111 'Z:\g\Games\Xodus Nexus\.xodus-chain-1\race.exe'; game=${pids[-1]}
check "its own program runs: running" "$(field phase app by)" "running Race Game watch"
kill "$game" "$prep"; sleep 0.3
check "gone for a moment only: still running (a launcher may hand over)" "$(field phase)" "running"
sleep 5.2
check "gone for 5 s: ended, said so" "$(field phase by why)" "ended pc 在电脑上关掉了"
spawn SteamAppId=4242 'C:\city\city.exe'; city=${pids[-1]}
check "a game started on the PC itself: running, by the PC" "$(field phase app by why)" "running City Game pc 在电脑上开的"
set_ quit_failed "City Game" pc "没能完全关掉：请在电脑上关掉它"
check "a quit that failed stays said while the game still runs" "$(field phase)" "quit_failed"
kill "$city"; sleep 0.3; get >/dev/null; sleep 5.2
check "…and once it is gone for 5 s (closed on the PC, as asked): ended, the failure kept in the history" "$(field phase why)" "ended 已经关掉了（在电脑上）"
# The game is gone but its stuck Nexus launcher could not be closed: said until that launcher is gone.
mkdir -p "$home/fake"; ln -sf "$(command -v sleep)" "$home/fake/xodus-nexus.bin"; "$home/fake/xodus-nexus.bin" 300 & pids+=($!); launcher=${pids[-1]}
export OCW_NEXUS_LAUNCHER_PATTERN="^$home/fake/xodus-nexus\\.bin( |\$)"
set_ quit_failed "Race Game" pc "游戏关了，但 Nexus 启动器卡住了：请在电脑上关掉 Nexus" launcher "$(pid_id $launcher)"
get >/dev/null; sleep 5.2
check "a stuck launcher's failure stays while it runs" "$(field phase)" "quit_failed"
check "…and closing the launcher stays owed" "$(/usr/bin/python3 -I "$here/game-state.py" owed)" "launcher"
set_ launching "Race Game" watch "手表点了 Race Game"
check "…even after another step replaced the failure on display" "$(/usr/bin/python3 -I "$here/game-state.py" owed)" "launcher"
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-aaa111 'Z:\g\Games\Xodus Nexus\.xodus-chain-4\race.exe'; r4=${pids[-1]}
kill "$launcher"; sleep 0.3
check "the launcher gone: the game shows as it runs, and nothing is owed any more" "$(field phase) $(/usr/bin/python3 -I "$here/game-state.py" owed)" "running "
kill "$r4"; sleep 0.3; get >/dev/null; sleep 5.2
check "…and ends once it is gone too" "$(field phase why)" "ended 在电脑上关掉了"
# The debt settles while a game is being prepared too.
"$home/fake/xodus-nexus.bin" 300 & pids+=($!); launcher=${pids[-1]}
set_ quit_failed "Race Game" pc "Nexus 启动器卡住了" launcher "$(pid_id $launcher)"
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-aaa111 xodus-cli; p5=${pids[-1]}
kill "$launcher"; sleep 0.3
check "the launcher gone while its game is prepared: nothing owed (the failure stays shown while that game runs)" "$(field phase) $(/usr/bin/python3 -I "$here/game-state.py" owed)" "quit_failed "
kill "$p5"; sleep 0.3; get >/dev/null; sleep 5.2; get >/dev/null
# The stuck launcher closed while the game still runs, Nexus opened again, then the game closed: the old failure
# ends (the new launcher is not the stuck one).
"$home/fake/xodus-nexus.bin" 300 & pids+=($!); launcher=${pids[-1]}
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-aaa111 'Z:\g\Games\Xodus Nexus\.xodus-chain-6\race.exe'; r6=${pids[-1]}
set_ quit_failed "Race Game" pc "Nexus 启动器卡住了" launcher "$(pid_id $launcher)"
kill "$launcher"; sleep 0.3
check "stuck launcher closed, game still up: failure shown, nothing owed" "$(field phase) $(/usr/bin/python3 -I "$here/game-state.py" owed)" "quit_failed "
"$home/fake/xodus-nexus.bin" 300 & pids+=($!); newer=${pids[-1]}
kill "$r6"; sleep 0.3; get >/dev/null; sleep 5.2
check "…a new launcher open and the game closed: ended" "$(field phase)" "ended"
kill "$newer"
# The stuck launcher exits and a new Nexus opens with no read in between: the debt is that very process, so it is
# settled, and the new launcher is never the one closed.
"$home/fake/xodus-nexus.bin" 300 & pids+=($!); launcher=${pids[-1]}
set_ quit_failed "Race Game" pc "Nexus 启动器卡住了" launcher "$(pid_id $launcher)"
kill "$launcher"; "$home/fake/xodus-nexus.bin" 300 & pids+=($!); fresh=${pids[-1]}; sleep 0.3
check "stuck launcher gone, a new one open, no read between: nothing owed" "$(field phase) $(/usr/bin/python3 -I "$here/game-state.py" owed)" "ended "
check "…and no process is owed a close (the new one is never targeted)" "$(/usr/bin/python3 -I "$here/game-state.py" owed-pids)" ""
kill "$fresh"
# An old debt not yet settled, a newer Nexus running a game, and a quit that has to force that game's preparing step:
# the newer launcher is closed for this quit's own reason (the old debt alone never targets it).
"$home/fake/xodus-nexus.bin" 300 & pids+=($!); old_l=${pids[-1]}
set_ quit_failed "Race Game" pc "Nexus 启动器卡住了" launcher "$(pid_id $old_l)"
kill "$old_l"; "$home/fake/xodus-nexus.bin" 300 & pids+=($!); new_l=${pids[-1]}
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-aaa111 xodus-cli          # preparing only: its quit forces the chain
"$here/game-ctl.sh" stop nexus:Race-Game "Race Game" - >/dev/null
kill -0 "$new_l" 2>/dev/null; check "a quit forcing the newer launcher's run closes that launcher" "$?" "1"
check "…and nothing is owed afterwards" "$(/usr/bin/python3 -I "$here/game-state.py" owed)" ""
# A launcher failure on display with the game already gone ends once the launcher goes.
"$home/fake/xodus-nexus.bin" 300 & pids+=($!); launcher=${pids[-1]}
set_ quit_failed "Race Game" pc "Nexus 启动器卡住了" launcher "$(pid_id $launcher)"; get >/dev/null; sleep 5.2
check "a stuck launcher with no game: still failed" "$(field phase)" "quit_failed"
kill "$launcher"; sleep 0.3
check "…and ended once the launcher is gone" "$(field phase why)" "ended Nexus 启动器已经关掉了"
# A retry of that quit really closes the stuck launcher (the game already gone), then ends.
"$home/fake/xodus-nexus.bin" 300 & pids+=($!); launcher=${pids[-1]}
set_ quit_failed "Race Game" pc "Nexus 启动器卡住了：请在电脑上关掉 Nexus（和游戏，如果还开着）" launcher "$(pid_id $launcher)"
set_ launching "Race Game" watch "手表点了 Race Game"
"$here/game-ctl.sh" stop nexus:Race-Game "Race Game" - >/dev/null; rc=$?
kill -0 "$launcher" 2>/dev/null; check "a retry closes the stuck launcher it still owed" "$?" "1"
check "…and the quit ends: 已关闭" "$rc $(field phase why)" "0 ended 已关闭"
check "…and nothing is owed any more" "$(/usr/bin/python3 -I "$here/game-state.py" owed)" ""
unset OCW_NEXUS_LAUNCHER_PATTERN
set_ refused "City Game" pc "电脑上还开着 X：先关掉它"
check "a refusal is kept with its reason" "$(field phase why)" "refused 电脑上还开着 X：先关掉它"
set_ launching "Race Game" watch "手表点了 Race Game"
/usr/bin/python3 -I - "$home/run/opencode-watch/game-state.json" <<'PY'
import json, sys
p = sys.argv[1]; d = json.load(open(p)); d['since'] -= 120; d['since_mono'] = d.get('since_mono', 0) - 120; json.dump(d, open(p, 'w'))
PY
check "a launch that produced nothing in 90 s: ended, not started" "$(field phase why)" "ended 还没开起来：启动器 90 秒没有动静"
sleep 300 & pids+=($!); w=${pids[-1]}; printf 'Race Game\n%s\n%s\n%s\n' "$(date +%s)" "$w" "$(pid_id $w | cut -d: -f2)" > "$home/run/opencode-watch/game-cancelling"
set_ quitting "Race Game" watch "正在关闭"
check "a quit at work keeps its own step" "$(field phase app)" "quitting Race Game"
set_ refused "City Game" pc "Race Game 正在关闭：稍等一下再开 City Game"
check "a launch refused while a quit works: the record still says the quit" "$(field phase app)" "quitting Race Game"
check "…and the refusal is in the history" "$(get | /usr/bin/python3 -I -c "import json,sys; h=json.load(sys.stdin)['history']; print(h[-1]['phase'], h[-1]['app'])")" "refused City Game"
set_ ended "Race Game" watch "已关闭"
check "…and its outcome, written while its mark is still there, is never overwritten" "$(field phase why)" "ended 已关闭"
set_ quitting "Race Game" watch "正在关闭"; kill "${pids[-1]}"; rm -f "$home/run/opencode-watch/game-cancelling"
get >/dev/null; sleep 5.2
check "a quit whose worker is gone without an outcome: resolved by what runs" "$(field phase why)" "ended 已不在运行（关闭的结果没有记下）"
check "the history keeps each step, newest last" "$(get | /usr/bin/python3 -I -c "import json,sys; h=json.load(sys.stdin)['history']; print(h[-1]['phase'], h[-1]['seq'] - h[-2]['seq'])")" "ended 1"
# A scan that cannot finish in its budget is not known: the absence being timed starts over (never ended on it).
set_ launching "Race Game" watch "手表点了 Race Game"
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-aaa111 'Z:\g\Games\Xodus Nexus\.xodus-chain-3\race.exe'; r3=${pids[-1]}
check "up" "$(field phase)" "running"
kill "$r3"; sleep 0.3; get >/dev/null; sleep 3
/usr/bin/python3 -I - "$here" >/dev/null <<'PY'
import sys, importlib.util, subprocess
spec = importlib.util.spec_from_file_location('gs', sys.argv[1] + '/game-state.py'); gs = importlib.util.module_from_spec(spec); spec.loader.exec_module(gs)
def slow(ident, timeout):
    raise subprocess.TimeoutExpired('scan', timeout)
gs.scan = slow
sys.argv = ['game-state.py', 'get']; gs.main(['get'])
PY
sleep 2.5
check "an absence interrupted by a scan that timed out starts over (not ended yet)" "$(field phase)" "running"
sleep 5.2
check "…and ends after 5 s of known absence" "$(field phase)" "ended"
# The game confirmed on screen: running, only if the record is still the step it was read at.
set_ launching "Race Game" watch "手表点了 Race Game"; seq=$(field seq)
/usr/bin/python3 -I "$here/game-state.py" confirm "$seq" "Race Game"; check "confirmed on screen at the same step: running" "$? $(field phase why)" "0 running 游戏已经在电脑屏幕上"
set_ launching "Race Game" watch "手表点了 Race Game"; seq=$(field seq)
set_ quit_failed "Race Game" pc "没能完全关掉"
/usr/bin/python3 -I "$here/game-state.py" confirm "$seq" "Race Game"; check "a quit's outcome written meanwhile is never overwritten" "$? $(field phase)" "1 quit_failed"
set_ ended "Race Game" watch "已关闭"
# A launch that stalled past 90 s and then starts after all: the record follows (running again, a new run).
g0=$(/usr/bin/python3 -I "$here/game-state.py" gen | cut -d' ' -f1)
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-aaa111 'Z:\g\Games\Xodus Nexus\.xodus-chain-7\race.exe'; r7=${pids[-1]}
check "a launch given up on that starts later: running" "$(field phase)" "running"
check "…as a new run (gen counts runs)" "$(( $(/usr/bin/python3 -I "$here/game-state.py" gen | cut -d' ' -f1) > g0 ))" "1"
kill "$r7"; sleep 0.3; get >/dev/null; sleep 5.2; get >/dev/null
# A quit mark left by a worker that died is stale: not a quit, even if its pid is taken by another process.
printf 'Race Game\n%s\n%s\n%s\n' "$(date +%s)" "$$" "1" > "$home/run/opencode-watch/game-cancelling"
/usr/bin/python3 -I "$here/game-state.py" quit-alive; check "a mark whose pid is now another process (start time differs): stale" "$?" "1"
rm -f "$home/run/opencode-watch/game-cancelling"
# A stop for a run that is over (the game was started again since): nothing written, nothing ended.
set_ launching "Race Game" watch "手表点了 Race Game"
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-aaa111 'Z:\g\Games\Xodus Nexus\.xodus-chain-8\race.exe'; r8=${pids[-1]}
ep=$(field epoch); gn=$(field gen); seq0=$(field seq)
/usr/bin/python3 -I "$here/game-state.py" is-run "$ep" "$gn" "Race Game"; check "is-run: the record's own run" "$?" "0"
/usr/bin/python3 -I "$here/game-state.py" is-run "$ep" "$((gn - 1))" "Race Game"; check "is-run: an older run is not it" "$?" "1"
OCW_NEXUS_LAUNCHER_PATTERN="^$home/never( |\$)" "$here/game-ctl.sh" stop nexus:Race-Game "Race Game" - "$ep" "$((gn - 1))" >/dev/null
kill -0 "$r8" 2>/dev/null; check "a stop for an older run ends nothing" "$?" "0"
check "…and writes nothing (the record still on the running game)" "$(field phase seq)" "running $seq0"
OCW_NEXUS_LAUNCHER_PATTERN="^$home/never( |\$)" "$here/game-ctl.sh" stop nexus:Race-Game "Race Game" - "$ep" "$gn" >/dev/null
kill -0 "$r8" 2>/dev/null; check "a stop for the run itself ends it" "$?" "1"
# Closed and started again on the PC between two looks: a new run by its launcher's run process (a stop for the old
# one is refused), never by the game's own programs coming and going inside one run.
spawn SteamAppId=4242 reaper; ra=${pids[-1]}; spawn SteamAppId=4242 'C:\city\city.exe'; ca=${pids[-1]}
check "a Steam game on the PC: running" "$(field phase app)" "running City Game"
ep=$(field epoch); g1=$(field gen)
kill "$ca"; spawn SteamAppId=4242 'C:\city\city-real.exe'; cb=${pids[-1]}
check "its program handed over inside the same run (same reaper): the same run" "$(field phase gen)" "running $g1"
kill "$ra" "$cb"; spawn SteamAppId=4242 reaper; rb=${pids[-1]}; spawn SteamAppId=4242 'C:\city\city.exe'; cc=${pids[-1]}
check "closed and opened again with no look between: a new run, said so" "$(field phase why) $(( $(field gen) > g1 ))" "running 又开了一局 1"
/usr/bin/python3 -I "$here/game-state.py" is-run "$ep" "$g1" "City Game"; check "…a stop meant for the old run is not this one" "$?" "1"
check "run-ids: the game's launcher run process now" "$(/usr/bin/python3 -I "$here/game-state.py" run-ids "City Game")" "$(pid_id $rb)"
g2=$(field gen)
kill "$rb" "$cc"; spawn SteamAppId=4242 reaper; rc=${pids[-1]}; spawn SteamAppId=4242 'C:\city\city.exe'; cd_=${pids[-1]}
/usr/bin/python3 -I "$here/game-state.py" is-run "$ep" "$g2" "City Game"; check "is-run looks first: closed and opened again with no read at all since, the old run is not it" "$?" "1"
kill "$rc" "$cd_"; sleep 0.3; get >/dev/null; sleep 5.2; get >/dev/null
# A quit while a launch's worker still runs (a GPU switch that stalled past the claim's 150 s): the quit waits for that
# worker to be gone (it may still start the game), never kills it, and is not over before.
sleep 3 & worker=$!; pids+=($worker)
printf '%s\n%s\n\n%s\n%s\n' "Race Game" "tok-old" "$(( $(cut -d. -f1 /proc/uptime) - 200 ))" "$(pid_id $worker)" > "$home/run/opencode-watch/game-launching"
set_ launching "Race Game" watch "手表点了 Race Game"
t0=$(cut -d. -f1 /proc/uptime)
OCW_NEXUS_LAUNCHER_PATTERN="^$home/never( |\$)" "$here/game-ctl.sh" stop nexus:Race-Game "Race Game" tok-old >/dev/null
t1=$(cut -d. -f1 /proc/uptime)
kill -0 "$worker" 2>/dev/null; check "a stalled launch's worker is waited for, never killed" "$? $(( t1 - t0 >= 3 ))" "1 1"
check "…the claim goes, and the quit is over only after it" "$([ -f "$home/run/opencode-watch/game-launching" ]; echo $?) $(field phase)" "1 ended"
# Signals go by process identity: a "pid:start" whose start time is not that process's is never signalled.
sleep 300 & victim=$!; pids+=($victim)
/usr/bin/python3 -I "$here/game-state.py" signal TERM "$victim:1" >/dev/null; sleep 0.2
kill -0 "$victim" 2>/dev/null; check "signal: a pid now another process (start time differs) is left alone" "$?" "0"
vid=$(pid_id $victim)
check "signal: that very process is signalled" "$(/usr/bin/python3 -I "$here/game-state.py" signal TERM "$vid")" "$vid"
# A launch a quit could not stop yet (its worker alive, its claim marked cancelled): said as uncertain while it can still
# start its game, a refused launch meanwhile does not replace that, and once it is over the record ends as usual.
sleep 300 & w9=$!; pids+=($w9)
printf '%s\n%s\n\n%s\n%s\n' "Race Game" "cancelled-t9" "$(cut -d. -f1 /proc/uptime)" "$(pid_id $w9)" > "$home/run/opencode-watch/game-launching"
set_ quit_failed "Race Game" pc "启动还没停下" launch; get >/dev/null; sleep 5.2
check "a launch that may still start stays uncertain (no game seen for 5 s)" "$(field phase cause)" "quit_failed launch"
set_ refused "City Game" pc "Race Game 的启动还没停下"
check "…a refused launch meanwhile is kept in the history only" "$(field phase app)" "quit_failed Race Game"
kill "$w9"; sleep 0.3; get >/dev/null; sleep 5.2
check "…its worker gone: ended" "$(field phase)" "ended"
rm -f "$home/run/opencode-watch/game-launching"
# A real quit through game-ctl.sh: quitting, then ended (written before its mark goes).
set_ launching "Race Game" watch "手表点了 Race Game"
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-aaa111 'Z:\g\Games\Xodus Nexus\.xodus-chain-2\race.exe'
check "running again" "$(field phase)" "running"
export OCW_NEXUS_LAUNCHER_PATTERN="^$home/never-there( |\$)"
"$here/game-ctl.sh" stop nexus:Race-Game "Race Game" - >/dev/null
check "退出 through game-ctl.sh: ended, by the watch, 已关闭" "$(field phase by why)" "ended watch 已关闭"
check "…its quitting step is in the history" "$(get | /usr/bin/python3 -I -c "import json,sys; print([e['phase'] for e in json.load(sys.stdin)['history']][-2:])")" "['quitting', 'ended']"
# Back to the local models (game-ctl.sh to-models), with a stand-in gpu-mode in the scratch home: refused while a game
# runs; with none, the idle Nexus launcher is closed and gpu-mode model is asked.
mkdir -p "$home/.local/bin"; printf '#!/bin/sh\necho "$*" >> "%s/gpu-calls"\n[ "$1" = status ] && echo "模式:      游戏"\nexit 0\n' "$home" > "$home/.local/bin/gpu-mode"
chmod +x "$home/.local/bin/gpu-mode"; touch "$home/run/gpu-mode.gaming"
spawn SteamAppId=4242 'C:\city\city.exe'; c9=${pids[-1]}
msg=$("$here/game-ctl.sh" to-models check); rc=$?
check "to-models refused while a game runs" "$msg $rc" "电脑上还开着 city.exe：先退出它 3"
kill "$c9"; sleep 0.3
"$home/fake/xodus-nexus.bin" 300 & pids+=($!); nx=${pids[-1]}
export OCW_NEXUS_LAUNCHER_PATTERN="^$home/fake/xodus-nexus\\.bin( |\$)"
"$here/game-ctl.sh" to-models; sleep 0.3
kill -0 "$nx" 2>/dev/null; check "to-models: the idle Nexus launcher closed, then gpu-mode model asked" "$? $(grep -c '^model' "$home/gpu-calls")" "1 1"
rm -f "$home/run/gpu-mode.gaming"; : > "$home/gpu-calls"
printf '#!/bin/sh\necho "$*" >> "%s/gpu-calls"\n[ "$1" = status ] && echo "模式:      模型"\nexit 0\n' "$home" > "$home/.local/bin/gpu-mode"
"$here/game-ctl.sh" to-models; check "to-models with the cards already on the models: nothing asked" "$(grep -c '^model' "$home/gpu-calls")" "0"
# A game the watch started, quit inside the game: once the record says it ended, the cards go back to the models.
printf '#!/bin/sh\necho "$*" >> "%s/gpu-calls"\n[ "$1" = status ] && echo "模式:      游戏"\nexit 0\n' "$home" > "$home/.local/bin/gpu-mode"
touch "$home/run/gpu-mode.gaming"; : > "$home/gpu-calls"
set_ launching "Race Game" watch "手表点了 Race Game"
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-aaa111 'Z:\g\Games\Xodus Nexus\.xodus-chain-9\race.exe'; r9=${pids[-1]}
check "a watch launch running" "$(field phase)" "running"
kill "$r9"; sleep 0.3; get >/dev/null; sleep 5.2
check "…quit inside the game: ended" "$(field phase)" "ended"
sleep 2; check "…and the cards go back to the local models (gpu-mode model asked once)" "$(grep -c '^model' "$home/gpu-calls")" "1"
spawn SteamAppId=4242 'C:\city\city.exe'; c10=${pids[-1]}; : > "$home/gpu-calls"
check "a game started on the PC itself" "$(field phase by)" "running pc"
kill "$c10"; sleep 0.3; get >/dev/null; sleep 5.2; get >/dev/null; sleep 2
check "…ended on the PC: the cards are left as they are" "$(grep -c '^model' "$home/gpu-calls")" "0"
# The hand-back is owed until done: kept in the record, cleared by a new launch, settled once the cards are back.
check "an owed hand-back is kept in the record" "$(field handback)" "pending"
set_ launching "Race Game" watch "手表点了 Race Game"
check "…a new launch means games again: no longer owed" "$(get | /usr/bin/python3 -I -c "import json,sys; print(json.load(sys.stdin).get('handback'))")" "None"
/usr/bin/python3 -I "$here/game-state.py" handback pending; rm -f "$home/run/gpu-mode.gaming"
printf '#!/bin/sh\n[ "$1" = status ] && echo "模式:      模型"\nexit 0\n' > "$home/.local/bin/gpu-mode"
"$here/game-ctl.sh" to-models
check "…and settled once the cards are with the models" "$(get | /usr/bin/python3 -I -c "import json,sys; print(json.load(sys.stdin).get('handback'))")" "None"
# A launch while a hand-back holds the switch: refused, said why.
exec 5>"$home/run/opencode-watch/gpu-switch.lock"; flock -n 5
OCW_NEXUS_LAUNCHER_PATTERN="^$home/never( |\$)" "$here/game-launch.sh" "City Game" game steam://rungameid/4242 >/dev/null 2>&1 5>&-
check "a launch during a hand-back is refused (said in the history; the launch going on stays the record's)" \
  "$(get | /usr/bin/python3 -I -c "import json,sys; d=json.load(sys.stdin); e=d['history'][-1]; print(d['phase'], e['phase'], e['why'])")" \
  "launching refused 显卡正在切回本地模型：等一会儿再开 City Game"
exec 5>&-
# A gpu-mode whose status cannot be read is no proof: an owed hand-back stays owed.
/usr/bin/python3 -I "$here/game-state.py" handback pending
printf '#!/bin/sh\nexit 1\n' > "$home/.local/bin/gpu-mode"
msg=$("$here/game-ctl.sh" to-models); rc=$?
check "to-models with an unreadable gpu-mode: not settled, said why" "$msg $rc $(field handback)" "显卡现在的用途查不清楚 3 pending"

# Games asked for during a hand-back: kept in the record, and not settled away when the models get the cards.
/usr/bin/python3 -I "$here/game-state.py" handback games
printf '#!/bin/sh\n[ "$1" = status ] && echo "模式:      模型"\nexit 0\n' > "$home/.local/bin/gpu-mode"
"$here/game-ctl.sh" to-models
check "games asked for during a switch stay wanted after the models got the cards" "$(field handback)" "games"
/usr/bin/python3 -I "$here/game-state.py" handback settled-games
check "…settled only once the cards are with games" "$(get | /usr/bin/python3 -I -c "import json,sys; print(json.load(sys.stdin).get('handback'))")" "None"
# Games chosen by the wearer during a run: its end (a quit's or the game's own) gives no automatic hand-back.
touch "$home/run/gpu-mode.gaming"; printf '#!/bin/sh\necho "$*" >> "%s/gpu-calls"\n[ "$1" = status ] && echo "模式:      游戏"\nexit 0\n' "$home" > "$home/.local/bin/gpu-mode"
set_ launching "Race Game" watch "手表点了 Race Game"
spawn WINE_APPLICATION_ID=xodus-nexus-game-dd-aaa111 'Z:\g\Games\Xodus Nexus\.xodus-chain-11\race.exe'; r11=${pids[-1]}
check "a watch run going" "$(field phase)" "running"
/usr/bin/python3 -I "$here/game-state.py" handback games; : > "$home/gpu-calls"
/usr/bin/python3 -I "$here/game-state.py" handback auto; check "a watch quit's hand-back gives way to the wearer's games choice" "$? $(field handback)" "1 games"
kill "$r11"; sleep 0.3; get >/dev/null; sleep 5.2; get >/dev/null; sleep 2
check "…and so does the game's own end" "$(field phase handback) $(grep -c '^model' "$home/gpu-calls")" "ended games 0"
/usr/bin/python3 -I "$here/game-state.py" handback clear
exit $fail
