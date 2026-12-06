#!/usr/bin/env bash
# game-launch.sh <app name> <gpu-mode command> [args] — what Sunshine runs for a game that needs the NVIDIA cards:
#   game-launch.sh "GTA V" game steam://rungameid/3240220     (Steam)
#   game-launch.sh "Forza Horizon 6" nexus                    (Nexus starts that game itself: --launch-game <its id>,
#                                                              from Nexus's own shortcut for the game of that name)
# The cards hold the local models until the wearer confirms on the watch: the game starts at once only when they are
# already given to games; otherwise only with the watch's confirmation for this very app, sent at most 60 s ago (the
# gateway's /watch/game/allow). The confirmation is claimed by an atomic rename, so one launch at most uses it.
# Without one nothing is stopped and nothing starts.
set -u
name=${1:?app name}; how=${2:?gpu-mode command}; shift 2
case $how in game|nexus) ;; *) echo "game-launch.sh: $how?" >&2; exit 2 ;; esac
RUN=${XDG_RUNTIME_DIR:-/run/user/$(id -u)}
# Seconds since boot (the uptime clock: never set back, unlike the wall clock): claim and confirmation ages use it.
up() { cut -d' ' -f1 /proc/uptime | cut -d. -f1; }
# Age in seconds of a file whose line <n> holds the uptime it was written at (its mtime, on the wall clock, if not).
age_of() { local t; t=$(sed -n "${2}p" "$1" 2>/dev/null); case $t in ''|*[!0-9]*) echo $(( $(date +%s) - $(stat -c %Y "$1") )) ;; *) echo $(( $(up) - t )) ;; esac; }
# The one record of what the game is doing (scripts/game-state.py): each step of this launch is written there.
state() { /usr/bin/python3 -I "$(dirname "$0")/game-state.py" set "$@" >/dev/null 2>&1 || true; }
# gpu-mode (optional, not part of this repo) hands the NVIDIA cards between local models and games. Without it there is
# nothing to hand over: the game starts at once through its own launcher (Steam, or Nexus at OCW_NEXUS_APP).
GPU=${OCW_GPU_MODE:-$HOME/.local/bin/gpu-mode}
if [ ! -x "$GPU" ] && [ "$how" = nexus ] && { [ -z "${OCW_NEXUS_APP:-}" ] || [ ! -x "$OCW_NEXUS_APP" ]; }; then
  notify-send -a opencode-watch "游戏没有启动" "没有 gpu-mode，也没有设置 OCW_NEXUS_APP（Nexus 启动器）" 2>/dev/null
  state refused "$name" pc "没有设置 Nexus 启动器（OCW_NEXUS_APP）"
  ( /usr/bin/python3 -I "$(dirname "$0")/sunshine-close.py" ) >/dev/null 2>&1 &
  exit 1
fi
# A Nexus game is started by Nexus itself, straight into the game (2026-11-30: opening the launcher alone left its page
# with the game's Play button on the screen and nothing started). Its id and Nexus profile come from the shortcut Nexus
# made for it; no such game in Nexus: nothing is opened.
if [ "$how" = nexus ] && [ $# -eq 0 ]; then
  found=$(/usr/bin/python3 -I "$(dirname "$0")/game-procs.py" nexus-game "$name") || found=""
  gid=${found%% *}; profile=${found#* }
  if [ -z "$found" ] || [ -z "$gid" ] || [ -z "$profile" ]; then
    notify-send -a opencode-watch "游戏没有启动" "Nexus 里找不到 $name" 2>/dev/null
    state refused "$name" pc "Nexus 里找不到 $name"
    ( /usr/bin/python3 -I "$(dirname "$0")/sunshine-close.py" ) >/dev/null 2>&1 &
    exit 1
  fi
  set -- --nexus-profile "$profile" --launch-game "$gid"
fi
# One game at a time on the PC: a Windows game (Proton, Wine, Nexus's games) already running means this one would run
# beside it (Sunshine's quit ends only a launcher, never the game it started). game-ctl.sh knows what counts.
running_game() { "$(dirname "$0")/game-ctl.sh" running; }
# Refused: say why on the PC, and end the stream Sunshine opened for this app (detached, so it keeps streaming
# otherwise; a session left for a game that never started would only be resumed, empty, by the next tap).
refuse() {
  [ -n "${1:-}" ] && notify-send -a opencode-watch "游戏没有启动" "$1" 2>/dev/null
  state refused "$name" pc "${1:-没有启动：电脑正忙，稍后再试}"
  ( exec 9>&- 6>&-; sleep 3; /usr/bin/python3 -I "$(dirname "$0")/sunshine-close.py" ) >/dev/null 2>&1 &
  exit 1
}
# A game being started holds the PC for a while (until its own process is up, which the check above then sees): a
# second launch meanwhile (Sunshine ended the first one's launcher) is refused too. Check and claim under one lock.
mkdir -p "$RUN/opencode-watch"
RES=$RUN/opencode-watch/game-launching
# Not while the cards are being handed back to the local models (game-ctl.sh to-models holds this lock through it);
# held until this launch's claim is written, so a hand-back that starts after sees it and leaves the cards alone.
exec 6>"$RUN/opencode-watch/gpu-switch.lock"
flock -n 6 || refuse "显卡正在切回本地模型：等一会儿再开 $name"
exec 9>"$RUN/opencode-watch/game-launch.lock"
flock -w 5 9 || refuse ""
mine=""
# A quit still cancelling a launch (game-ctl.sh stop): nothing starts until it is done.
CANCEL=$RUN/opencode-watch/game-cancelling
if [ -f "$CANCEL" ] && /usr/bin/python3 -I "$(dirname "$0")/game-state.py" quit-alive 2>/dev/null; then     # its worker still at work (that very process)
  refuse "$(sed -n 1p "$CANCEL") 正在关闭：稍等一下再开 $name"
fi
# A claim's worker (line 5, "pid:start") still that very process: its launch can still start its game, whatever the
# claim's age (a GPU switch can take minutes), so the claim still holds the PC.
# (Also a claim marked cancelled whose quit, line 6, still watches what that launch may yet start.)
is_proc() { local s; case $1 in [0-9]*:[0-9]*) ;; *) return 1 ;; esac; s=$(awk '{sub(/.*\) /,""); print $20}' "/proc/${1%%:*}/stat" 2>/dev/null); [ "${1%%:*}:$s" = "$1" ]; }
claim_worker_alive() {
  is_proc "$(sed -n 5p "$RES" 2>/dev/null)" && return 0
  case $(sed -n 2p "$RES" 2>/dev/null) in cancelled-*) is_proc "$(sed -n 6p "$RES" 2>/dev/null)" ;; *) return 1 ;; esac
}
# A claim whose game came up and is gone again (closed on the PC) no longer holds it (one whose worker, or the quit
# watching it, still lives does: that launch can still start something).
if [ -f "$RES" ] && [ "$(sed -n 3p "$RES")" = up ] && ! claim_worker_alive; then
  running_game >/dev/null; [ $? -eq 1 ] && rm -f "$RES"     # only when the scan worked and found none (3: not known)
fi
if [ -f "$RES" ] && { [ "$(age_of "$RES" 4)" -lt 150 ] || claim_worker_alive; }; then
  was=$(head -n 1 "$RES" | head -c 200)
  # A launch a quit could not stop yet (its claim marked cancelled): nothing starts until it is over.
  case $(sed -n 2p "$RES") in cancelled-*) refuse "$was 的启动还没停下：稍后再开 $name" ;; esac
  # Any launch still starting holds the PC, the same game's too (its launcher is not run twice; Sunshine runs this
  # detached, so the stream itself goes on and shows the game coming up).
  if [ "$was" != "$name" ]; then refuse "$was 还在启动：等它开起来（或关掉它）再开 $name"; fi
  exit 1                 # the same game already starting: its stream shows it coming up
fi
other=$(running_game); seen=$?
if [ $seen -eq 0 ]; then
  refuse "电脑上还开着 $other：先关掉它，再开 $name"
elif [ $seen -ne 1 ]; then
  refuse "电脑上正在运行的游戏查不清楚：稍后再试 $name"           # the scan failed: nothing starts on a guess
fi
# A launcher still preparing a game (started in Steam or Nexus itself, or one whose preparing outlasts a claim): that
# game is on its way, so this one would run beside it.
"$(dirname "$0")/game-ctl.sh" preparing >/dev/null; prep=$?
if [ $prep -eq 0 ]; then
  refuse "电脑上有游戏正在启动：等它开起来（或关掉它）再开 $name"
elif [ $prep -ne 1 ]; then
  refuse "电脑上正在启动的游戏查不清楚：稍后再试 $name"
fi
# Nothing preparing: the running scan once more (a game may have come up between the two scans).
other=$(running_game); seen=$?
if [ $seen -eq 0 ]; then refuse "电脑上还开着 $other：先关掉它，再开 $name"
elif [ $seen -ne 1 ]; then refuse "电脑上正在运行的游戏查不清楚：稍后再试 $name"; fi
# A Nexus launcher left stuck by a quit ("still finishing cleanup": it refuses every launch) is closed first, so this
# launch starts a fresh one; one that will not close: said, and nothing starts.
if [ "$how" = nexus ] && [ "$(/usr/bin/python3 -I "$(dirname "$0")/game-state.py" owed 2>/dev/null)" = launcher ]; then
  # Only those very stuck processes (pid and start time recorded by the quit), never a Nexus opened since.
  # As "pid:start": every signal only to a process that is still that very one (a pid reused meanwhile is not).
  stuck=$(/usr/bin/python3 -I "$(dirname "$0")/game-state.py" owed-ids 2>/dev/null)
  alive_ids() { local i s; for i in "$@"; do s=$(awk '{sub(/.*\) /,""); print $20}' "/proc/${i%%:*}/stat" 2>/dev/null); [ "${i%%:*}:$s" = "$i" ] && printf '%s ' "$i"; done; }
  signal_ids() { local sig=$1; shift; /usr/bin/python3 -I "$(dirname "$0")/game-state.py" signal "$sig" "$@" >/dev/null 2>&1; }
  if [ -n "${stuck// /}" ]; then
    signal_ids TERM $stuck
    for _ in $(seq 20); do [ -z "$(alive_ids $stuck)" ] && break; sleep 0.5; done
    signal_ids KILL $stuck; sleep 0.5
    [ -n "$(alive_ids $stuck)" ] && refuse "Nexus 启动器卡住了，关不掉：请在电脑上关掉 Nexus 再开 $name"
  fi
  /usr/bin/python3 -I "$(dirname "$0")/game-state.py" paid >/dev/null 2>&1
fi
mine="$$-$(date +%s%N)"
# name, token, (up), uptime at claim, and this launch worker as a process (pid:start: it becomes gpu-mode, same pid),
# so a quit can tell when this launch can no longer start anything.
printf '%s\n%s\n\n%s\n%s\n' "$name" "$mine" "$(up)" "$$:$(awk '{sub(/.*\) /,""); print $20}' /proc/$$/stat)" > "$RES"
state launching "$name" watch "手表点了 $name"
exec 9>&- 6>&-                # the claim is the file; the lock was only for checking and claiming at once
ALLOW=$RUN/opencode-watch/game-allow
if [ -x "$GPU" ]; then
  mode=$("$GPU" status 2>/dev/null | sed -n 's/^模式:[[:space:]]*//p' | head -1)
else
  mode=none
fi
# Right before starting: this launch is still its claim's and no quit is cancelling it (a quit confirmed while the
# checks above took their time); else nothing starts. (A quit after this point watches this very process.)
go() {
  if [ "$(sed -n 2p "$RES" 2>/dev/null)" != "$mine" ] || /usr/bin/python3 -I "$(dirname "$0")/game-state.py" quit-alive 2>/dev/null; then
    refuse "启动前已被取消：$name 没有开"
  fi
  [ "$mode" = none ] || exec "$GPU" "$how" "$@"
  case $how in
    game) exec steam "$@" ;;
    nexus) cd "$(dirname "$OCW_NEXUS_APP")" && exec "$OCW_NEXUS_APP" --no-sandbox "$@" ;;   # checked at the top
  esac
}
case $mode in none|*游戏*) go "$@" ;; esac
claim=$ALLOW.$$
if mv "$ALLOW" "$claim" 2>/dev/null; then
  age=$(age_of "$claim" 2)
  for_app=$(sed -n 1p "$claim" | head -c 200)
  rm -f "$claim"
  if [ "$age" -le 60 ] && [ "$for_app" = "$name" ]; then go "$@"; fi
fi
# Nothing starts: this launch's own claim (only that one, checked under the lock) is given up.
if [ -n "$mine" ]; then
  exec 9>"$RUN/opencode-watch/game-launch.lock"
  if flock -w 5 9 && [ "$(sed -n 2p "$RES" 2>/dev/null)" = "$mine" ]; then rm -f "$RES"; fi
  exec 9>&-
fi
refuse "显卡还在跑本地模型：请在手表上确认切到游戏模式"
