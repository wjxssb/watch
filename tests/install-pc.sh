#!/usr/bin/env bash
# scripts/install-pc.sh in throwaway homes (never the real user's systemd: --no-enable, and a HOME that is not the
# login's own): install, a second run that changes nothing, a local edit kept as a backup, dry run, uninstall, and a
# purge that removes the folders the gateway really uses even with non-default XDG folders. Prints ok/FAIL; exit 1 on any.
set -u
repo=$(cd "$(dirname "$0")/.." && pwd)
base=$(mktemp -d)
trap 'rm -rf "$base"' EXIT
unset XDG_CONFIG_HOME XDG_DATA_HOME XDG_STATE_HOME XDG_CACHE_HOME OCW_STATE_DIR OCW_CONFIG DBUS_SESSION_BUS_ADDRESS
fail=0
check() { if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1: got [$2] want [$3]"; fail=1; fi; }
inst() { HOME=$h "$repo/scripts/install-pc.sh" --no-enable "$@" >"$h.log" 2>&1; }
there() { [ -e "$1" ] && echo yes || echo no; }

h=$base/a; mkdir -p "$h"
inst; rc=$?
check "install: exit 0" "$rc" "0"
check "…gateway unit, command and app written" \
  "$(there "$h/.config/systemd/user/opencode-watch-gateway.service") $(there "$h/.local/bin/opencode-watch") $(there "$h/.local/share/opencode-watch/app/gateway/src/main.ts")" "yes yes yes"
check "…unit runs the copy under %h" "$(grep -c '^ExecStart=.* %h/.local/share/opencode-watch/app/gateway/src/main.ts$' "$h/.config/systemd/user/opencode-watch-gateway.service")" "1"
check "…the home is never spelled out in the unit (%h)" "$(grep -c "$h" "$h/.config/systemd/user/opencode-watch-gateway.service")" "0"
inst; check "second run: nothing written" "$(grep -c '写入\|备份' "$h.log")" "0"
echo '# local edit' >> "$h/.config/systemd/user/opencode-watch-gateway.service"
inst; check "a differing unit is kept as .bak-<time>, then replaced" \
  "$(ls "$h/.config/systemd/user" | grep -c '^opencode-watch-gateway.service.bak-') $(grep -c 'local edit' "$h/.config/systemd/user/opencode-watch-gateway.service")" "1 0"

h=$base/b; mkdir -p "$h"
inst --dry-run; check "dry run writes nothing" "$(find "$h" -mindepth 1 | wc -l)" "0"

# Non-default XDG folders: the gateway still keeps its pairings in ~/.local/state/opencode-watch and its settings in
# ~/.config/opencode-watch (gateway/src/main.ts), and that is what a purge must remove.
h=$base/c; mkdir -p "$h"
export XDG_STATE_HOME=$h/xs XDG_CONFIG_HOME=$h/xc XDG_CACHE_HOME=$h/xk XDG_DATA_HOME=$h/xd
inst; check "install with non-default XDG folders: exit 0" "$?" "0"
mkdir -p "$h/.local/state/opencode-watch" "$h/.config/opencode-watch" "$h/xk/opencode-watch/media" "$h/xs/other"
echo '{"devices":{}}' > "$h/.local/state/opencode-watch/devices.json"; echo '{}' > "$h/.config/opencode-watch/gateway.json"
inst --uninstall; check "uninstall keeps the pairings" "$(there "$h/.local/state/opencode-watch/devices.json")" "yes"
check "…and removes what it installed" "$(there "$h/xd/opencode-watch/app") $(there "$h/.local/bin/opencode-watch")" "no no"
inst --uninstall --purge
check "purge removes the gateway's own pairings, settings and cache" \
  "$(there "$h/.local/state/opencode-watch") $(there "$h/.config/opencode-watch") $(there "$h/xk/opencode-watch")" "no no no"
check "…and nothing else under the XDG folders" "$(there "$h/xs/other")" "yes"
unset XDG_STATE_HOME XDG_CONFIG_HOME XDG_CACHE_HOME XDG_DATA_HOME

# OCW_CONFIG naming a file elsewhere: only that file goes, never its folder.
h=$base/d; mkdir -p "$h/shared" "$h/.local/state/opencode-watch"; echo '{}' > "$h/shared/gw.json"; echo x > "$h/shared/keep"
OCW_CONFIG=$h/shared/gw.json inst --uninstall --purge
check "OCW_CONFIG elsewhere: that file only" "$(there "$h/shared/gw.json") $(there "$h/shared/keep") $(there "$h/.local/state/opencode-watch")" "no yes no"
exit $fail
