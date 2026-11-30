#!/usr/bin/env bash
# game-ctl.sh running | stop — the Windows game running on the PC (Proton, Wine, Nexus's games), one at a time.
#   running  prints the game's program name (exit 0), or nothing (exit 1)
#   stop     ends every running game program of this user: asked to close (TERM), then, after 15 s, made to (KILL);
#            the launch claim is given up. Steam and the Nexus launcher stay; gpu-mode gives the cards back to the
#            models by itself once they are closed too. Prints what was ended.
set -u
HELPERS='xalia.exe|services.exe|winedevice.exe|plugplay.exe|explorer.exe|rpcss.exe|svchost.exe|tabtip.exe|conhost.exe|steam.exe|start.exe|wineboot.exe|winemenubuilder.exe|steamwebhelper.exe|steamservice.exe|rundll32.exe|cmd.exe'

# "pid name" of each game program (a .exe that is not one of Wine's or Steam's own helpers).
games() {
  local d exe base
  for d in /proc/[0-9]*; do
    [ -O "$d" ] || continue
    exe=$(tr '\0' '\n' < "$d/cmdline" 2>/dev/null | head -n 1) || continue
    base=${exe##*[\\/]}
    case ${base,,} in *.exe) ;; *) continue ;; esac
    if [[ ${base,,} =~ ^($HELPERS)$ ]]; then continue; fi
    printf '%s %s\n' "${d#/proc/}" "$base"
  done
}

case ${1:-} in
  running)
    first=$(games | head -n 1)
    [ -n "$first" ] || exit 1
    printf '%s\n' "${first#* }"
    ;;
  stop)
    list=$(games)
    [ -n "$list" ] || { rm -f "${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/opencode-watch/game-launching"; exit 0; }
    printf '%s\n' "$list" | cut -d' ' -f2- | sort -u
    printf '%s\n' "$list" | cut -d' ' -f1 | xargs -r kill -TERM 2>/dev/null
    for _ in $(seq 30); do
      sleep 0.5
      [ -z "$(games)" ] && break
    done
    games | cut -d' ' -f1 | xargs -r kill -KILL 2>/dev/null
    rm -f "${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/opencode-watch/game-launching"
    ;;
  *) echo "usage: game-ctl.sh running|stop" >&2; exit 2 ;;
esac
