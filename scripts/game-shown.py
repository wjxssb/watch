#!/usr/bin/env python3
"""game-shown.py <game>   (steam:<appid> | nexus) — exit 0 when that game's own window is up on the PC's screen: a
mapped window of one of its processes covering most of a monitor (the launchers' small windows, Rockstar's, Nexus's, do
not count). The watch keeps its loading screen until then, as a console does. Read only."""
import os
import subprocess
import sys
from pathlib import Path


def main(ident):
    pids = {int(p) for p in subprocess.run([str(Path(__file__).resolve().parent / 'game-ctl.sh'), 'pids', ident],
                                           capture_output=True, text=True, timeout=10).stdout.split() if p.isdigit()}
    if not pids:
        return 1
    from Xlib import X, display
    from Xlib.ext import randr
    d = display.Display(os.environ.get('DISPLAY') or ':1')
    try:
        root = d.screen().root
        try:
            monitors = [(m.x, m.y, m.width_in_pixels, m.height_in_pixels) for m in randr.get_monitors(root).monitors]
        except Exception:  # noqa: BLE001 - no RandR: the whole screen
            g = root.get_geometry()
            monitors = [(0, 0, g.width, g.height)]
        clients = root.get_full_property(d.intern_atom('_NET_CLIENT_LIST_STACKING'), X.AnyPropertyType)
        pid_atom = d.intern_atom('_NET_WM_PID')
        windows = [d.create_resource_object('window', wid) for wid in reversed(list(clients.value))] if clients else root.query_tree().children
        for w in windows:
            try:
                p = w.get_full_property(pid_atom, X.AnyPropertyType)
                if not p or int(p.value[0]) not in pids or w.get_attributes().map_state != X.IsViewable:
                    continue
                g = w.get_geometry()
                at = w.translate_coords(root, 0, 0)
                x, y, ww, hh = -at.x, -at.y, g.width, g.height
            except Exception:  # noqa: BLE001 - gone meanwhile
                continue
            for mx, my, mw, mh in monitors:
                ox = max(0, min(x + ww, mx + mw) - max(x, mx))
                oy = max(0, min(y + hh, my + mh) - max(y, my))
                if ox * oy >= 0.8 * mw * mh:
                    return 0
        return 1
    finally:
        d.close()


if __name__ == '__main__':
    try:
        sys.exit(main(sys.argv[1]))
    except Exception:  # noqa: BLE001 - not known: not shown
        sys.exit(1)
