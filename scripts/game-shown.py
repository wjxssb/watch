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
        if not LAUNCHERS.search(name):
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
        clients = root.get_full_property(d.intern_atom('_NET_CLIENT_LIST_STACKING'), X.AnyPropertyType)
        windows = [d.create_resource_object('window', wid) for wid in reversed(list(clients.value))] if clients else list(reversed(root.query_tree().children))
        pid_atom = d.intern_atom('_NET_WM_PID')
        # From the top down: the first window that fills most of that monitor must be the game's (nothing over it).
        for w in windows:
            try:
                if w.get_attributes().map_state != X.IsViewable:
                    continue
                g = w.get_geometry()
                at = w.translate_coords(root, 0, 0)
                x, y, ww, hh = -at.x, -at.y, g.width, g.height
            except Exception:  # noqa: BLE001 - gone meanwhile
                continue
            ox = max(0, min(x + ww, mx + mw) - max(x, mx))
            oy = max(0, min(y + hh, my + mh) - max(y, my))
            if ox * oy < 0.8 * mw * mh:
                continue
            try:
                p = w.get_full_property(pid_atom, X.AnyPropertyType)
            except Exception:  # noqa: BLE001
                p = None
            return 0 if p and int(p.value[0]) in pids else 1
        return 1
    finally:
        d.close()


if __name__ == '__main__':
    try:
        sys.exit(main(sys.argv[1]))
    except Exception:  # noqa: BLE001 - not known: not shown
        sys.exit(1)
