#!/usr/bin/env python3
"""The sound of a stream to the watch: only what was opened, and the PC keeps playing as it was.

Sunshine records one sink of ours (sunshine.conf audio_sink = opencode-watch-stream). An always-on router
(stream-audio.py run, opencode-watch-stream-audio.service) keeps the sink there, keeps the PC's own output the default
(Sunshine makes its sink the default when a stream starts or resumes, whatever the client asks: put back at once, a
blip of a fraction of a second), and while Sunshine records, sends the current app's sound into it. The apps say which
(apps.json prep-cmd):
  stream-audio.py start game steam:<appid>|nexus   that game's own streams (only them) go to the watch
  stream-audio.py start desktop                    the whole desktop is copied to the watch (the PC still plays it)
  stream-audio.py stop                             nothing goes to the watch
Not recording (the wearer left the picture, a game goes on): everything plays on the PC as usual."""
import json
import os
import signal
import subprocess
import sys
import time
from pathlib import Path

SINK = 'opencode-watch-stream'
HERE = Path(__file__).resolve().parent
STATE = Path(os.environ.get('XDG_RUNTIME_DIR') or f'/run/user/{os.getuid()}') / 'opencode-watch' / 'stream-audio'


def dump():
    """The PipeWire graph, or None when it could not be read (never taken as an empty graph)."""
    try:
        r = subprocess.run(['pw-dump'], capture_output=True, text=True, timeout=5)
        objects = json.loads(r.stdout) if r.returncode == 0 and r.stdout.strip() else None
        return objects if isinstance(objects, list) and objects else None
    except (OSError, ValueError, subprocess.SubprocessError):
        return None


def nodes(objects, cls):
    return [o for o in objects if o.get('type') == 'PipeWire:Interface:Node' and (o.get('info', {}).get('props', {}).get('media.class') == cls)]


def sink_id(objects=None):
    for n in nodes(objects if objects is not None else (dump() or []), 'Audio/Sink'):
        if n['info']['props'].get('node.name') == SINK:
            return n['id']
    return None


def ensure_sink():
    if sink_id() is not None:
        return
    subprocess.run(['pw-cli', 'create-node', 'adapter', json.dumps({
        'factory.name': 'support.null-audio-sink', 'node.name': SINK, 'node.description': 'OpenCode Watch 串流',
        'media.class': 'Audio/Sink', 'audio.position': 'FL,FR', 'object.linger': True, 'monitor.channel-volumes': True,
        'node.virtual': True})], capture_output=True, timeout=5)
    for _ in range(20):
        if sink_id() is not None:
            return
        time.sleep(0.1)


def remove_sink():
    i = sink_id()
    if i is not None:
        subprocess.run(['pw-cli', 'destroy', str(i)], capture_output=True, timeout=5)


def set_target(node, target):
    """True when PipeWire took it."""
    try:
        if target is None:
            return subprocess.run(['pw-metadata', '-d', str(node), 'target.object'], capture_output=True, timeout=5).returncode == 0
        return subprocess.run(['pw-metadata', str(node), 'target.object', target], capture_output=True, timeout=5).returncode == 0
    except (OSError, subprocess.SubprocessError):
        return False


def game_pids(ident):
    """The game's process ids, and whether the scan was complete (False: not known; what it found is still given)."""
    if ident.startswith('pid:'):            # the tests: one process given by its id
        return {int(ident[4:])}, True
    r = subprocess.run([str(HERE / 'game-ctl.sh'), 'pids', ident], capture_output=True, text=True, timeout=10)
    return {int(p) for p in r.stdout.split() if p.isdigit()}, r.returncode == 0


def default_sink():
    out = subprocess.run(['pw-metadata', '0', 'default.audio.sink'], capture_output=True, text=True, timeout=5).stdout
    for line in out.splitlines():
        if "key:'default.audio.sink'" in line and '"name"' in line:
            return line.split('"name":"', 1)[1].split('"', 1)[0]
    return ''


def node_id(objects, name):
    for n in nodes(objects, 'Audio/Sink'):
        if n['info']['props'].get('node.name') == name:
            return n['id']
    return None


def recording(objects):
    """Sunshine is recording the sink right now (a stream to the watch is live)."""
    if os.environ.get('OCW_STREAM_AUDIO_TEST_RECORDING') == '1':
        return True                        # the tests: as if Sunshine recorded
    for n in nodes(objects, 'Stream/Input/Audio'):
        p = n['info']['props']
        if 'sunshine' in (str(p.get('application.process.binary', '')) + str(p.get('application.name', '')) + str(p.get('node.name', ''))).lower():
            return True
    return False


def targets(objects):
    """Each stream's own chosen output (target.object in the default metadata), by node id."""
    out = {}
    for o in objects:
        if o.get('type') == 'PipeWire:Interface:Metadata' and o.get('props', {}).get('metadata.name') == 'default':
            for m in o.get('metadata') or []:
                if m.get('key') == 'target.object':
                    out[m.get('subject')] = m.get('value')
    return out


def current():
    """The app streamed now, as its prep-cmd said; not said (a session from before the router, resumed): a game of
    Sunshine's list that runs, else the desktop."""
    try:
        c = json.loads((STATE / 'current').read_text())
        return ('', '') if c.get('kind') == 'none' else (c.get('kind', ''), c.get('ident', ''))
    except (OSError, ValueError):
        pass
    try:
        apps = json.loads((Path.home() / '.config/sunshine/apps.json').read_text()).get('apps', [])
    except (OSError, ValueError):
        apps = []
    for a in apps:
        do = ' '.join(c.get('do', '') for c in a.get('prep-cmd', []))
        if ' start game ' in do:
            ident = do.split(' start game ', 1)[1].split()[0]
            if subprocess.run([str(HERE / 'game-ctl.sh'), 'has', ident], capture_output=True, timeout=10).returncode == 0:
                return 'game', ident
    return 'desktop', ''


def run():
    """Always on (opencode-watch-stream-audio.service): the sink is there for Sunshine to record, the PC's own output
    stays the PC's (Sunshine makes the sink the default when a stream starts or resumes: put back at once), and only
    while Sunshine records does the watch get sound: the current app's (apps.json prep-cmd says which: a game's own
    streams moved into the sink, or the whole desktop copied into it). Not recording: everything plays on the PC."""
    STATE.mkdir(parents=True, exist_ok=True)
    # moved: node id -> its own target before (None: it followed the default); pinned: Sunshine's recordings held.
    moved, copy, home, pinned, copy_of = {}, None, '', set(), ''

    def save():
        tmp = STATE / 'pending.new'
        tmp.write_text(json.dumps([[k[0], k[1], v] for k, v in moved.items()]))
        tmp.replace(STATE / 'pending')

    def put_back():
        nonlocal copy
        # Each goes back, checked first on a fresh graph to be the very stream (its id and serial: ids are reused); one
        # gone is forgotten; one PipeWire did not take, or a graph that could not be read, is kept and tried again.
        if moved:
            fresh = dump()
            if fresh is not None:
                there = {(o['id'], o.get('info', {}).get('props', {}).get('object.serial')) for o in fresh if o.get('type') == 'PipeWire:Interface:Node'}
                for key, before in list(moved.items()):
                    if key not in there:
                        del moved[key]
                    elif set_target(key[0], before if isinstance(before, str) and before and before != SINK else None):
                        del moved[key]
            save()
        if copy:
            copy.terminate()
            copy = None

    stopping = []

    def asked_to_stop(*_):
        stopping.append(True)               # handled between steps, never in the middle of a move

    def end():
        for _ in range(3):                      # a restore PipeWire did not take: tried again, then kept for next time
            put_back()
            if not moved:
                break
            time.sleep(0.2)
        save()
        sys.exit(0)
    # What was moved (and where each goes back to) is kept on disk as it changes: restores owed by a run that ended
    # (or crashed) are still owed by the next one, while those streams live.
    try:
        for node, serial, before in json.loads((STATE / 'pending').read_text()):
            moved[(node, serial)] = before
    except (OSError, ValueError, TypeError):
        pass
    signal.signal(signal.SIGTERM, asked_to_stop)

    def pin_recordings(objects):
        """Sunshine's recording held on the sink (it would follow the default back to the PC's own output)."""
        for n in nodes(objects, 'Stream/Input/Audio'):
            p = n['info']['props']
            key = (n['id'], p.get('object.serial'))
            if 'sunshine' in (str(p.get('application.process.binary', '')) + str(p.get('application.name', ''))).lower() and key not in pinned:
                if set_target(n['id'], SINK):       # not taken: tried again next time, while it records
                    pinned.add(key)

    def remember_home():
        if home:
            try:
                tmp = STATE / 'home.new'
                tmp.write_text(home)
                tmp.replace(STATE / 'home')
            except OSError:
                pass

    def restore_home(objects=None):
        """The PC's own output made the default again (once Sunshine's recording is on the sink)."""
        if not home:
            return
        objects = objects if objects is not None else (dump() or [])
        i = node_id(objects, home)
        if i is not None:
            try:
                subprocess.run(['wpctl', 'set-default', str(i)], capture_output=True, timeout=5)
            except (OSError, subprocess.SubprocessError):
                pass                             # tried again by the loop within a second

    def keep_home():
        # The default output, as it changes (no polling): the PC's own is remembered; the sink made the default by
        # Sunshine is undone the moment it happens. The watcher is started again if it ever ends or fails.
        nonlocal home
        while True:
            try:
                watch = subprocess.Popen(['pw-metadata', '-m', '0', 'default.audio.sink'], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)
                for line in watch.stdout:
                    if "key:'default.audio.sink'" not in line or '"name"' not in line:
                        continue
                    name = line.split('"name":"', 1)[1].split('"', 1)[0]
                    if name != SINK:
                        home = name
                        remember_home()
                        continue
                    objects = []
                    for _ in range(60):
                        objects = dump() or []
                        if recording(objects):
                            break
                        time.sleep(0.05)
                    pin_recordings(objects)          # held on the sink first, then the PC's output back
                    restore_home(objects)
            except Exception:  # noqa: BLE001 - whatever it was, the watcher comes back
                pass
            time.sleep(1)
    # The PC's own output: kept on disk as well, so a restart while the sink is still the default can put it back.
    now = default_sink()
    if now and now != SINK:
        home = now
    else:
        try:
            home = (STATE / 'home').read_text().strip()
        except OSError:
            home = ''
    remember_home()
    import threading
    threading.Thread(target=keep_home, daemon=True).start()
    def pause(seconds):
        end_at = time.monotonic() + seconds
        while time.monotonic() < end_at and not stopping:
            time.sleep(0.05)

    while True:
        if stopping:
            end()
        objects = dump()
        if objects is None:                    # not read this time: nothing is decided on it
            pause(1)
            continue
        if node_id(objects, SINK) is None:
            ensure_sink()
        # Sunshine's recording held on the sink first; then, the sink still the default (a restore that did not take,
        # or a stream that ended first): the PC's own output back.
        pin_recordings(objects)
        if home and default_sink() == SINK:
            restore_home(objects)
        # A node is known by its id and its serial (PipeWire reuses ids, never serials): one gone, or an id now
        # another node's, is forgotten.
        alive = {(o['id'], o.get('info', {}).get('props', {}).get('object.serial')) for o in objects if o.get('type') == 'PipeWire:Interface:Node'}
        gone = [k for k in moved if k not in alive]
        for k in gone:
            del moved[k]
        if gone:
            save()
        pinned &= alive
        kind, ident = current()
        if not recording(objects) or not kind:
            put_back()
        elif kind == 'desktop':
            if moved:
                put_back()
            if copy is not None and copy_of != home:
                copy.terminate()                     # the PC's output changed: the copy follows it
                copy = None
            if copy is None or copy.poll() is not None:
                copy_of = home
                copy = subprocess.Popen(['pw-loopback', '--capture-props', json.dumps({'stream.capture.sink': True, 'target.object': home, 'node.passive': True,
                                                                                         'node.name': 'opencode-watch-desktop-copy', 'node.dont-reconnect': True}),
                                         '--playback-props', json.dumps({'target.object': SINK, 'node.dont-reconnect': True, 'node.passive': True})],
                                        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        else:
            if copy:
                copy.terminate()
                copy = None
            pids, complete = game_pids(ident)
            clients = {}
            for o in objects:
                if o.get('type') == 'PipeWire:Interface:Client':
                    cp = o.get('info', {}).get('props', {})
                    clients[o['id']] = cp.get('application.process.id') or cp.get('pipewire.sec.pid')
            for n in nodes(objects, 'Stream/Output/Audio'):
                if stopping:
                    break                          # asked to stop: the restore comes first
                props = n['info']['props']
                try:
                    pid = int(props.get('application.process.id') or clients.get(int(props.get('client.id') or -1)) or 0)
                except (TypeError, ValueError):
                    continue
                key = (n['id'], props.get('object.serial'))
                if pid in pids and key in moved and targets(objects).get(n['id']) != SINK:
                    set_target(n['id'], SINK)          # written down but not done (or undone): done now
                if pid in pids and key not in moved:
                    # Where it played by its own choice is written down first, then it is moved (a crash in between
                    # leaves a restore owed, never a stream on the watch with nowhere to go back to).
                    moved[key] = targets(objects).get(n['id'])
                    save()
                    # Not taken (or not known: interrupted, timed out): the record stays; the restore, checked on a
                    # fresh graph, settles it either way (going back where it played is right whether or not it moved).
                    set_target(n['id'], SINK)
                elif pid not in pids and key in moved and complete:
                    # (an incomplete scan is no proof a stream is not the game's: it stays where it is)
                    # Moved for another game (left over): it goes back where it played.
                    before = moved[key]
                    if set_target(n['id'], before if isinstance(before, str) and before and before != SINK else None):
                        del moved[key]
                        save()
        pause(1)


def start(kind, ident=''):
    """Which app's sound goes to the watch (prep-cmd do): the router does the rest."""
    STATE.mkdir(parents=True, exist_ok=True)
    tmp = STATE / 'current.new'
    tmp.write_text(json.dumps({'kind': kind, 'ident': ident}))
    tmp.replace(STATE / 'current')
    subprocess.run(['systemctl', '--user', 'start', 'opencode-watch-stream-audio.service'], capture_output=True, timeout=10)


def stop():
    """The app ended (prep-cmd undo): nothing goes to the watch any more (said so: not the same as not known)."""
    STATE.mkdir(parents=True, exist_ok=True)
    tmp = STATE / 'current.new'
    tmp.write_text(json.dumps({'kind': 'none'}))
    tmp.replace(STATE / 'current')


if __name__ == '__main__':
    a = sys.argv[1:]
    if a[:1] == ['start'] and a[1:2] == ['desktop']:
        start('desktop')
    elif a[:1] == ['start'] and a[1:2] == ['game'] and len(a) > 2:
        start('game', a[2])
    elif a[:1] == ['stop']:
        stop()
    elif a[:1] == ['run']:
        run()
    else:
        sys.exit('stream-audio.py start game <id> | start desktop | stop | run')
