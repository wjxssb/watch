#!/usr/bin/env bash
# program-quit.sh <desktop-id> — quits a desktop program of the user completely (all its processes, resources freed):
# the program GNOME started from that .desktop file lives in a scope of its own (app-gnome-<id>-<pid>.scope, also
# app-<id>-<pid>.scope); every such scope is asked to end (TERM), then, after 10 s, made to (KILL). Programs started
# otherwise (the agent's own, OpenCode's) are in other scopes and never touched. Prints the scopes ended.
set -u
id=${1:?desktop id}; id=${id%.desktop}
case $id in *[!A-Za-z0-9._-]*|'') echo "program-quit.sh: $id?" >&2; exit 2 ;; esac
esc=$(systemd-escape -- "$id")
scopes=$(systemctl --user list-units --type=scope --all --plain --no-legend 2>/dev/null | awk '{print $1}' |
  grep -E "^app-(gnome-)?$(printf '%s' "$esc" | sed 's/[.\\]/\\&/g')-[0-9]+\.scope$")
[ -n "$scopes" ] || exit 1
printf '%s\n' "$scopes"
for s in $scopes; do systemctl --user kill --signal=TERM "$s" 2>/dev/null; done
for _ in $(seq 20); do
  sleep 0.5
  left=""
  for s in $scopes; do [ "$(systemctl --user is-active "$s" 2>/dev/null)" = active ] && left="$left $s"; done
  [ -z "$left" ] && exit 0
done
for s in $left; do systemctl --user kill --signal=KILL "$s" 2>/dev/null; done
exit 0
