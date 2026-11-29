#!/usr/bin/env bash
# game-launch.sh <steam link> — what Sunshine runs for an app that needs the NVIDIA cards (Steam, a Steam game).
# The cards hold the local models until the wearer confirms on the watch: the game is launched at once only when
# they are already given to games; otherwise only with a confirmation the watch sent at most 60 s ago (the
# gateway's /watch/game/allow), which is used up. Without one nothing is stopped and nothing starts.
set -u
RUN=${XDG_RUNTIME_DIR:-/run/user/$(id -u)}
ALLOW=$RUN/opencode-watch/game-allow
GPU=$HOME/.local/bin/gpu-mode
mode=$("$GPU" status 2>/dev/null | sed -n 's/^模式:[[:space:]]*//p' | head -1)
case $mode in *游戏*) exec "$GPU" game "$@" ;; esac
if [ -f "$ALLOW" ] && [ $(( $(date +%s) - $(stat -c %Y "$ALLOW") )) -le 60 ]; then
  rm -f "$ALLOW"
  exec "$GPU" game "$@"
fi
notify-send -a opencode-watch "游戏没有启动" "显卡还在跑本地模型：请在手表上确认切到游戏模式" 2>/dev/null || :
exit 1
