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
PROC_ID = __import__('re').compile(r'[0-9]+:[0-9]+')
PHASES = {'idle', 'launching', 'preparing', 'running', 'quitting', 'ended', 'quit_failed', 'refused'}
LAUNCH_GIVE_UP = 90          # s: a launch with nothing of the game by then did not start (launchers show up in seconds)
HISTORY = 30


def boot_id():
    try:
        return Path('/proc/sys/kernel/random/boot_id').read_text().strip()
    except OSError:
        return ''


def empty():
    # epoch: this record's own life (a new one after a reboot, when the runtime folder is gone): step numbers are
    # compared only within one epoch. gen: which run of a game (a new one each time a game starts anew).
    return {'seq': 0, 'phase': 'idle', 'app': '', 'by': '', 'why': '', 'since': 0, 'history': [],
            'epoch': boot_id()[:8] + '-' + os.urandom(4).hex(), 'gen': 0}


def load():
    try:
        st = json.loads(STATE.read_text())
        if isinstance(st, dict) and st.get('phase') in PHASES:
            st.setdefault('epoch', boot_id()[:8] + '-' + os.urandom(4).hex())
            st.setdefault('gen', 0)
            return st
    except (OSError, ValueError):
        pass
    return empty()


def save(st):
    tmp = STATE.with_name(STATE.name + '.tmp')
    tmp.write_text(json.dumps(st, ensure_ascii=False))
    os.replace(tmp, STATE)


AFTER = []                   # steps to take once the record is saved (outside its lock)


def event(st, phase, app, by, why, current=True, cause='', stuck='', new_run=False):
    """One step: kept in the history, and (unless [current] is False) what the record says now. [cause]: what a
    quit_failed is about ("launcher": the game is gone but the Nexus launcher could not be closed; "": the game)."""
    now = time.time()
    st['seq'] = int(st.get('seq', 0)) + 1
    if current:
        st.pop('gone_since', None)      # an absence is timed for the state it was seen in, never carried into a new one
        # A new run of a game: a launch, or a game seen starting while none of it was going on before.
        going = st.get('phase') in ('launching', 'preparing', 'running', 'quitting', 'quit_failed')
        if new_run or phase == 'launching' or (phase in ('preparing', 'running') and (not going or st.get('app') != app)):
            st['gen'] = int(st.get('gen', 0)) + 1
            st.pop('run_ids', None)       # a new run collects its own launcher processes
            st['run_by'] = by             # who started this run (the watch's launch, or the PC itself)
        if phase == 'launching':
            st.pop('handback', None)      # games wanted again: no hand-back to the models any more
        if phase == 'ended' and st.get('run_by') == 'watch' and \
                st.get('phase') in ('launching', 'running', 'preparing', 'quitting', 'quit_failed'):
            # A game the watch started is over (quit in the game, closed on the PC, or a launch that never got going):
            # the NVIDIA cards go back to the local models. Kept as owed until done (the gateway tries again while
            # anything refuses it for now: a game starting, a scan that failed, the switch busy), tried at once too.
            # Unless the wearer chose games during this very run (latest explicit choice wins over the automatic one).
            if st.get('keep_games_gen') != st.get('gen'):
                st['handback'] = 'pending'
                st['handback_since'] = now
                AFTER.append('to-models')
        # Durations on the monotonic clock (a PC clock set back never freezes them); the wall clock only to show.
        st.update(phase=phase, app=app, by=by, why=why, since=now, since_mono=time.monotonic(), cause=cause)
    if cause == 'launcher':
        # The stuck Nexus launcher is owed a close, whatever the record shows meanwhile: that very process ("pid:start"
        # each, its start time against a reused pid), never a launcher opened later.
        st['owed'] = 'launcher'
        st['owed_procs'] = [p for p in stuck.split() if PROC_ID.fullmatch(p)]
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


SCAN_BUDGET = 3.0            # s for all scans together: under the gateway's 4 s, so a slow scan ends here, as not known


def scan(ident, timeout):
    """(up, any, known, run ids) of one game: its own program runs, anything of it runs (its launcher preparing it
    too), and its launcher's run processes as "pid:start" (a different set is a different run)."""
    r = subprocess.run(['/usr/bin/python3', '-I', str(HERE / 'game-procs.py'), 'of', ident],
                       capture_output=True, text=True, timeout=timeout)
    rows = [line.split(' ', 1) for line in r.stdout.splitlines() if ' ' in line]
    names = [n for _, n in rows]
    up = any(n.lower().endswith('.exe') and n.lower() not in OWN_HELPERS for n in names)
    runs = {i for i in (proc_id(p) for p, n in rows if run_process(p, n)) if i}
    return up, bool(names), r.returncode == 0, runs


def run_process(pid, name):
    """A launcher's own process for one run of a game: Steam's reaper, Nexus's "xodus-cli run" (its other commands are
    short errands, not a run)."""
    low = name.lower()
    if low == 'reaper':
        return True
    if low != 'xodus-cli':
        return False
    try:
        return Path(f'/proc/{pid}/cmdline').read_bytes().split(b'\0')[1:2] == [b'run']
    except OSError:
        return False


def alive(pid):
    try:
        os.kill(int(pid), 0)
        return True
    except (ValueError, ProcessLookupError):
        return False
    except PermissionError:
        return True


def quit_alive():
    """A quit worker is at work: its mark names a process (pid and start time) that still runs as that very process; a
    mark left by a worker that died (its pid perhaps reused since) is stale."""
    try:
        lines = (RUN / 'game-cancelling').read_text().split('\n')
        pid, start = lines[2], (lines[3] if len(lines) > 3 else '')
    except (OSError, IndexError):
        return False
    return bool(start) and proc_id(pid) == f'{pid}:{start}' if pid.isdigit() else False


def launch_worker_alive(app, cancelled=False):
    """The launch claim of [app] names its worker (line 5, "pid:start": game-launch.sh, then gpu-mode) and that very
    process still runs: the launch can still start the game. With [cancelled]: also a claim a quit marked cancelled
    whose quit still watches it (line 6, that quit worker), until it has ended what that launch handed over."""
    try:
        lines = (RUN / 'game-launching').read_text().split('\n')
    except OSError:
        return False
    if len(lines) < 5 or lines[0] != app:
        return False
    alive = lambda i: bool(PROC_ID.fullmatch(i)) and proc_id(i.split(':')[0]) == i
    if alive(lines[4]):
        return True
    return cancelled and lines[1].startswith('cancelled-') and len(lines) > 5 and alive(lines[5])


def observe():
    """What runs, scanned outside the record's lock: (up app, preparing app, all known, a quit worker alive)."""
    quitting = quit_alive()
    up = prep = ''
    known = True
    runs = {}
    deadline = time.monotonic() + SCAN_BUDGET
    for name, ident in apps():
        left = deadline - time.monotonic()
        if left < 0.1:
            raise TimeoutError('scans took too long')     # not known (the absence timer starts over)
        u, a, k, r = scan(ident, left)
        known = known and k
        runs[name] = r
        if u and not up:
            up = name
        elif a and not prep:
            prep = name
    return up, prep, known, quitting, launcher_alive(), runs


def proc_id(pid):
    """"pid:start" of a running process (its start time from /proc, against a reused pid), "" when it is gone."""
    try:
        stat = Path(f'/proc/{int(pid)}/stat').read_text()
        return f'{int(pid)}:' + stat.rsplit(')', 1)[1].split()[19]
    except (OSError, ValueError, IndexError):
        return ''


def launcher_alive():
    """"pid:start" of each Nexus launcher process now (its program is …/xodus-nexus.bin; tests give their own pattern)."""
    pat = os.environ.get('OCW_NEXUS_LAUNCHER_PATTERN') or r'^[^ ]*/xodus-nexus\.bin( |$)'
    r = subprocess.run(['pgrep', '-u', str(os.getuid()), '-f', pat], capture_output=True, text=True, timeout=2)
    if r.returncode not in (0, 1):
        raise OSError('pgrep failed')
    return {i for i in (proc_id(p) for p in r.stdout.split()) if i}


GONE_AFTER = 5               # s with nothing of a game seen before it counts as ended (a launcher may hand over)


def same_run(st, app, runs):
    """Whether what runs now for [app] is still the record's run: False when its launcher's run processes are all
    different from those seen in this run (closed and started again between two looks); the record keeps them."""
    now = set(runs.get(app) or ())
    before = set(st.get('run_ids') or ())
    going = st.get('phase') in ('preparing', 'running', 'quitting', 'quit_failed')
    if going and st.get('app') == app and before and now and not (before & now):
        return False
    return True


def note_run(st, app, runs):
    # The run's launcher processes seen now (those that ended are no proof of anything any more).
    now = set(runs.get(app) or ())
    if now and st.get('app') == app:
        st['run_ids'] = sorted(now)[:8]


def present(st, seen):
    """Whether anything of the record's game (its program, or its launcher preparing it) was seen just now; None when
    what runs could not be told."""
    if seen is None or not seen[2]:
        return None
    return bool(st.get('app')) and st['app'] in (seen[0], seen[1])


def reconcile(st, seen):
    """The record brought in line with what was seen. Never touches a quit's own steps: the quit worker writes
    quitting and its outcome. Returns whether what runs was fully known."""
    up, prep, known, quitting, launcher, runs = seen
    now = time.time()
    phase, app = st['phase'], st['app']
    # The owed close of a stuck Nexus launcher is settled once no launcher runs (closed on the PC, or by a launch),
    # whatever game runs or is prepared meanwhile.
    if st.get('owed') == 'launcher' and not set(st.get('owed_procs') or []) & launcher:
        st.pop('owed', None); st.pop('owed_procs', None)      # that very launcher is gone (a newer one is not it)
    if quitting:
        return known                 # a quit at work: its worker owns the record until it has written its outcome
    if up:
        st.pop('gone_since', None)
        if not same_run(st, up, runs):
            # Closed and started again between two looks: a new run (a stop meant for the old one is refused).
            st.pop('run_ids', None)
            event(st, 'running', up, 'pc', '又开了一局', new_run=True)
            note_run(st, up, runs)
            return known
        note_run(st, up, runs)
        if phase == 'quit_failed' and app == up:
            return known             # a quit that could not finish stays said while that game still runs
        if phase != 'running' or app != up:
            ours = app == up and phase in ('launching', 'preparing')
            if phase == 'quitting' and app == up:
                event(st, 'running', up, 'pc', '还在运行：关闭没有完成')        # a quit that ended without its outcome
            else:
                event(st, 'running', up, 'watch' if ours else 'pc', '在电脑上运行' if ours else '在电脑上开的')
        return known
    if prep:
        st.pop('gone_since', None)
        if not same_run(st, prep, runs):
            st.pop('run_ids', None)
            event(st, 'preparing', prep, 'pc', '又开了一局', new_run=True)
            note_run(st, prep, runs)
            return known
        note_run(st, prep, runs)
        if phase == 'quit_failed' and app == prep:
            return known
        if phase != 'preparing' or app != prep:
            ours = app == prep and phase == 'launching'
            event(st, 'preparing', prep, 'watch' if ours else 'pc', '启动器正在准备')
        return known
    if not known:
        st.pop('gone_since', None)   # not everything could be looked at: no change on a guess, and the absence starts over
        return False
    # A quit whose game is gone but whose stuck Nexus launcher could not be closed: said until that launcher is gone
    # (the next launch would be refused by it), then ended.
    if phase == 'quit_failed' and st.get('cause') == 'launch' and launch_worker_alive(app, cancelled=True):
        return True                  # a launch that could not be stopped yet: uncertain while its worker can still start it
    if phase == 'quit_failed' and st.get('cause') == 'launcher':
        # The game is gone (had anything of it run, the branches above kept it). Said while the stuck launcher is still
        # owed a close; once that is settled (a launcher running now is a new one), ended.
        if st.get('owed') != 'launcher':
            event(st, 'ended', app, 'pc', 'Nexus 启动器已经关掉了')
        return True
    if phase in ('running', 'preparing', 'quitting', 'quit_failed'):
        # Gone only once nothing of it has been seen for a few seconds (one empty scan is no proof). A quit that could
        # not finish ends too once its game is gone (closed on the PC, as asked): its failure stays in the history.
        since = float(st.setdefault('gone_since', time.monotonic()))
        if time.monotonic() - since >= GONE_AFTER:
            st.pop('gone_since', None)
            why = {'running': '在电脑上关掉了', 'preparing': '启动器停下了，没有开起来',
                   'quitting': '已不在运行（关闭的结果没有记下）', 'quit_failed': '已经关掉了（在电脑上）'}[phase]
            event(st, 'ended', app, 'pc', why)
    elif phase == 'launching' and time.monotonic() - float(st.get('since_mono') or 0) > LAUNCH_GIVE_UP \
            and not launch_worker_alive(app):
        # (While the launch's own worker still runs, a GPU switch can take minutes: it is still launching, and a quit
        # can still cancel it.)
        # Said as what it is: nothing of it came in 90 s. Should it still start later, the record follows (running).
        event(st, 'ended', app, 'pc', '还没开起来：启动器 90 秒没有动静')
    return True


def main(argv):
    RUN.mkdir(parents=True, exist_ok=True)
    if argv[:1] == ['set'] and len(argv) in (5, 6, 7) and argv[1] in PHASES and argv[3] in ('watch', 'pc'):
        with open(LOCK, 'w') as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            st = load()
            # A launch refused while a quit is at work: kept in the history (the loading screen reads it there), the
            # record still says the quit (its worker owns it until it writes its outcome).
            busy = argv[1] == 'refused' and (
                (st['phase'] == 'quitting' and quit_alive()) or
                # A refusal while a run is going (another client's launch, a second tap): that run stays what the record
                # says; the refusal is history only (the loading screen reads it there).
                st['phase'] in ('launching', 'preparing', 'running', 'quit_failed') or
                # (Nor while a launch a quit could not stop yet is still said: it can still start its game.)
                (st['phase'] == 'quit_failed' and st.get('cause') == 'launch' and launch_worker_alive(st['app'], cancelled=True)))
            event(st, argv[1], argv[2][:200], argv[3], argv[4][:300], current=not busy,
                  cause=(argv[5] if len(argv) >= 6 else '')[:20], stuck=argv[6] if len(argv) == 7 else '')
            save(st)
        return 0
    if argv[:1] == ['confirm'] and len(argv) == 3:
        # The game confirmed on the PC's screen: running, only if the record is still the step it was read at, for that
        # game, still launching or preparing (a quit's outcome written meanwhile is never overwritten).
        with open(LOCK, 'w') as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            st = load()
            if str(st.get('seq')) == argv[1] and st['app'] == argv[2] and st['phase'] in ('launching', 'preparing'):
                event(st, 'running', argv[2], 'watch', '游戏已经在电脑屏幕上')
                save(st)
                return 0
        return 1
    if argv[:1] == ['is-run'] and len(argv) == 4:
        # Exit 0 when the record is on that run: epoch, gen, game; the record first brought in line with what runs now
        # (a game closed and opened again on the PC since the last look is a new run, never the one asked about).
        # Printed: that run's launcher processes from the very scan it was judged on (a quit binds itself to them; a
        # separate later scan could already see a newer run). Exit 3: what runs could not be told (nothing is bound).
        st, known, seen = refresh()
        if not (st.get('epoch') == argv[1] and str(st.get('gen', 0)) == argv[2] and st.get('app') == argv[3]):
            return 1
        if seen is None or not known:
            return 3
        sys.stdout.write(' '.join(sorted(seen[5].get(argv[3]) or ())))
        return 0
    if argv == ['gen']:
        # Which run of which game the record is on: "<gen> <app>".
        st = load()
        sys.stdout.write(f"{st.get('gen', 0)} {st.get('app', '')}")
        return 0
    if argv[:1] == ['run-ids'] and len(argv) == 2:
        # The launcher run processes of that game now ("pid:start" each); exit 3 when they could not be told.
        ident = dict(apps()).get(argv[1])
        if not ident:
            return 2
        try:
            _, _, known, runs = scan(ident, SCAN_BUDGET)
        except (OSError, subprocess.SubprocessError):
            return 3
        sys.stdout.write(' '.join(sorted(runs)))
        return 0 if known else 3
    if argv[:1] == ['handback'] and len(argv) == 2 and argv[1] in ('pending', 'auto', 'games', 'clear', 'settled', 'settled-games'):
        # Where the NVIDIA cards are wanted, kept until they are there (the gateway works towards it, also after a
        # restart): pending (back to the local models), games (to games once the switch under way is done); clear (no
        # longer wanted); settled (the models have them: only an owed "pending" goes).
        with open(LOCK, 'w') as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            st = load()
            # The wearer's own choice (pending: models; games) is the latest word: games also holds for the run going on
            # now (its end gives no automatic hand-back), models lifts that. auto: the hand-back after a watch quit, only
            # while no games choice holds for that run.
            if argv[1] == 'auto':
                if st.get('keep_games_gen') == st.get('gen'):
                    return 1              # (said by its exit: no hand-back is started)
                argv[1] = 'pending'
            elif argv[1] == 'games':
                st['keep_games_gen'] = st.get('gen')
            elif argv[1] == 'pending':
                st.pop('keep_games_gen', None)
            if argv[1] in ('pending', 'games'):
                if st.get('handback') != argv[1]:
                    st['handback'] = argv[1]; st['handback_since'] = time.time()
                save(st)
                return 0
            elif argv[1] == 'settled' and st.get('handback') != 'pending':
                return 0
            elif argv[1] == 'settled-games' and st.get('handback') != 'games':
                return 0                  # (games are with the cards: only a "games" still wanted goes)
            elif st.pop('handback', None) is None:
                return 0
            else:
                st.pop('handback_since', None)
            save(st)
        return 0
    if argv[:1] == ['new-run'] and len(argv) == 2:
        # A quit found its game closed and opened again on the PC meanwhile: the record moves to a new run at once (a
        # stop still on its way for the old one is then refused), before the next look fills in the rest.
        with open(LOCK, 'w') as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            st = load()
            st.pop('run_ids', None)
            event(st, 'running', argv[1][:200], 'pc', '又开了一局', new_run=True)
            save(st)
        return 0
    if argv[:1] == ['signal'] and len(argv) >= 2 and argv[1] in ('TERM', 'KILL'):
        # Signals each "pid:start" only while it is still that very process: a pidfd taken first, then its start time
        # checked (the pidfd cannot come to mean another process), then the signal through it. Prints those signalled.
        import signal as sg
        sent = []
        for i in argv[2:]:
            if not PROC_ID.fullmatch(i):
                continue
            try:
                fd = os.pidfd_open(int(i.split(':')[0]))
            except OSError:
                continue
            try:
                if proc_id(i.split(':')[0]) == i:
                    sg.pidfd_send_signal(fd, getattr(sg, 'SIG' + argv[1]))
                    sent.append(i)
            except OSError:
                pass
            finally:
                os.close(fd)
        sys.stdout.write(' '.join(sent))
        return 0
    if argv == ['owed-ids']:
        # The stuck launcher processes still owed a close, as "pid:start" (signalled only while still those processes).
        sys.stdout.write(' '.join(p for p in load().get('owed_procs') or [] if proc_id(p.split(':')[0]) == p))
        return 0
    if argv == ['quit-alive']:
        return 0 if quit_alive() else 1
    if argv == ['owed']:
        # What is still owed after a quit: "launcher" (a stuck Nexus launcher to close), "" nothing.
        sys.stdout.write(load().get('owed') or '')
        return 0
    if argv == ['owed-pids']:
        # The pids of the stuck launcher processes still owed a close and still the same processes (start time).
        sys.stdout.write(' '.join(p.split(':')[0] for p in load().get('owed_procs') or [] if proc_id(p.split(':')[0]) == p))
        return 0
    if argv == ['paid']:
        # The owed launcher was closed (by a launch or a quit that closed it).
        with open(LOCK, 'w') as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            st = load()
            if st.pop('owed', None) is not None:
                st.pop('owed_procs', None)
                save(st)
        return 0
    if argv != ['get']:
        sys.stderr.write('usage: game-state.py set <phase> <app> <watch|pc> <why> | get\n')
        return 2
    st, known, seen = refresh()
    out = dict(st, known=known, history=st.get('history', [])[-10:], present=present(st, seen) if known else None)
    out.pop('gone_since', None); out.pop('run_ids', None)
    sys.stdout.write(json.dumps(out, ensure_ascii=False) + '\n')
    return 0


def refresh():
    """The record brought in line with a scan of what runs now: (record, fully known, what was seen)."""
    # Scanned without the lock (an actor's step is never held up behind a scan), then applied under it, and only when
    # no step was written since the scan began (a scan older than a quit's outcome never overrides it).
    started = load().get('seq')          # the record's revision before the scan (never the wall clock)
    try:
        seen = observe()
    except (OSError, ValueError, subprocess.SubprocessError):
        seen = None
    with open(LOCK, 'w') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        st = load()
        known = False
        if st.get('seq') == started:
            def mark(): return (st.get('seq'), st.get('gone_since'), st.get('owed'), tuple(st.get('owed_procs') or []),
                                tuple(st.get('run_ids') or []))
            before = mark()
            if seen is not None:
                known = reconcile(st, seen)
            else:
                st.pop('gone_since', None)       # the scan failed: not known, and an absence being timed starts over
            if mark() != before:
                save(st)
    after()
    return st, known, seen


def after():
    if 'to-models' in AFTER:
        AFTER.clear()
        subprocess.Popen(['setsid', '-f', str(HERE / 'game-ctl.sh'), 'to-models'], stdin=subprocess.DEVNULL,
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
