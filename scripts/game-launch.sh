#!/usr/bin/env bash
# game-launch.sh <app name> <steam link> — what Sunshine runs for an app that needs the NVIDIA cards (Steam, a game).
# The cards hold the local models until the wearer confirms on the watch: the game starts at once only when they are
# already given to games; otherwise only with the watch's confirmation for this very app, sent at most 60 s ago (the
# gateway's /watch/game/allow). The confirmation is claimed by an atomic rename, so one launch at most uses it.
# Without one nothing is stopped and nothing starts.
set -u
name=${1:?app name}; shift
RUN=${XDG_RUNTIME_DIR:-/run/user/$(id -u)}
ALLOW=$RUN/opencode-watch/game-allow
GPU=$HOME/.local/bin/gpu-mode
mode=$("$GPU" status 2>/dev/null | sed -n 's/^模式:[[:space:]]*//p' | head -1)
case $mode in *游戏*) exec "$GPU" game "$@" ;; esac
claim=$ALLOW.$$
if mv "$ALLOW" "$claim" 2>/dev/null; then
  age=$(( $(date +%s) - $(stat -c %Y "$claim") ))
  for_app=$(head -c 200 "$claim")
  rm -f "$claim"
  if [ "$age" -le 60 ] && [ "$for_app" = "$name" ]; then exec "$GPU" game "$@"; fi
fi
notify-send -a opencode-watch "游戏没有启动" "显卡还在跑本地模型：请在手表上确认切到游戏模式" 2>/dev/null || :
exit 1
