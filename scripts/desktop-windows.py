#!/usr/bin/env python3
"""desktop-windows.py — the windows open on the PC's desktop, newest-used first, as JSON on stdout:

  {"known": true, "windows": [{"window": "0x3e00011", "title": "...", "pid": 123, "wmClass": "wechat",
                               "app": "wechat", "appName": "WeChat", "active": true, "card": "panel-…"?,
                               "openable": true}, ...]}

`card`: the side panel's card that shows this window already (a mirror). `openable`: false for a window the side panel
never mirrors (its program runs OpenCode's own screen, as a terminal with the panel in it does; card_open.shows_opencode),
which opening would not reach: it would start another copy instead. Such a window has `opencode`: {"dir": the folder the
interface runs in, "session": the conversation it shows by its title ("" on its home screen)}, which the watch opens itself.

  desktop-windows.py activate <window>   makes that window the active one (as a click on it in the task bar would), so
                                         opening its program in the side panel takes this very window; exit 0 once it is.

What a person has open: ordinary application windows the task bar would show (not docks, menus, tooltips, splash
screens or windows that ask to be left out of it), most recently used first (the window manager's stacking order). Each is
matched to the program it belongs to (`app`: its .desktop id, "" when none is known) by its window class, the id the
program gives its window, the program's own systemd unit (how GNOME starts it; never the unit of a terminal or an app it
was started from), else by its executable, so the watch can open that very window (the
side panel attaches to an open window rather than starting a second copy). Read only: nothing is moved, raised or
focused. "known": false when there is no desktop to ask (no session, X refused)."""
import configparser
import json
import os
import re
import subprocess
import sys
from pathlib import Path


def session_mirrors():
    """Whether the side panel mirrors windows of this desktop at all: never on a Wayland session (card_open.desktop_session
    refuses it: a program there may have no X11 window), as the user's systemd manager holds the session."""
    if os.environ.get('OPENCODE_AGENT_DESKTOP'):
        return True
    try:
        out = subprocess.run(['systemctl', '--user', 'show-environment'], capture_output=True, text=True, timeout=3).stdout
    except (OSError, subprocess.SubprocessError):
        return False
    env = dict(row.partition('=')[::2] for row in out.splitlines())
    return env.get('XDG_SESSION_TYPE', '').lower() != 'wayland' and not env.get('WAYLAND_DISPLAY')


def desktop_display():
    """The desktop session's DISPLAY and XAUTHORITY: this process's own, else the ones GNOME gives the user's systemd
    manager at login (the gateway starts at boot, before the session, without DISPLAY). None without a session."""
    env = {k: os.environ[k] for k in ('DISPLAY', 'XAUTHORITY') if os.environ.get(k)}
    if len(env) < 2:
        try:
            out = subprocess.run(['systemctl', '--user', 'show-environment'], capture_output=True, text=True, timeout=3).stdout
        except (OSError, subprocess.SubprocessError):
            out = ''
        for row in out.splitlines():
            key, _, value = row.partition('=')
            if key in ('DISPLAY', 'XAUTHORITY') and key not in env and value and not value.startswith("$'"):
                env[key] = value
    return env if env.get('DISPLAY') else None


def shows_opencode(pid, depth=0):
    """Whether a window's process runs OpenCode's terminal interface or the Agent 屏幕 viewer, itself or below it (the
    side panel's own rule, card_open.shows_opencode: such a window is never mirrored)."""
    if not isinstance(pid, int) or pid <= 0 or depth > 4:
        return False
    try:
        words = Path(f'/proc/{pid}/cmdline').read_bytes().decode('utf-8', 'replace').split('\0')
    except OSError:
        return False
    first = os.path.basename(words[0]) if words else ''
    if first in ('opencode', 'opencode-agent-view') or any(w.endswith('/opencode-agent-view') for w in words[:3]) or \
            (first in ('vncviewer', 'xtigervncviewer') and any(':418' in w or 'opencode-agent' in w for w in words)):
        return True
    try:
        children = Path(f'/proc/{pid}/task/{pid}/children').read_text().split()
    except OSError:
        return False
    return any(shows_opencode(int(child), depth + 1) for child in children[:64])


def opencode_folder(pid, depth=0):
    """The folder of the OpenCode terminal interface a window's process runs (itself or below it), or ''."""
    if not isinstance(pid, int) or pid <= 0 or depth > 4:
        return ''
    try:
        first = os.path.basename(Path(f'/proc/{pid}/cmdline').read_bytes().split(b'\0')[0].decode('utf-8', 'replace'))
        if first == 'opencode':
            return os.readlink(f'/proc/{pid}/cwd')
        children = Path(f'/proc/{pid}/task/{pid}/children').read_text().split()
    except OSError:
        return ''
    for child in children[:64]:
        found = opencode_folder(int(child), depth + 1)
        if found:
            return found
    return ''


def opencode_of(pid, title):
    """For a window that runs OpenCode's own screen: what the watch opens in its place (the side panel never mirrors it).
    The interface names the conversation it shows in the terminal's title ("OC | <title>", cut to 38 characters and "…"
    when longer; "OpenCode" on its home screen), so that conversation is opened on the watch itself."""
    shown = title[5:].strip() if title.startswith('OC | ') else ''
    return {'dir': opencode_folder(pid), 'session': shown}


def agent_view(pid):
    """The Agent 屏幕 viewer itself: what it shows is in the list already, card by card."""
    try:
        words = Path(f'/proc/{pid}/cmdline').read_bytes().decode('utf-8', 'replace').split('\0')
    except OSError:
        return False
    first = os.path.basename(words[0]) if words else ''
    return first == 'opencode-agent-view' or (first in ('vncviewer', 'xtigervncviewer') and any(':418' in w or 'opencode-agent' in w for w in words))


def mirrored_windows():
    """Desktop window -> the side panel card showing it (agent-screens keeps a folder per open card)."""
    cards = Path(os.environ.get('XDG_STATE_HOME') or Path.home() / '.local/state') / 'opencode-agent-screens' / 'cards'
    out = {}
    try:
        folders = list(cards.iterdir())
    except OSError:
        return out
    for f in folders:
        try:
            c = json.loads((f / 'card.json').read_text())
        except (OSError, ValueError):
            continue
        if c.get('mirror') and isinstance(c.get('desktop_window'), int):
            out[c['desktop_window']] = f.name
    return out


def application_dirs():
    home = Path.home()
    data_home = Path(os.environ.get('XDG_DATA_HOME') or home / '.local/share')
    dirs = [data_home] + [Path(d) for d in (os.environ.get('XDG_DATA_DIRS') or '/usr/local/share:/usr/share').split(':') if d]
    dirs += [home / '.local/share/flatpak/exports/share', Path('/var/lib/flatpak/exports/share'), Path('/var/lib/snapd/desktop')]
    seen, out = set(), []
    for d in dirs:
        a = d / 'applications'
        if a not in seen and a.is_dir():
            seen.add(a)
            out.append(a)
    return out


def applications():
    """Every .desktop program: id -> (name, wm class, executable name). The first of an id found wins (as for launchers)."""
    apps = {}
    for folder in application_dirs():
        for f in sorted(folder.rglob('*.desktop')):
            app_id = str(f.relative_to(folder))[:-len('.desktop')].replace('/', '-')
            if app_id in apps:
                continue
            p = configparser.RawConfigParser(strict=False, interpolation=None)
            p.optionxform = str
            try:
                p.read(f, encoding='utf-8')
                e = p['Desktop Entry']
            except (configparser.Error, KeyError, UnicodeDecodeError, OSError):
                continue
            if e.get('Type', 'Application') != 'Application':
                continue
            exe = ''
            words = [w for w in (e.get('Exec') or '').split() if '=' not in w or w.startswith('/')]
            for w in words:
                if w in ('env', 'flatpak', 'run', 'snap') or w.startswith('-') or w.startswith('%'):
                    continue
                exe = w.strip('"').rsplit('/', 1)[-1]
                break
            apps[app_id] = (e.get('Name', app_id), (e.get('StartupWMClass') or '').lower(), exe.lower())
    return apps


UNIT = re.compile(r'^app-(?:([a-zA-Z]+)-)?(.+?)(?:-(\d+)\.scope|@[^.]*\.service|\.service|\.slice)$')
PLAIN = re.compile(r'^app-(.+?)(?:-(\d+)\.scope|@[^.]*\.service|\.service|\.slice)$')
# Launchers whose programs run in a sandbox of their own: the process seen here is not the one the unit was started with.
SANDBOXED = {'flatpak'}
# Terminals: what runs below one is what a person started there, not the program of the unit the terminal is in.
TERMINALS = {'kitty', 'alacritty', 'wezterm', 'wezterm-gui', 'foot', 'xterm', 'urxvt', 'konsole', 'tilix', 'terminator',
             'gnome-terminal-server', 'ptyxis', 'ptyxis-agent', 'kgx', 'xfce4-terminal', 'tmux', 'screen',
             # coding agents run commands for a person the same way (Claude's Code tab runs `claude` inside Claude)
             'claude', 'codex', 'opencode', 'aider', 'gemini'}
SHELLS = {'sh', 'bash', 'dash', 'zsh', 'fish', 'ksh', 'tcsh', 'csh', 'nu', 'xonsh'}


def units_of(pid):
    """The units GNOME put the process under (app-<launcher>-<id>-<pid>.scope): (id, launcher, the scope's first process),
    most specific first; a unit says what was launched, not what runs in it now (a terminal's or a desktop app's children
    stay in its scope)."""
    try:
        text = Path(f'/proc/{pid}/cgroup').read_text()
    except OSError:
        return []
    out, seen = [], set()
    for part in text.strip().rsplit(':', 1)[-1].split('/'):
        name = re.sub(r'\\x([0-9a-f]{2})', lambda m: chr(int(m.group(1), 16)), part)
        m = UNIT.match(name)
        if m and m.group(2) not in seen:
            seen.add(m.group(2))
            out.append((m.group(2), (m.group(1) or '').lower(), int(m.group(3)) if m.group(3) else 0))
        m = PLAIN.match(name)
        if m and m.group(1) not in seen:
            seen.add(m.group(1))
            out.append((m.group(1), '', int(m.group(2)) if m.group(2) else 0))
    return out


def stat_of(pid):
    """(parent, controlling terminal) of a process, (0, 0) when it is gone."""
    try:
        stat = Path(f'/proc/{pid}/stat').read_text()
        fields = stat[stat.rindex(')') + 2:].split()
        return int(fields[1]), int(fields[4])
    except (OSError, ValueError, IndexError):
        return 0, 0


def parent_of(pid):
    return stat_of(pid)[0]


def started_by(pid, leader):
    """Whether [pid] is [leader] or was started by it with no person in between: no terminal and no interactive shell
    (one with a controlling terminal) on the way up. A launcher script, Proton's python or an AppImage's AppRun runs with
    no terminal and does not count; the window's own process is never judged."""
    if not leader:
        return False
    for step in range(16):
        if pid == leader:
            return True
        if pid <= 1:
            return False
        parent, tty = stat_of(pid)
        if step:
            names = exe_names(pid)
            if any(n in TERMINALS for n in names) or (tty and any(n in SHELLS for n in names)):
                return False
        pid = parent
    return False


def unit_ids(pid, apps=None):
    """The unit ids that name this window's own program (see units_of): a sandboxed app's, the scope's first process
    itself or a program it started without a shell between, or a unit whose entry runs this very executable."""
    out = []
    exes = None
    for app_id, launcher, leader in units_of(pid):
        trusted = launcher in SANDBOXED or started_by(pid, leader)
        if not trusted and apps is not None:
            entry = apps.get(app_id) or next((v for k, v in apps.items() if k.lower() == app_id.lower()), None)
            if entry and entry[2]:
                exes = exe_names(pid) if exes is None else exes
                trusted = entry[2] in exes
        if trusted:
            out.append(app_id)
    return out


def exe_names(pid):
    names = []
    try:
        names.append(os.readlink(f'/proc/{pid}/exe').rsplit('/', 1)[-1].lower())
    except OSError:
        pass
    try:
        names.append(Path(f'/proc/{pid}/cmdline').read_bytes().split(b'\0')[0].decode('utf-8', 'replace').replace('\\', '/').rsplit('/', 1)[-1].lower())
    except OSError:
        pass
    return [n for n in names if n]


def match(apps, by_lower, pid, wm_names, app_ids=()):
    """The .desktop id of the program a window belongs to, or ''. By window class first: the side panel finds a program's
    windows by its entry's StartupWMClass and id, so an entry chosen that way opens this very window. Then by the id the
    program itself gives its window (GTK's application id, KDE's desktop file). A unit counts only where it is this
    window's own program (unit_ids): a calculator started from a terminal inside Claude's unit is no Claude window."""
    units = [by_lower.get(i.lower(), i) for i in (unit_ids(pid, apps) if pid else [])]
    by_class = [app_id for app_id, (_, wmc, _) in apps.items() if wmc and wmc in wm_names]
    for i in units:
        if i in by_class:
            return i
    if by_class:
        return by_class[0]
    for i in app_ids:
        if i and i.lower() in by_lower:
            return by_lower[i.lower()]
    for n in wm_names:
        if n in by_lower:
            return by_lower[n]
        for app_id in apps:
            if app_id.lower().endswith('.' + n):
                return app_id
    for i in units:
        if i in apps:
            return i
    exes = exe_names(pid) if pid else []
    for app_id, (_, _, exe) in apps.items():
        if exe and exe in exes:
            return app_id
    return ''


def activate(d, root, atom, wid):
    """Asks the window manager to make [wid] the active window, as a pager does; True once it is (within a second)."""
    from Xlib import X, protocol
    import time
    clients = root.get_full_property(atom('_NET_CLIENT_LIST'), X.AnyPropertyType)
    if not clients or wid not in list(clients.value):
        return False
    win = d.create_resource_object('window', wid)
    ev = protocol.event.ClientMessage(window=win, client_type=atom('_NET_ACTIVE_WINDOW'), data=(32, [2, X.CurrentTime, 0, 0, 0]))
    root.send_event(ev, event_mask=X.SubstructureRedirectMask | X.SubstructureNotifyMask)
    d.flush()
    deadline = time.monotonic() + 1.0
    while time.monotonic() < deadline:
        p = root.get_full_property(atom('_NET_ACTIVE_WINDOW'), X.AnyPropertyType)
        if p and p.value and p.value[0] == wid:
            return True
        time.sleep(0.05)
    return False


ACTIVATE = len(sys.argv) >= 2 and sys.argv[1] == 'activate'


def main():
    desk = desktop_display()
    if not desk:
        if ACTIVATE:
            sys.exit(1)                          # nothing was made active: never a success
        print(json.dumps({'known': False, 'windows': []}))
        return
    if desk.get('XAUTHORITY'):
        os.environ['XAUTHORITY'] = desk['XAUTHORITY']
    try:
        from Xlib import X, Xatom, display, error
        d = display.Display(desk['DISPLAY'])
    except Exception:
        if ACTIVATE:
            sys.exit(1)
        print(json.dumps({'known': False, 'windows': []}))
        return
    root = d.screen().root
    atom = d.intern_atom
    if ACTIVATE:
        if len(sys.argv) < 3:
            sys.exit(2)
        try:
            wid = int(sys.argv[2], 0)
        except ValueError:
            sys.exit(2)
        sys.exit(0 if activate(d, root, atom, wid) else 1)

    def prop(win, name, kind=X.AnyPropertyType):
        try:
            p = win.get_full_property(atom(name), kind)
            return p.value if p else None
        except error.XError:
            return None

    stacking = prop(root, '_NET_CLIENT_LIST_STACKING') or prop(root, '_NET_CLIENT_LIST') or []
    active = (prop(root, '_NET_ACTIVE_WINDOW') or [0])[0]
    normal = atom('_NET_WM_WINDOW_TYPE_NORMAL')
    skip = atom('_NET_WM_STATE_SKIP_TASKBAR')
    apps = applications()
    by_lower = {k.lower(): k for k in apps}
    cards = mirrored_windows()
    mirrors = session_mirrors()
    out = []
    for wid in reversed(list(stacking)):          # top of the stack (used last) first
        win = d.create_resource_object('window', wid)
        types = prop(win, '_NET_WM_WINDOW_TYPE') or []
        if types and normal not in types:
            continue
        if skip in (prop(win, '_NET_WM_STATE') or []):
            continue
        title = prop(win, '_NET_WM_NAME', atom('UTF8_STRING'))
        if isinstance(title, bytes):
            title = title.decode('utf-8', 'replace')
        if not title:
            t = prop(win, 'WM_NAME')
            title = t.decode('latin-1', 'replace') if isinstance(t, bytes) else (t or '')
        try:
            wm = win.get_wm_class() or ()
        except error.XError:
            wm = ()
        wm_names = [w.lower() for w in wm if w]
        pid = int((prop(win, '_NET_WM_PID') or [0])[0])
        if pid and agent_view(pid):
            continue
        own_ids = []
        for name in ('_GTK_APPLICATION_ID', '_KDE_NET_WM_DESKTOP_FILE'):
            v = prop(win, name, atom('UTF8_STRING'))
            if isinstance(v, bytes):
                own_ids.append(v.decode('utf-8', 'replace').strip().removesuffix('.desktop'))
        app = match(apps, by_lower, pid, wm_names, own_ids)
        if not title and not app:
            continue
        # Only a window whose title says it shows OpenCode ("OC | <conversation>", "OpenCode" on its home screen): a
        # terminal with OpenCode in one of its tabs runs every window in one process.
        tl = str(title)
        runs_opencode = shows_opencode(pid)
        names_opencode = runs_opencode and (tl.startswith('OC | ') or tl.strip() == 'OpenCode')
        out.append({
            'window': hex(wid), 'title': str(title)[:300], 'pid': int(pid), 'wmClass': wm[-1] if wm else '',
            'app': app, 'appName': apps[app][0] if app else '', 'active': wid == active,
            **({'card': cards[wid]} if wid in cards else {}),
            'openable': mirrors and bool(app) and not runs_opencode,
            **({'opencode': opencode_of(pid, tl)} if names_opencode else {}),
        })
    print(json.dumps({'known': True, 'windows': out}, ensure_ascii=False))


if __name__ == '__main__':
    try:
        main()
    except SystemExit:
        raise
    except Exception as e:                       # never a traceback for the gateway to parse
        if ACTIVATE:
            sys.exit(1)                          # an activation that broke off did not happen
        print(json.dumps({'known': False, 'windows': [], 'error': str(e)[:200]}))
        sys.exit(0)
