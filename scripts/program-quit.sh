#!/usr/bin/env bash
# program-quit.sh <desktop-id> [--check] — quits a desktop program of the user completely (all its processes, resources freed):
# the program GNOME started from that .desktop file lives in a scope of its own (app-gnome-<id>-<pid>.scope, also
# app-<id>-<pid>.scope, and app-opencode-<id>-<n>.scope for one opened on the desktop from the Watch or the side panel);
# every such scope is asked to end (TERM), then, after 10 s, made to (KILL). Programs started
# otherwise (the agent's own, OpenCode's) are in other scopes and never touched. Prints the scopes ended; --check only
# prints them. Exit 1: no such program running; 3: it did not end; 4: the units could not be listed.
set -u
id=${1:?desktop id}; id=${id%.desktop}
case $id in *[!A-Za-z0-9._-]*|'') echo "program-quit.sh: $id?" >&2; exit 2 ;; esac
esc=$(systemd-escape -- "$id")
units=$(systemctl --user list-units --type=scope --all --plain --no-legend 2>/dev/null) || exit 4     # could not look
scopes=$(printf '%s\n' "$units" | awk '{print $1}' |
  grep -E "^app-(gnome-|opencode-)?$(printf '%s' "$esc" | sed 's/[.\\]/\\&/g')-[0-9]+\.scope$")
[ -n "$scopes" ] || exit 1
printf '%s\n' "$scopes"
[ "${2:-}" = --check ] && exit 0      # only which scopes it would end
for s in $scopes; do systemctl --user kill --signal=TERM "$s" 2>/dev/null; done
# A scope's state: active (or going) / ended; anything else (the bus failed) is not known, and not "ended".
state() {
  case $(systemctl --user is-active "$1" 2>/dev/null) in
    active|activating|deactivating|reloading) echo up ;;
    inactive|failed) echo down ;;
    *) echo unknown ;;
  esac
}
for _ in $(seq 20); do
  sleep 0.5
  left=""
  for s in $scopes; do [ "$(state "$s")" = down ] || left="$left $s"; done
  [ -z "$left" ] && exit 0
done
for s in $left; do systemctl --user kill --signal=KILL "$s" 2>/dev/null; done
sleep 1
for s in $scopes; do
  case $(state "$s") in up) exit 3 ;; unknown) exit 4 ;; esac     # still there / cannot tell
done
exit 0
