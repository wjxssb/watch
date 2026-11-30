#!/usr/bin/env python3
"""game-shown.py <game>   (steam:<appid> | nexus:<folder>) — exit 0 when a program is full-screen on the PC's streamed
(primary) monitor, on top: the watch then lifts its loading screen and shows the picture, as a console does once the game
is there. Full-screen = the window covers the whole monitor (the top bar too, so a maximized window is not it) or says
_NET_WM_STATE_FULLSCREEN; never the desktop's own window, a launcher or a helper (Rockstar's, Steam's, Nexus's, Wine's).
The game must be running (its processes known by game-ctl.sh), but the full-screen window need not be one of them (the
user, 2026-11-29: GTA full-screen is enough). The desktop's X display is found from the desktop session (the gateway that
runs this starts at boot, before the session, without DISPLAY). Read only."""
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


def program_name(pid):
    """The file name a process was started as (Windows paths too), '' when gone."""
    try:
        return Path(f'/proc/{pid}/cmdline').read_bytes().split(b'\0')[0].decode('utf-8', 'replace').replace('\\', '/').rsplit('/', 1)[-1]
    except OSError:
        return ''


def desktop_display():
    """The desktop session's DISPLAY and XAUTHORITY: this process's own, else the ones GNOME gives the user's systemd
    manager at login (systemctl --user show-environment); None without a desktop session."""
    env = {k: os.environ[k] for k in ('DISPLAY', 'XAUTHORITY') if os.environ.get(k)}
    if len(env) < 2:                      # each one not given is taken from the session (the given one is kept)
        try:
            out = subprocess.run(['systemctl', '--user', 'show-environment'], capture_output=True, text=True, timeout=5).stdout
        except (OSError, subprocess.SubprocessError):
            out = ''
        for row in out.splitlines():
            key, _, value = row.partition('=')
            if key in ('DISPLAY', 'XAUTHORITY') and key not in env and value and not value.startswith("$'"):
                env[key] = value
    return env if env.get('DISPLAY') else None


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
        # Only the game's own program (a Windows .exe that is not a launcher or Wine's): never a launch-chain helper.
        if name.lower().endswith('.exe') and not LAUNCHERS.search(name) and not WINE.fullmatch(name):
            pids.add(int(p))
    if not pids:
        return 1
    desk = desktop_display()
    if desk is None:
        return 1
    if desk.get('XAUTHORITY'):
        os.environ['XAUTHORITY'] = desk['XAUTHORITY']
    from Xlib import X, display
    from Xlib.ext import randr
    d = display.Display(desk['DISPLAY'])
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

        type_atom, desktop_type = d.intern_atom('_NET_WM_WINDOW_TYPE'), d.intern_atom('_NET_WM_WINDOW_TYPE_DESKTOP')
        wm_state, fullscreen_atom = d.intern_atom('_NET_WM_STATE'), d.intern_atom('_NET_WM_STATE_FULLSCREEN')
        maximized = {d.intern_atom('_NET_WM_STATE_MAXIMIZED_HORZ'), d.intern_atom('_NET_WM_STATE_MAXIMIZED_VERT')}

        def atoms(w, prop):
            try:
                v = w.get_full_property(prop, X.AnyPropertyType)
                return set(v.value) if v else set()
            except Exception:  # noqa: BLE001
                return set()

        # From the top down: the first large window (most of that monitor) decides. A program full-screen there that is
        # not a launcher or helper: shown. The desktop itself, a maximized window or a launcher on top: not yet.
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
                continue            # notifications, dialogs, small windows over the game do not decide
            c = client(w) or w
            if desktop_type in atoms(c, type_atom):
                return 1            # the desktop itself is the top large window: nothing covers it yet
            states = atoms(c, wm_state)
            whole = x <= mx and y <= my and x + ww >= mx + mw and y + hh >= my + mh
            if fullscreen_atom not in states and (not whole or maximized <= states):
                return 1            # a maximized program (also one covering all where there is no top bar): not a game picture
            p = None
            for x_ in (c, w):
                try:
                    p = x_.get_full_property(pid_atom, X.AnyPropertyType)
                except Exception:  # noqa: BLE001
                    p = None
                if p:
                    break
            name = program_name(int(p.value[0])) if p else ''
            # A program not known (no _NET_WM_PID, or gone) is not taken for the game: it may be a launcher.
            return 1 if not name or LAUNCHERS.search(name) or WINE.fullmatch(name) else 0
        return 1
    finally:
        d.close()


if __name__ == '__main__':
    try:
        sys.exit(main(sys.argv[1]))
    except Exception:  # noqa: BLE001 - not known: not shown
        sys.exit(1)
