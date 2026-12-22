#!/usr/bin/env bash
# record-profile.sh <conversation id> [gradle options…] — records which code the app runs at a start and on its everyday
# pages, and writes it to wear/app/src/main/baselineProfiles/: the watch compiles that code when the app is installed,
# and the build puts what a start needs together in the package. To be run again when much of the app has changed.
#
# On an emulator (or a watch to spare) that is set up and let in by the PC: SERIAL=<adb serial>. The app there is
# replaced by a release build whose names are as written, over what is installed; nothing of it is removed.
# The richer the conversation (tools, tables, code; at best with an answer coming in), the more is recorded.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
talk="${1:?which conversation? (its id, ses_…)}"; shift
source "$here/env.sh"
app=io.ocwatch.app
adb() { timeout 60 "$ANDROID_HOME/platform-tools/adb" ${SERIAL:+-s "$SERIAL"} "$@"; }
work=$(mktemp -d); trap 'rm -rf "$work"' EXIT

abi=$(adb shell getprop ro.product.cpu.abi | tr -d '\r')
(cd "$here/wear" && ./gradlew -q --console=plain -PreadableNames "$@" :app:assembleRelease)
cp "$here/wear/app/build/outputs/apk/release/app-$abi-release.apk" "$work/app.apk"
# Without the lists it was built with: those of the libraries name all they have, and would be recorded as if it had run.
(cd "$work" && zip -q -d app.apk 'assets/dexopt/*' 'META-INF/*.RSA' 'META-INF/*.SF' 'META-INF/*.MF' >/dev/null || true)
tools=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
"$tools/zipalign" -f -P 16 4 "$work/app.apk" "$work/aligned.apk"
"$tools/apksigner" sign --ks ~/.android/debug.keystore --ks-pass pass:android "$work/aligned.apk"
adb install -r "$work/aligned.apk" >/dev/null
adb shell cmd package compile --reset "$app" >/dev/null

begin() { adb shell am start -W -n "$app/.MainActivity" >/dev/null 2>&1; sleep "${1:-4}"; }
page() { adb shell "am start -n $app/.MainActivity --es ocw_route $1 ${2:+--es ocw_arg '$2'}" >/dev/null 2>&1 || echo "not opened: $1"; sleep "${3:-3}"; }
# (A touch that gets lost is no reason to begin again.)
roll() { adb shell "for y in '330 219 130' '330 219 130' '330 219 130' '130 219 330' '130 219 330'; do input swipe 219 \$y 220; sleep 0.4; done" || true; }
away() { adb shell input keyevent KEYCODE_HOME; for _ in $(seq 25); do adb shell pidof "$app" >/dev/null || return 0; sleep 1; done; echo "the app stays (something is running): stopped by hand"; adb shell am force-stop "$app"; }
note() { # what has run so far, as lists the build reads
  adb shell am broadcast -a androidx.profileinstaller.action.SAVE_PROFILE -n "$app/androidx.profileinstaller.ProfileInstallReceiver" >/dev/null; sleep 1.5
  adb shell cmd package dump-profiles --dump-classes-and-methods "$app" >/dev/null
  adb shell cat "/data/misc/profman/$app-primary.prof.txt" > "$1"
  [ -s "$1" ] || { echo "nothing was recorded"; exit 1; }
}

# A start: to the sessions, and back to a conversation left before.
for _ in 1 2 3; do adb shell am force-stop "$app"; begin; done
page session "$talk" 5
for _ in 1 2; do away; begin 5; done
note "$work/start.txt"

# The everyday pages.
roll; roll
for r in "sessionMenu=$talk" "compose=$talk" "context=$talk" "timeline=$talk" "running=$talk" "workbench=$talk" "goal=$talk" agents apps devices computer hub mcp stats prices settings home; do
  page "${r%%=*}" "$([[ $r == *=* ]] && echo "${r#*=}" || true)"; roll
done
page session "$talk" 4; roll
note "$work/all.txt"
adb shell am force-stop "$app"

python3 - "$work/start.txt" "$work/all.txt" "$here/wear/app/src/main/baselineProfiles" <<'PY'
import os, re, sys
start, everything, out = sys.argv[1:]
RULE = re.compile(r'^([HSP]*)(\[*L[^;]+;)(->.*)?$')
def read(path):
    rules = {}
    for line in open(path):
        m = RULE.match(line.strip())
        # What the compiler makes up (lambdas) is numbered anew in every build; the build adds it by itself.
        if not m or m[2].startswith('[') or '$$ExternalSynthetic' in line or '$r8$' in line: continue
        rules[m[2] + (m[3] or '')] = bool(m[3])
    return rules
s, e = read(start), read(everything)
os.makedirs(out, exist_ok=True)
with open(out + '/startup-prof.txt', 'w') as f:
    f.writelines(('HSPL' if s[k] else 'L') + k[1:] + '\n' for k in sorted(s))
with open(out + '/baseline-prof.txt', 'w') as f:
    f.writelines(('HPL' if e[k] else 'L') + k[1:] + '\n' for k in sorted(set(e) - set(s)))
# The build takes startup-prof.txt for the order in the package only; under this second name it is compiled, too.
link = out + '/start-too.txt'
if not os.path.lexists(link): os.symlink('startup-prof.txt', link)
print(len(s), 'at a start,', len(set(e) - set(s)), 'besides')
PY
echo "Now build the release again (./gradlew :app:assembleRelease) and measure: a list that is no better is not worth its size."
