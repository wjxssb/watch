#!/usr/bin/env bash
# game-ctl.sh running | stop <game>  — the Windows game on the PC (Proton, Wine, Nexus's games), one at a time.
#   running        prints the program name of a game running now (exit 0), or nothing (exit 1): any game counts
#   has <game>     exit 0 when that game (steam:<appid> | nexus) has a process running
#   pids <game>    the process ids of that game's Windows side, one per line
#   stop <game> [token]  ends that game only (and cancels the launch with that token): <game> is steam:<appid> (every process Steam started for that app: the
#                  SteamAppId in its environment) or nexus (the games under Nexus's games folder). Cancels
#                  a game still starting to appear (as long as a launch claim lasts, 150 s), asks it to close (TERM), and after 15 s makes it (KILL), each time
#                  only processes that are still that game. Steam and the Nexus launcher stay. Prints what was ended.
set -u
HELPERS='xalia.exe|services.exe|winedevice.exe|plugplay.exe|explorer.exe|rpcss.exe|svchost.exe|tabtip.exe|conhost.exe|steam.exe|start.exe|wineboot.exe|winemenubuilder.exe|steamwebhelper.exe|steamservice.exe|rundll32.exe|cmd.exe'
RUN=${XDG_RUNTIME_DIR:-/run/user/$(id -u)}

argv0() { tr "\\0" "\\n" 2>/dev/null < "$1/cmdline" | head -n 1; }

# "pid name" of each running game program (a .exe that is not one of Wine's or Steam's own helpers): any game.
games() {
  local d exe base
  for d in /proc/[0-9]*; do
    [ -O "$d" ] || continue
    exe=$(argv0 "$d") || continue
    base=${exe##*[\\/]}
    case ${base,,} in *.exe) ;; *) continue ;; esac
    if [[ ${base,,} =~ ^($HELPERS)$ ]]; then continue; fi
    printf '%s %s\n' "${d#/proc/}" "$base"
  done
}

# "pid name" of every process of one game (its whole tree, Wine's helpers for it included).
of_game() {
  local want=$1 d exe base
  for d in /proc/[0-9]*; do
    [ -O "$d" ] || continue
    exe=$(argv0 "$d") || continue
    base=${exe##*[\\/]}
    case $want in
      steam:*)
        { tr '\0' '\n' < "$d/environ"; } 2>/dev/null | grep -qx "SteamAppId=${want#steam:}" || continue ;;
      nexus)
        case $({ tr '\0' ' ' < "$d/cmdline"; } 2>/dev/null) in *"/Games/Xodus Nexus/"*|*'\Games\Xodus Nexus\'*) ;; *) continue ;; esac ;;
      *) return 1 ;;
    esac
    # Steam's own client and its runtime carry the variable too: only the game's Windows side (its .exe processes).
    case ${base,,} in *.exe) printf '%s %s\n' "${d#/proc/}" "$base" ;; esac
  done
}

case ${1:-} in
  running)
    first=$(games | head -n 1)
    [ -n "$first" ] || exit 1
    printf '%s\n' "${first#* }"
    ;;
  mark-up)
    # The claimed game is up: the claim stays (a quit can still cancel that launch until it ends) but says so, and no
    # longer counts as a launch still starting.
    claim=$RUN/opencode-watch/game-launching
    exec 9>"$RUN/opencode-watch/game-launch.lock"
    if flock -w 5 9 && [ -f "$claim" ] && [ "$(sed -n 1p "$claim")" = "${2:-}" ] && [ -z "$(sed -n 3p "$claim")" ]; then
      { sed -n 1,2p "$claim"; echo up; } > "$claim.new" && touch -r "$claim" "$claim.new" && mv "$claim.new" "$claim"
    fi
    ;;
  token)
    # The token of the launch claim for <name> while it is fresh (for a quit to cancel exactly that launch).
    claim=$RUN/opencode-watch/game-launching
    [ -f "$claim" ] && [ "$(sed -n 1p "$claim")" = "${2:-}" ] && [ $(( $(date +%s) - $(stat -c %Y "$claim") )) -lt 150 ] && sed -n 2p "$claim"
    ;;
  pids)
    case ${2:-} in steam:[0-9]*|nexus) of_game "$2" | cut -d' ' -f1 ;; *) exit 2 ;; esac
    ;;
  has)
    case ${2:-} in steam:[0-9]*|nexus) [ -n "$(of_game "$2")" ] ;; *) exit 2 ;; esac
    ;;
  stop)
    want=${2:-}
    case $want in steam:[0-9]*|nexus) ;; *) echo "game-ctl.sh stop steam:<appid>|nexus" >&2; exit 2 ;; esac
    claim=$RUN/opencode-watch/game-launching
    lock=$RUN/opencode-watch/game-launch.lock
    # The launch still starting, if any: its token. A quit cancels it: every process of this game that appears is
    # ended, for as long as that launch can still produce one (its claim's 150 s), so it can never start after.
    # Only the launch this quit was confirmed for (its token, given by the gateway): never a later one.
    token=${3:-}; until=$(date +%s)
    if [ -n "$token" ] && [ -f "$claim" ] && [ "$(sed -n 2p "$claim")" = "$token" ]; then
      until=$(( $(stat -c %Y "$claim") + 150 ))
    fi
    end_them() {
      local list
      list=$(of_game "$want")
      [ -n "$list" ] || return 1
      printf '%s\n' "$list" | cut -d' ' -f2- | sort -u
      printf '%s\n' "$list" | cut -d' ' -f1 | xargs -r kill -TERM 2>/dev/null
      for _ in $(seq 30); do
        sleep 0.5
        [ -z "$(of_game "$want")" ] && return 0
      done
      of_game "$want" | cut -d' ' -f1 | xargs -r kill -KILL 2>/dev/null     # still that game: made to close
      return 0
    }
    end_them
    while [ "$(date +%s)" -lt "$until" ]; do sleep 1; end_them >/dev/null; done
    # That launch is over: its claim goes, under the launch lock and only if it is still the same one.
    if [ -n "$token" ]; then
      exec 9>"$lock"
      if flock -w 5 9 && [ "$(sed -n 2p "$claim" 2>/dev/null)" = "$token" ]; then rm -f "$claim"; fi
      exec 9>&-
    fi
    ;;
  *) echo "usage: game-ctl.sh running | has|stop steam:<appid>|nexus" >&2; exit 2 ;;
esac
