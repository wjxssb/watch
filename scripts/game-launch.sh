#!/usr/bin/env bash
# game-launch.sh <app name> <gpu-mode command> [args] — what Sunshine runs for a game that needs the NVIDIA cards:
#   game-launch.sh "GTA V" game steam://rungameid/3240220     (Steam)
#   game-launch.sh "Forza Horizon 6" nexus                    (the Nexus launcher; Play is pressed there)
# The cards hold the local models until the wearer confirms on the watch: the game starts at once only when they are
# already given to games; otherwise only with the watch's confirmation for this very app, sent at most 60 s ago (the
# gateway's /watch/game/allow). The confirmation is claimed by an atomic rename, so one launch at most uses it.
# Without one nothing is stopped and nothing starts.
set -u
name=${1:?app name}; how=${2:?gpu-mode command}; shift 2
case $how in game|nexus) ;; *) echo "game-launch.sh: $how?" >&2; exit 2 ;; esac
RUN=${XDG_RUNTIME_DIR:-/run/user/$(id -u)}
# One game at a time on the PC: a Windows game (Proton, Wine, Nexus's games) already running means this one would run
# beside it (Sunshine's quit ends only a launcher, never the game it started). Wine's own helpers do not count.
running_game() {
  local d exe base
  for d in /proc/[0-9]*; do
    [ -O "$d" ] || continue
    exe=$(tr '\0' '\n' < "$d/cmdline" 2>/dev/null | head -n 1) || continue
    base=${exe##*[\\/]}
    case ${base,,} in
      *.exe) ;;
      *) continue ;;
    esac
    case ${base,,} in
      services.exe|winedevice.exe|plugplay.exe|explorer.exe|rpcss.exe|svchost.exe|tabtip.exe|conhost.exe|steam.exe|\
      start.exe|wineboot.exe|winemenubuilder.exe|steamwebhelper.exe|steamservice.exe|rundll32.exe|cmd.exe) continue ;;
    esac
    printf '%s\n' "$base"
    return 0
  done
  return 1
}
# A game being started holds the PC for a while (until its own process is up, which the check above then sees): a
# second launch meanwhile (Sunshine ended the first one's launcher) is refused too. Check and claim under one lock.
mkdir -p "$RUN/opencode-watch"
RES=$RUN/opencode-watch/game-launching
exec 9>"$RUN/opencode-watch/game-launch.lock"
flock -w 5 9 || exit 1
claim=""
if [ -f "$RES" ] && [ $(( $(date +%s) - $(stat -c %Y "$RES") )) -lt 150 ]; then
  was=$(head -n 1 "$RES" | head -c 200)
  if [ "$was" != "$name" ]; then
    notify-send -a opencode-watch "游戏没有启动" "$was 还在启动：等它开起来（或关掉它）再开 $name" 2>/dev/null || :
    exit 1
  fi
fi
if other=$(running_game); then
  notify-send -a opencode-watch "游戏没有启动" "电脑上还开着 $other：先关掉它，再开 $name" 2>/dev/null || :
  exit 1
fi
# The same game's earlier claim, still fresh, stays as it is (that launch owns it); otherwise this launch claims.
if [ ! -f "$RES" ] || [ $(( $(date +%s) - $(stat -c %Y "$RES") )) -ge 150 ]; then
  claim="$$-$(date +%s%N)"
  printf '%s\n%s\n' "$name" "$claim" > "$RES"
fi
exec 9>&-                # the claim is the file; the lock was only for checking and claiming at once
ALLOW=$RUN/opencode-watch/game-allow
GPU=$HOME/.local/bin/gpu-mode
mode=$("$GPU" status 2>/dev/null | sed -n 's/^模式:[[:space:]]*//p' | head -1)
case $mode in *游戏*) exec "$GPU" "$how" "$@" ;; esac
claim=$ALLOW.$$
if mv "$ALLOW" "$claim" 2>/dev/null; then
  age=$(( $(date +%s) - $(stat -c %Y "$claim") ))
  for_app=$(head -c 200 "$claim")
  rm -f "$claim"
  if [ "$age" -le 60 ] && [ "$for_app" = "$name" ]; then exec "$GPU" "$how" "$@"; fi
fi
# Nothing starts: this launch's own claim (only that one, checked under the lock) is given up.
if [ -n "$claim" ]; then
  exec 9>"$RUN/opencode-watch/game-launch.lock"
  if flock -w 5 9 && [ "$(sed -n 2p "$RES" 2>/dev/null)" = "$claim" ]; then rm -f "$RES"; fi
  exec 9>&-
fi
notify-send -a opencode-watch "游戏没有启动" "显卡还在跑本地模型：请在手表上确认切到游戏模式" 2>/dev/null || :
exit 1
