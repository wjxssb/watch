#!/usr/bin/env bash
# game-ctl.sh running | stop <game>  — the Windows game on the PC (Proton, Wine, Nexus's games), one at a time.
#   running        prints the program name of a game running now (exit 0), or nothing (exit 1): any game counts;
#                  exit 3 when the process scan itself failed
#   has <game>     exit 0 when that game (steam:<appid> | nexus) has a process running
#   pids <game>    the process ids of that game's Windows side, one per line
#   stop <game> [name] [token]   ends that game only (and cancels the launch of <name> still in its claim's life): <game> is steam:<appid> (every process Steam started for that app: the
#                  SteamAppId in its environment) or nexus (the games under Nexus's games folder). Cancels
#                  a game still starting to appear (as long as a launch claim lasts, 150 s); a running game's own programs first,
#                  then up to 30 s for its launcher to finish (saves), then what is left: TERM, 5 s, KILL, each time
#                  only processes that are still that game. Steam and the Nexus launcher stay. Prints what was ended.
#   to-models [check]  the NVIDIA cards back to the local models after games (gpu-mode's game mode): only while no game
#                  runs, is being prepared or started, and no quit is at work; then the idle Nexus launcher is closed and
#                  `gpu-mode model` closes Steam (gracefully) and starts the models. With "check": only whether it may
#                  (exit 0), else the reason (exit 3). Exit 0 at once when the cards are not given to games.
set -u
HELPERS='xalia.exe|services.exe|winedevice.exe|plugplay.exe|explorer.exe|rpcss.exe|svchost.exe|tabtip.exe|conhost.exe|steam.exe|start.exe|wineboot.exe|winemenubuilder.exe|steamwebhelper.exe|steamservice.exe|rundll32.exe|cmd.exe'
RUN=${XDG_RUNTIME_DIR:-/run/user/$(id -u)}
# Seconds since boot (the uptime clock: never set back, unlike the wall clock): deadlines use it.
up() { cut -d' ' -f1 /proc/uptime | cut -d. -f1; }

HERE=$(dirname "$(readlink -f "$0")")
# The process scan itself (game-procs.py: one process; the shell loop forked programs per process, 0.4-0.6 s a call).
# "pid name" of each running game program (a .exe that is not one of Wine's or Steam's own helpers): any game.
games() { /usr/bin/python3 -I "$HERE/game-procs.py" games; }

# "pid name" of every process of one game (its whole tree, Wine's helpers for it included).
of_game() { /usr/bin/python3 -I "$HERE/game-procs.py" of "$1"; }
# A process as "pid:start" ("" when gone); those of a list still that very process; a signal to each of those only.
proc_id() { local s; s=$(awk '{sub(/.*\) /,""); print $20}' "/proc/$1/stat" 2>/dev/null) && [ -n "$s" ] && echo "$1:$s"; }
alive_ids() { local i; for i in "$@"; do [ "$(proc_id "${i%%:*}")" = "$i" ] && printf '%s ' "$i"; done; }
signal_ids() { local sig=$1; shift; /usr/bin/python3 -I "$HERE/game-state.py" signal "$sig" "$@" >/dev/null 2>&1; }

case ${1:-} in
  running)
    # Exit 1 only when the scan worked and found none; a scan that failed is 3 (not known: never "no game").
    all=$(games); scanned=$?
    first=$(printf '%s\n' "$all" | head -n 1)
    if [ -z "$first" ]; then [ "$scanned" -eq 0 ] && exit 1; exit 3; fi
    printf '%s\n' "${first#* }"
    ;;
  preparing)
    # A launcher preparing a game (no program of its own yet): exit 0 and what it is; 1 none; 3 not known.
    found=$(/usr/bin/python3 -I "$HERE/game-procs.py" preparing); rc=$?
    [ -n "$found" ] && { printf '%s\n' "$found" | head -n 1 | sed 's/^[0-9]* //'; exit 0; }
    [ "$rc" -eq 0 ] && exit 1
    exit 3
    ;;
  mark-up)
    # The claimed game is up: the claim stays (a quit can still cancel that launch until it ends) but says so, and no
    # longer counts as a launch still starting.
    claim=$RUN/opencode-watch/game-launching
    exec 9>"$RUN/opencode-watch/game-launch.lock"
    if flock -w 5 9 && [ -f "$claim" ] && [ "$(sed -n 1p "$claim")" = "${2:-}" ] && [ -z "$(sed -n 3p "$claim")" ]; then
      { sed -n 1,2p "$claim"; echo up; sed -n '4,$p' "$claim"; } > "$claim.new" && touch -r "$claim" "$claim.new" && mv "$claim.new" "$claim"
    fi
    ;;
  token)
    claim=$RUN/opencode-watch/game-launching
    if [ -f "$claim" ] && [ "$(sed -n 1p "$claim")" = "${2:-}" ]; then sed -n 2p "$claim"; else echo -; fi
    ;;
  pids)
    # Exit 3 when the scan failed (what it found is still printed).
    case ${2:-} in steam:[0-9]*|nexus|nexus:*) found=$(of_game "$2"); rc=$?; [ -n "$found" ] && printf '%s\n' "$found" | cut -d' ' -f1; exit $rc ;; *) exit 2 ;; esac
    ;;
  has)
    # 0: running; 1: the scan worked and found none; 3: the scan failed and found none (not known).
    case ${2:-} in steam:[0-9]*|nexus|nexus:*) ;; *) exit 2 ;; esac
    # Its own program (a .exe that is not Wine's or Steam's helper), not a launcher still preparing it: a game counts as
    # up only once it really runs (the launch claim stands for it until then).
    found=$(of_game "$2"); scanned=$?
    printf '%s\n' "$found" | sed 's/^[0-9]* //' | tr 'A-Z' 'a-z' | grep -E '\.exe$' | grep -qvxE "$HELPERS" && exit 0
    [ "$scanned" -eq 0 ] && exit 1
    exit 3
    ;;
  to-models)
    # The user, 2026-11-30: after quitting GTA V or Forza on the watch the cards stayed with the games (Steam and
    # Nexus stay open after their game, and gpu-mode gives the cards back only once both are closed), so the local
    # model never came back. Games and the models are switched on the watch, either way, at any time.
    GPU=${OCW_GPU_MODE:-$HOME/.local/bin/gpu-mode}
    [ -x "$GPU" ] || { echo "没有 gpu-mode"; exit 3; }
    mkdir -p "$RUN/opencode-watch"
    # One switch at a time, and no launch while it is under way: game-launch.sh takes this lock while it checks and
    # claims; this one holds it through the whole hand-back (until gpu-mode model is done).
    exec 7>"$RUN/opencode-watch/gpu-switch.lock"
    flock -n 7 || { echo "正在切换显卡"; exit 3; }
    mode=$("$GPU" status 2>/dev/null | sed -n 's/^模式:[[:space:]]*//p' | head -1)
    if ! [ -e "$RUN/gpu-mode.gaming" ]; then
      case $mode in
        *游戏*) ;;
        *模型*)
          # The cards are with the models already (said so by gpu-mode itself): a hand-back still owed is settled.
          [ "${2:-}" = check ] || /usr/bin/python3 -I "$HERE/game-state.py" handback settled >/dev/null 2>&1
          exit 0 ;;
        *) echo "显卡现在的用途查不清楚"; exit 3 ;;      # (not proof of anything: an owed hand-back stays owed)
      esac
    fi
    busy() {
      local claim=$RUN/opencode-watch/game-launching c
      if [ -f "$claim" ]; then
        c=$(sed -n 4p "$claim"); case $c in ''|*[!0-9]*) c=0 ;; esac
        if [ $(( $(up) - c )) -lt 150 ] && [ "$(sed -n 3p "$claim")" != up ]; then echo "$(sed -n 1p "$claim") 正在启动"; return 0; fi
        [ -n "$(alive_ids "$(sed -n 5p "$claim")")" ] && { echo "$(sed -n 1p "$claim") 正在启动"; return 0; }
      fi
      /usr/bin/python3 -I "$HERE/game-state.py" quit-alive 2>/dev/null && { echo "游戏正在关闭"; return 0; }
      local g; g=$("$0" running); case $? in 0) echo "电脑上还开着 $g：先退出它"; return 0 ;; 1) ;; *) echo "电脑上的游戏查不清楚"; return 0 ;; esac
      "$0" preparing >/dev/null; case $? in 0) echo "电脑上有游戏正在启动"; return 0 ;; 1) ;; *) echo "电脑上的游戏查不清楚"; return 0 ;; esac
      return 1
    }
    busy && exit 3
    [ "${2:-}" = check ] && exit 0
    # The Nexus launcher with no game (gpu-mode never closes it, and keeps the cards while it runs): closed, TERM then
    # KILL after 15 s, each signal only to that very process. Steam is left to gpu-mode (its own graceful shutdown).
    pat=${OCW_NEXUS_LAUNCHER_PATTERN:-'^[^ ]*/xodus-nexus\.bin( |$)'}
    ids=""; for p in $(pgrep -u "$(id -u)" -f "$pat"); do ids="$ids $(proc_id "$p")"; done
    if [ -n "${ids// /}" ]; then
      signal_ids TERM $ids
      for _ in $(seq 30); do [ -z "$(alive_ids $ids)" ] && break; sleep 0.5; done
      signal_ids KILL $ids
    fi
    busy && exit 3          # (a game tapped meanwhile: it keeps the cards)
    # Held here until gpu-mode is done, never passed on (Steam's shutdown helper and the services would keep it).
    "$GPU" model 7>&-
    ;;
  stop)
    want=${2:-}; name=${3:-}; admitted=${4:--}       # the token of the launch there when the quit was confirmed (- none)
    run_epoch=${5:-}; run_gen=${6:-}                 # the run the wearer confirmed (the game record's epoch and gen)
    case $want in steam:[0-9]*|nexus|nexus:*) ;; *) echo "game-ctl.sh stop steam:<appid>|nexus [name]" >&2; exit 2 ;; esac
    claim=$RUN/opencode-watch/game-launching
    cancel=$RUN/opencode-watch/game-cancelling
    lock=$RUN/opencode-watch/game-launch.lock
    mkdir -p "$RUN/opencode-watch"
    # Not the run the wearer confirmed (it ended, and the game was started again): nothing is written, nothing ends.
    # Bound to that run's launcher processes ("pid:start": Steam's reaper, Nexus's xodus-cli run) from the very scan the
    # run was checked on: before every signal, a game whose run processes are all others is a new run (closed and opened
    # again on the PC meanwhile), never this quit's to end. (Without a run named, as on the PC: those running now.)
    bound=""; other_run=""
    # A quit already watching a launch it could not stop yet (its claim marked cancelled, line 6 that quit): it ends
    # what that launch starts and writes the outcome; this one adds nothing (nor a "quitting" it would never settle).
    if [ -n "$name" ] && [ "$(sed -n 1p "$claim" 2>/dev/null)" = "$name" ]; then
      case $(sed -n 2p "$claim" 2>/dev/null) in cancelled-*)
        [ -n "$(alive_ids "$(sed -n 6p "$claim" 2>/dev/null)")" ] && exit 0 ;;
      esac
    fi
    if [ -n "$run_gen" ]; then
      # (A scan that could not tell is tried again; still not: this quit ends nothing and says so, never guessing.)
      for _ in 1 2 3; do
        bound=$(/usr/bin/python3 -I "$HERE/game-state.py" is-run "$run_epoch" "$run_gen" "$name" 2>/dev/null); rc=$?
        [ $rc -ne 3 ] && break; sleep 1
      done
      [ $rc -eq 1 ] && exit 0
      if [ $rc -ne 0 ]; then
        /usr/bin/python3 -I "$HERE/game-state.py" set quit_failed "$name" pc "电脑上的游戏查不清楚，没有关：请再试一次" >/dev/null 2>&1
        exit 5
      fi
    elif [ -n "$name" ]; then
      bound=$(/usr/bin/python3 -I "$HERE/game-state.py" run-ids "$name" 2>/dev/null)
    fi
    # Seen as closing from the moment it is asked, also while it waits for another quit to finish (the watch judges a
    # quit only once its mark is gone, and reads its outcome then).
    # A live mark of a quit already at work is left to it (its own outcome is judged on it); one game runs at a time,
    # so a quit waiting behind it is for that same game.
    exec 9>"$lock"
    # The mark names this worker as a process (pid and its start time): a mark whose process is gone, or is another
    # process now (a reused pid), is stale (scripts/game-state.py quit-alive).
    self_start=$(awk '{sub(/.*\) /,""); print $20}' /proc/$$/stat)
    if flock -w 5 9 && ! /usr/bin/python3 -I "$HERE/game-state.py" quit-alive 2>/dev/null; then
      printf '%s\n%s\n%s\n%s\n' "$name" "$(up)" "$$" "$self_start" > "$cancel"
    fi
    exec 9>&-
    rm -f "$RUN/opencode-watch/game-quit-failed"
    # The one record (scripts/game-state.py): this quit, from now, and how it ended (written before its mark goes).
    state() { /usr/bin/python3 -I "$HERE/game-state.py" set "$@" >/dev/null 2>&1 || true; }
    # A retry of a quit that left the Nexus launcher stuck: closing that launcher is still owed (read before this quit's
    # own step replaces the failed one).
    owed=$(/usr/bin/python3 -I "$HERE/game-state.py" owed 2>/dev/null)
    state quitting "${name:-$want}" watch "正在关闭"
    # One quit at a time (a second waits for the first): each owns the quit-in-progress mark for its whole run.
    exec 8>"$RUN/opencode-watch/game-stop.lock"; flock 8
    # A Nexus game by name is resolved once, here, to its (profile, game) ids: it stays that game for the whole quit,
    # even if Nexus's shortcut for it goes meanwhile.
    case $want in nexus:*)
      key=$(/usr/bin/python3 -I "$HERE/game-procs.py" nexus-key "${want#nexus:}") && [ -n "$key" ] && want="nexus-id:$key:${want#nexus:}" ;;
    esac

    # Under the launch lock, at once: the launch of this game still in its claim's life (its token and deadline), and
    # a mark that a quit is cancelling it (game-launch.sh refuses to start this game again until it is done).
    token=""; until=$(up)
    exec 9>"$lock"; flock -w 5 9 || exit 4
    # The run the wearer confirmed is still the record's (checked under the launch lock, so no launch slips between):
    # a stop that arrives after that run ended and the game was started again ends nothing.
    rc=0; [ -n "$run_gen" ] && { /usr/bin/python3 -I "$HERE/game-state.py" is-run "$run_epoch" "$run_gen" "$name" >/dev/null 2>&1; rc=$?; }
    if [ $rc -eq 1 ]; then
      # (A new run began in the moment since the first check: this quit steps back; its mark goes, and the record is
      # brought back in line with what runs by the reconciler.)
      [ "$(sed -n 3p "$cancel" 2>/dev/null)" = "$$" ] && rm -f "$cancel"
      exit 0
    fi
    # A launch of this game other than the one there when the quit was confirmed is a new one (begun since, perhaps
    # while this quit waited for another): never this quit's to end.
    if [ -n "$name" ] && [ -f "$claim" ] && [ "$(sed -n 1p "$claim")" = "$name" ] && [ "$(sed -n 2p "$claim")" != "$admitted" ]; then
      # The record goes back to that newer launch (this quit's own step was written before it was known).
      state launching "$name" watch "又点开了 $name：这次关闭不作数"
      [ "$(sed -n 3p "$cancel" 2>/dev/null)" = "$$" ] && rm -f "$cancel"
      exit 0
    fi
    if [ -n "$name" ] && [ -f "$claim" ] && [ "$(sed -n 1p "$claim")" = "$name" ]; then
      # 150 s from the claim, on the uptime clock (its line 4; a claim without it: its mtime, converted).
      cu=$(sed -n 4p "$claim")
      case $cu in ''|*[!0-9]*) cu=$(( $(up) - ($(date +%s) - $(stat -c %Y "$claim")) )) ;; esac
      deadline=$(( cu + 150 ))
      # Its token whatever its age: a launch older than its 150 s whose worker still lives (a GPU switch that stalled)
      # can still start the game, so it is watched below all the same.
      token=$(sed -n 2p "$claim")
      # A launch whose game already came up (line 3) has handed over: nothing more of it to wait for.
      [ "$deadline" -gt "$(up)" ] && [ "$(sed -n 3p "$claim")" != up ] && until=$deadline
    fi
    printf '%s\n%s\n%s\n%s\n' "$name" "$until" "$$" "$self_start" > "$cancel"      # held while this worker lives
    exec 9>&-
    # A scan that failed (exit 3) is never "nothing left": what it found is still ended, and the wait goes on.
    # The game's own programs: the .exe processes of it that are not Wine's or Steam's helpers ("pid name" lines in).
    own_programs() { grep -E '\.[eE][xX][eE]$' | awk -v h="^($HELPERS)\$" '{n=$0; sub(/^[0-9]+ /,"",n); if (tolower(n) !~ h) print $1}'; }
    # Its launcher's chain was ended by force (Nexus's run cut short): Nexus then holds the game as "still finishing
    # cleanup" and refuses every new launch until it starts afresh (2026-11-30), so the Nexus launcher is closed too
    # (the next launch starts it again). Only for a Nexus game; Steam is never closed.
    forced_chain=""; graced=" "; rounds=0
    owed_close=""; stuck_ids=""
    case $want in nexus*) [ "$owed" = launcher ] && owed_close=1 ;; esac
    # The game's own programs not yet ended the graceful way (a bootstrap .exe may start the game's .exe after it got
    # its TERM: that one gets its own), while rounds are left (3 at most: the quit stays bounded).
    # Gone for good: a second empty scan 3 s after the first (a program handed over late is seen, not missed).
    quiet() { sleep 3; local again; again=$(of_game "$want") && [ -z "$again" ]; }
    new_own() { [ "$rounds" -lt 3 ] || return 0; own_programs | while read -r p; do case "$graced" in *" $p "*) ;; *) echo "$p" ;; esac; done; }
    # 0: closed or nothing to close; 1: still there, or could not be checked.
    close_nexus_if_forced() {
      case $want in nexus*) ;; *) return 0 ;; esac
      [ -n "$forced_chain" ] || [ -n "$owed_close" ] || return 0
      # The launcher itself only: a process whose program (its first word) is …/xodus-nexus.bin.
      local pat=${OCW_NEXUS_LAUNCHER_PATTERN:-'^[^ ]*/xodus-nexus\.bin( |$)'}     # (the tests give their own stand-in's)
      # Two reasons, each with its own targets: an earlier quit's owed close (only those very stuck processes, never a
      # launcher opened since), and this quit's own forced run (the launcher running now).
      # As "pid:start", and every signal only to a process that is still that very one (a pid reused meanwhile is not).
      local targets="" p
      [ -n "$owed_close" ] && targets="$targets $(/usr/bin/python3 -I "$HERE/game-state.py" owed-ids 2>/dev/null)"
      [ -n "$forced_chain" ] && for p in $(pgrep -u "$(id -u)" -f "$pat"); do targets="$targets $(proc_id "$p")"; done
      targets=$(printf '%s\n' $targets | grep -E '^[0-9]+:[0-9]+$' | sort -u | tr '\n' ' ')
      [ -n "${targets// /}" ] || return 0
      signal_ids TERM $targets
      for _ in $(seq 20); do [ -z "$(alive_ids $targets)" ] && return 0; sleep 0.5; done
      signal_ids KILL $targets
      for _ in 1 2 3 4; do sleep 0.5; [ -z "$(alive_ids $targets)" ] && return 0; done
      stuck_ids=$(alive_ids $targets)
      return 1
    }
    # Ended as its launcher expects (2026-11-30: Forza's run cut short by force left Nexus stuck, and a launcher saves
    # to the cloud on the way out): the game's own programs first, then up to 30 s for the launcher to finish by itself
    # (saves, presence), and only what is left after that by force (TERM, 5 s, KILL). A game still being prepared (no
    # program of its own yet) is a launch being cancelled: its chain is ended at once. The graceful way is taken the first
    # time the game's own program is seen, in whichever call (also one that came up while a launch was being cancelled).
    # A scan that failed (exit 3) is never "nothing left": what it found is still ended, and the wait goes on.
    # Whether the game now runs as another run than the one bound (its run processes all different); the bound set
    # grows with run processes seen beside one of it. Once another run is seen, this quit ends nothing more.
    # A quit bound to no run process (its game had none when confirmed: a launch not yet handed over, or a game with
    # no launcher process): run processes appearing later are taken as its own only while it cancels that launch (its
    # token); otherwise they are a run begun since, not this quit's.
    is_other_run() {
      [ -n "$other_run" ] && return 0
      local now i
      now=$(/usr/bin/python3 -I "$HERE/game-state.py" run-ids "$name" 2>/dev/null) || return 1
      [ -n "$now" ] || return 1
      if [ -z "${bound// /}" ]; then
        [ -n "$token" ] && { bound=$now; return 1; }
        other_run=1; return 0
      fi
      for i in $now; do case " $bound " in *" $i "*) bound="$bound $now"; return 1 ;; esac; done
      other_run=1; return 0
    }
    # Signals by process identity: "pid name" lines in, each as "pid:start" right away, signalled through a pidfd only
    # while still that very process (a pid reused meanwhile is never signalled).
    sig_list() { local sig=$1; /usr/bin/python3 -I "$HERE/game-state.py" signal "$sig" $(cut -d' ' -f1 | while read -r p; do proc_id "$p"; done) >/dev/null 2>&1; }
    end_them() {
      local list rc own
      is_other_run && return 0
      list=$(of_game "$want"); rc=$?
      [ -n "$list" ] || return $(( rc == 0 ? 1 : 2 ))
      printf '%s\n' "$list" | cut -d' ' -f2- | sort -u
      own=$(printf '%s\n' "$list" | new_own)
      if [ -n "$own" ]; then
        rounds=$(( rounds + 1 )); graced="$graced$(printf '%s ' $own)"
        is_other_run && return 0
        printf '%s\n' "$own" | sig_list TERM
        for _ in $(seq 20); do          # its own programs gone (10 s at most; a new one started meanwhile: its turn next) …
          sleep 0.5
          left=$(of_game "$want") && [ -z "$(printf '%s\n' "$left" | own_programs)" ] && break
          [ -n "$(printf '%s\n' "$left" | new_own)" ] && { end_them; return $?; }
        done
        for _ in $(seq 60); do          # … then the launcher finishes by itself (30 s at most)
          left=$(of_game "$want") && [ -z "$left" ] && quiet && return 0
          [ -n "$(printf '%s\n' "$left" | new_own)" ] && { end_them; return $?; }    # a program of it came up: its turn
          sleep 0.5
        done
      fi
      list=$(of_game "$want")
      # The game's own program among what is about to be ended (it came up since the first look): the graceful way.
      if [ -n "$(printf '%s\n' "$list" | new_own)" ]; then end_them; return $?; fi
      is_other_run && return 0
      printf '%s\n' "$list" | grep -qE ' (xodus-cli|reaper)$' && forced_chain=1
      printf '%s\n' "$list" | sig_list TERM
      # 5 s to close by itself (Wine's own helpers never answer TERM; a quit waited 15 s on them, 2026-11-30).
      for _ in $(seq 10); do
        sleep 0.5
        left=$(of_game "$want") && [ -z "$left" ] && return 0
      done
      list=$(of_game "$want")
      # Its own program came up meanwhile (a launch that was being cancelled got there): the graceful way first.
      if [ -n "$(printf '%s\n' "$list" | new_own)" ]; then end_them; return $?; fi
      is_other_run && return 0
      printf '%s\n' "$list" | grep -qE ' (xodus-cli|reaper)$' && forced_chain=1
      printf '%s\n' "$list" | sig_list KILL     # still that game: made to close
      # Done only on a scan that worked and found nothing left (a failed scan or a survivor: not done).
      for _ in 1 2 3 4 5 6; do sleep 0.5; left=$(of_game "$want") && [ -z "$left" ] && return 0; done
      return 2
    }
    end_them
    # Until that launch can no longer produce a process; never past a newer launch replacing its claim. Its worker (the
    # claim's line 5: game-launch.sh, then gpu-mode, one pid) still alive may still start the game (a GPU switch can take
    # minutes): watched until it is gone (10 minutes at most), then 30 s more for what it handed over to appear. It is
    # never killed: a GPU switch cut off midway could leave the local models stopped.
    worker=""; [ -n "$token" ] && worker=$(sed -n 5p "$claim" 2>/dev/null)
    worker_alive() {
      [ -n "$worker" ] || return 1
      local p=${worker%%:*} s=${worker#*:}
      [ "$(awk '{sub(/.*\) /,""); print $20}' /proc/$p/stat 2>/dev/null)" = "$s" ]
    }
    # A worker already gone: at most 30 s more for what it handed over (never the claim's whole 150 s).
    if [ -n "$worker" ] && ! worker_alive; then
      worker=""; [ "$until" -gt $(( $(up) + 30 )) ] && until=$(( $(up) + 30 ))
    fi
    cap=$(( $(up) + 600 ))
    while [ -z "$other_run" ] && { [ "$(up)" -lt "$until" ] || { worker_alive && [ "$(up)" -lt "$cap" ]; }; }; do
      [ -n "$token" ] && [ -f "$claim" ] && [ "$(sed -n 2p "$claim")" != "$token" ] && break
      sleep 1; end_them >/dev/null
      if [ -n "$worker" ] && ! worker_alive; then
        worker=""; until=$(( $(up) + 30 ))     # gone: 30 s from now for what it handed over, no more, no less
      fi
    done
    # Still alive after 10 minutes: it may yet start the game, so this quit is not said to be done (the record follows
    # whatever happens: a game that comes up later is running again).
    launch_pending=""; worker_alive && launch_pending=1
    # The outcome, from the end only: done when a scan works and finds nothing of the game (whatever happened on the
    # way); else ended again and looked at again for 10 s, and if still not, not done.
    out=2
    for _ in $(seq 10); do
      [ -n "$other_run" ] && break
      left=$(of_game "$want") && [ -z "$left" ] && quiet && { out=0; break; }
      end_them >/dev/null; sleep 1
    done
    if [ -n "$other_run" ]; then
      # The game was closed and opened again on the PC meanwhile: that new run is not this quit's. Nothing is said
      # about it here beyond that it is a new run (the record follows it); only this quit's own claim and mark go.
      /usr/bin/python3 -I "$HERE/game-state.py" new-run "$name" >/dev/null 2>&1
      exec 9>"$lock"
      if flock -w 5 9; then
        [ -n "$token" ] && [ "$(sed -n 2p "$claim" 2>/dev/null)" = "$token" ] && rm -f "$claim"
        [ "$(sed -n 3p "$cancel" 2>/dev/null)" = "$$" ] && rm -f "$cancel"
      fi
      exit 0
    fi
    [ -n "$launch_pending" ] && out=2
    launcher_stuck=""
    if close_nexus_if_forced; then
      [ -n "$owed_close" ] && /usr/bin/python3 -I "$HERE/game-state.py" paid >/dev/null 2>&1
    else
      out=2; launcher_stuck=1      # a launcher still stuck: the next launch would be refused
    fi
    # Not done: said on the PC, and written down for the watch (game-quit-failed: the game, when) BEFORE the closing
    # mark goes, so no poll in between sees neither.
    if [ $out -eq 2 ]; then
      printf '%s\n%s\n' "${name:-$want}" "$(date +%s)" > "$RUN/opencode-watch/game-quit-failed"
      notify-send -a opencode-watch "游戏没能完全关掉" "${name:-$want}：请在电脑上关掉它" 2>/dev/null
      if [ -n "$launch_pending" ]; then
        # Said as uncertain for as long as that worker lives (cause "launch": the record keeps it while it does).
        state quit_failed "${name:-$want}" pc "启动还没停下（显卡切换还在进行）：请在电脑上看一下 ${name:-$want}" launch
      elif [ -n "$launcher_stuck" ]; then
        state quit_failed "${name:-$want}" pc "Nexus 启动器卡住了：请在电脑上关掉 Nexus（和游戏，如果还开着）" launcher "$stuck_ids"
      else
        state quit_failed "${name:-$want}" pc "没能完全关掉：请在电脑上关掉它"
      fi
    else
      state ended "${name:-$want}" watch "已关闭"
    fi
    exec 9>"$lock"
    if flock -w 5 9; then
      if [ -n "$token" ] && [ "$(sed -n 2p "$claim" 2>/dev/null)" = "$token" ]; then
        if [ -n "$launch_pending" ]; then
          # Kept, marked cancelled, while its worker lives: no new launch replaces it, the launch itself never starts
          # at its last check (its token is no longer its own), and the record tells its worker by it.
          # (Line 6: this quit, which keeps watching it below.)
          { sed -n 1p "$claim"; echo "cancelled-$token"; sed -n 3,5p "$claim"; echo "$$:$self_start"; } > "$claim.new" && mv "$claim.new" "$claim"
          token="cancelled-$token"
        else
          rm -f "$claim"
        fi
      fi
      [ "$(sed -n 3p "$cancel" 2>/dev/null)" = "$$" ] && rm -f "$cancel"
    fi
    exec 9>&-
    if [ -n "$launch_pending" ]; then
      # Said as not done (uncertain) already; this quit still watches that launch: until its worker is gone, then 60 s
      # for what it handed over, ending whatever of the game comes up (the wearer asked for it closed). Then the outcome.
      # Its claim no longer this quit's (taken by another quit or launch): nothing more is signalled or said by it.
      owned() { [ "$(sed -n 2p "$claim" 2>/dev/null)" = "$token" ]; }
      while worker_alive && owned; do sleep 2; done
      until=$(( $(up) + 60 ))
      while [ -z "$other_run" ] && [ "$(up)" -lt "$until" ] && owned; do sleep 1; owned && end_them >/dev/null; done
      owned || exit 0
      out=2
      for _ in $(seq 10); do
        [ -n "$other_run" ] && break
        owned || exit 0
        left=$(of_game "$want") && [ -z "$left" ] && quiet && { out=0; break; }
        end_them >/dev/null; sleep 1
      done
      exec 9>"$lock"
      if flock -w 5 9; then
        [ "$(sed -n 2p "$claim" 2>/dev/null)" = "$token" ] && rm -f "$claim"
      fi
      exec 9>&-
      if [ -n "$other_run" ]; then /usr/bin/python3 -I "$HERE/game-state.py" new-run "$name" >/dev/null 2>&1
      elif [ $out -eq 0 ]; then state ended "${name:-$want}" watch "已关闭（启动停下了）"
      else state quit_failed "${name:-$want}" pc "没能完全关掉：请在电脑上关掉它"; fi
    fi
    if [ $out -eq 2 ]; then exit 5; fi
    # A quit from the watch (it names its run) that closed its game: the cards go back to the local models (it refuses
    # by itself while another game runs or starts).
    if [ -n "$run_gen" ]; then
      # Owed until done (retried), unless the wearer chose games during this run (then nothing is started).
      /usr/bin/python3 -I "$HERE/game-state.py" handback auto >/dev/null 2>&1 && setsid -f "$0" to-models >/dev/null 2>&1 < /dev/null
    fi
    exit 0
    ;;
  *) echo "usage: game-ctl.sh running | has|stop steam:<appid>|nexus" >&2; exit 2 ;;
esac
