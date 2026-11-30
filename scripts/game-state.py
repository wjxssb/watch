#!/usr/bin/env python3
"""game-state.py set <phase> <app> <by> <why> | get  — the one record of what a game on the PC is doing, and why.

The user, 2026-11-30: the watch and the PC kept disagreeing (one side thought a game was closed, the other that it
was still cleaning up; one that it had started, the other that it had not), and nobody could tell what had happened on
either side. Before, the state was spread over separate marks (a launch claim, a quit mark, a failure note) and process
scans, and the watch pieced its own picture together from them and from its own timers. Now there is one record, kept
here, and the watch shows it as it is.

  set <phase> <app> <by> <why>   an actor's step: game-launch.sh (launching, refused), game-ctl.sh stop (quitting,
                                 ended, quit_failed); <by> is watch or pc; <why> is said to the wearer as it is
  get                            the record, first brought in line with what really runs (the reconciler: a game up is
                                 running, one its launcher prepares is preparing, one gone is ended, a launch that never
                                 produced anything in 90 s ended as not started), as JSON

Phases: idle, launching, preparing, running, quitting, ended, quit_failed, refused. Each change is an event (seq, t,
phase, app, by, why) kept in the record's history (the last 30). A scan that could not tell leaves the record as it
is ("known": false). The record: $XDG_RUNTIME_DIR/opencode-watch/game-state.json (its lock beside it).
"""
import fcntl
import json
import os
import subprocess
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
RUN = Path(os.environ.get('XDG_RUNTIME_DIR') or f'/run/user/{os.getuid()}') / 'opencode-watch'
STATE = RUN / 'game-state.json'
LOCK = RUN / 'game-state.lock'
PHASES = {'idle', 'launching', 'preparing', 'running', 'quitting', 'ended', 'quit_failed', 'refused'}
LAUNCH_GIVE_UP = 90          # s: a launch with nothing of the game by then did not start (launchers show up in seconds)
HISTORY = 30


def empty():
    return {'seq': 0, 'phase': 'idle', 'app': '', 'by': '', 'why': '', 'since': 0, 'history': []}


def load():
    try:
        st = json.loads(STATE.read_text())
        if isinstance(st, dict) and st.get('phase') in PHASES:
            return st
    except (OSError, ValueError):
        pass
    return empty()


def save(st):
    tmp = STATE.with_name(STATE.name + '.tmp')
    tmp.write_text(json.dumps(st, ensure_ascii=False))
    os.replace(tmp, STATE)


def event(st, phase, app, by, why):
    """One step: the record moves to it and keeps it in its history."""
    now = time.time()
    st['seq'] = int(st.get('seq', 0)) + 1
    st.update(phase=phase, app=app, by=by, why=why, since=now)
    st['history'] = (st.get('history') or [])[-(HISTORY - 1):] + [
        {'seq': st['seq'], 't': now, 'phase': phase, 'app': app, 'by': by, 'why': why}]


def apps():
    """[(app name, game id)] of the Sunshine apps started through game-launch.sh (steam:<appid> | nexus:<folder>)."""
    cfg = Path(os.environ.get('XDG_CONFIG_HOME') or Path.home() / '.config') / 'sunshine/apps.json'
    out = []
    for a in json.loads(cfg.read_text()).get('apps', []):
        name = str(a.get('name', ''))
        cmd = str((a.get('detached') or [''])[0] or '')
        if 'game-launch.sh' not in cmd:
            continue
        if 'steam://rungameid/' in cmd:
            out.append((name, 'steam:' + cmd.split('steam://rungameid/', 1)[1].split()[0].strip('"\'')))
        elif ' nexus' in cmd:
            out.append((name, 'nexus:' + '-'.join(name.split())))
    return out


OWN_HELPERS = {'xalia.exe', 'services.exe', 'winedevice.exe', 'plugplay.exe', 'explorer.exe', 'rpcss.exe', 'svchost.exe',
               'tabtip.exe', 'conhost.exe', 'steam.exe', 'start.exe', 'wineboot.exe', 'winemenubuilder.exe',
               'steamwebhelper.exe', 'steamservice.exe', 'rundll32.exe', 'cmd.exe'}


def scan(ident):
    """(up, any, known) of one game: its own program runs, anything of it runs (its launcher preparing it too)."""
    r = subprocess.run(['/usr/bin/python3', '-I', str(HERE / 'game-procs.py'), 'of', ident],
                       capture_output=True, text=True, timeout=10)
    names = [line.split(' ', 1)[1] for line in r.stdout.splitlines() if ' ' in line]
    up = any(n.lower().endswith('.exe') and n.lower() not in OWN_HELPERS for n in names)
    return up, bool(names), r.returncode == 0


def alive(pid):
    try:
        os.kill(int(pid), 0)
        return True
    except (ValueError, ProcessLookupError):
        return False
    except PermissionError:
        return True


def reconcile(st):
    """The record brought in line with the PC; False when what runs could not be told (the record is left as it is)."""
    now = time.time()
    # A quit at work (its worker's mark, alive): quitting, whatever the scans say meanwhile.
    try:
        who, _, pid = (RUN / 'game-cancelling').read_text().split('\n')[:3]
        if alive(pid):
            if st['phase'] != 'quitting' or st['app'] != who:
                event(st, 'quitting', who, 'watch', '正在关闭')
            return True
    except (OSError, ValueError):
        pass
    up = prep = ''
    known = True
    for name, ident in apps():
        u, a, k = scan(ident)
        known = known and k
        if u and not up:
            up = name
        elif a and not prep:
            prep = name
    phase, app = st['phase'], st['app']
    if up:
        # A quit that could not finish stays said while that game still runs.
        if phase == 'quit_failed' and app == up:
            return True
        if phase != 'running' or app != up:
            ours = app == up and phase in ('launching', 'preparing')
            event(st, 'running', up, 'watch' if ours else 'pc', '在电脑上运行' if ours else '在电脑上开的')
        return True
    if prep:
        if phase != 'preparing' or app != prep:
            ours = app == prep and phase == 'launching'
            event(st, 'preparing', prep, 'watch' if ours else 'pc', '启动器正在准备')
        return True
    if not known:
        return False               # nothing seen, but not everything could be looked at: no change on a guess
    if phase in ('running', 'preparing', 'quit_failed'):
        event(st, 'ended', app, 'pc', '在电脑上关掉了' if phase != 'preparing' else '启动器停下了，没有开起来')
    elif phase == 'launching' and now - float(st.get('since') or 0) > LAUNCH_GIVE_UP:
        event(st, 'ended', app, 'pc', '没有开起来：启动器没有运行它')
    return True


def main(argv):
    RUN.mkdir(parents=True, exist_ok=True)
    with open(LOCK, 'w') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        st = load()
        if argv[:1] == ['set'] and len(argv) == 5 and argv[1] in PHASES and argv[3] in ('watch', 'pc'):
            event(st, argv[1], argv[2][:200], argv[3], argv[4][:300])
            save(st)
            return 0
        if argv == ['get']:
            before = st.get('seq')
            try:
                known = reconcile(st)
            except (OSError, ValueError, subprocess.SubprocessError):
                known = False
            if st.get('seq') != before:
                save(st)
            out = dict(st, known=known, history=st.get('history', [])[-10:])
            sys.stdout.write(json.dumps(out, ensure_ascii=False) + '\n')
            return 0
    sys.stderr.write('usage: game-state.py set <phase> <app> <watch|pc> <why> | get\n')
    return 2


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
