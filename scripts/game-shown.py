#!/usr/bin/env python3
"""game-shown.py <game>   (steam:<appid> | nexus) — exit 0 when that game's own window is up on the PC's screen: a
window of the game itself (not its launchers or helpers) that is the topmost window filling the streamed (primary)
monitor: nothing over it. The watch keeps its loading screen until then, as a console does. Read only."""
import os
import re
import subprocess
import sys
from pathlib import Path


LAUNCHERS = re.compile(r'launcher|playgtav|rockstar|socialclub|errorhandler|crash|helper|steam|xodus|nexus|eadesktop|ubisoft|epic', re.I)
# Wine's and Proton's own programs, which run with the game's ids too (a full-screen virtual desktop is explorer.exe's).
WINE = re.compile(r'(explorer|cmd|conhost|services|winedevice|plugplay|rpcss|svchost|start|winemenubuilder|wineboot|tabtip|'
                  r'rundll32|regedit|msiexec|iexplore|winedbg)\.exe|wineserver|wine(64)?(-preloader)?|pressure-vessel.*|srt-bwrap|'
                  r'reaper|proton|python3?(\.\d+)?|bwrap|sh|bash', re.I)


def main(ident):
    out = subprocess.run([str(Path(__file__).resolve().parent / 'game-ctl.sh'), 'pids', ident], capture_output=True, text=True, timeout=10).stdout
    # The game itself, not its launchers or helpers (their windows never count as the game being on the screen).
    pids = set()
    for p in out.split():
        if not p.isdigit():
            continue
        try:
            name = Path(f'/proc/{p}/cmdline').read_bytes().split(b'\0')[0].decode('utf-8', 'replace').replace('\\', '/').rsplit('/', 1)[-1]
        except OSError:
            continue
        if not LAUNCHERS.search(name) and not WINE.fullmatch(name):
            pids.add(int(p))
    if not pids:
        return 1
    from Xlib import X, display
    from Xlib.ext import randr
    d = display.Display(os.environ.get('DISPLAY') or ':1')
    try:
        root = d.screen().root
        # The monitor that is streamed: the primary one (Sunshine captures it), else the first.
        try:
            ms = randr.get_monitors(root).monitors
            m = next((m for m in ms if m.primary), ms[0])
            mon = (m.x, m.y, m.width_in_pixels, m.height_in_pixels)
        except Exception:  # noqa: BLE001 - no RandR: the whole screen
            g = root.get_geometry()
            mon = (0, 0, g.width, g.height)
        mx, my, mw, mh = mon
        # The X server's own stacking (also windows the window manager does not manage: a full-screen override-redirect
        # window over the game covers it, and a game that uses one is seen); a frame stands for the client inside it.
        windows = list(reversed(root.query_tree().children))
        pid_atom, state_atom = d.intern_atom('_NET_WM_PID'), d.intern_atom('WM_STATE')

        def client(w, depth=0):
            try:
                if w.get_full_property(state_atom, X.AnyPropertyType):
                    return w
                if depth < 3:
                    for c in w.query_tree().children:
                        found = client(c, depth + 1)
                        if found is not None:
                            return found
            except Exception:  # noqa: BLE001 - gone meanwhile
                pass
            return None

        # From the top down: the first window that fills most of that monitor must be the game's (nothing over it).
        for w in windows:
            try:
                attrs = w.get_attributes()
                if attrs.map_state != X.IsViewable or attrs.win_class == X.InputOnly:
                    continue        # not seen (an input-only window covers nothing)
                g = w.get_geometry()
                at = w.translate_coords(root, 0, 0)
                x, y, ww, hh = -at.x, -at.y, g.width, g.height
            except Exception:  # noqa: BLE001 - gone meanwhile
                continue
            ox = max(0, min(x + ww, mx + mw) - max(x, mx))
            oy = max(0, min(y + hh, my + mh) - max(y, my))
            if ox * oy < 0.8 * mw * mh:
                continue
            p = None
            for x in (w, client(w)):
                try:
                    p = x.get_full_property(pid_atom, X.AnyPropertyType) if x is not None else None
                except Exception:  # noqa: BLE001
                    p = None
                if p:
                    break
            return 0 if p and int(p.value[0]) in pids else 1
        return 1
    finally:
        d.close()


if __name__ == '__main__':
    try:
        sys.exit(main(sys.argv[1]))
    except Exception:  # noqa: BLE001 - not known: not shown
        sys.exit(1)
