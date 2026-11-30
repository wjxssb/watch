#!/usr/bin/env python3
"""The sound of a stream to the watch: only what was opened, and the PC keeps playing as it was.

Sunshine (sunshine.conf audio_sink = opencode-watch-stream, and the watch asks it to keep the PC's own audio) records
one sink of ours. Its apps run this around a session (apps.json prep-cmd):
  stream-audio.py start game steam:<appid>|nexus   that game's sound (only its own streams) is moved into the sink, as
                                                   they appear, for as long as the session lasts
  stream-audio.py start desktop                    the whole desktop: what the PC plays is copied into the sink (the PC
                                                   still plays it too)
  stream-audio.py stop                             everything moved goes back, the copy ends, the sink goes
Nothing else is touched: the PC's default output stays as it is, other programs keep playing where they play."""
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
    try:
        return json.loads(subprocess.run(['pw-dump'], capture_output=True, text=True, timeout=5).stdout or '[]')
    except (OSError, ValueError, subprocess.SubprocessError):
        return []


def nodes(objects, cls):
    return [o for o in objects if o.get('type') == 'PipeWire:Interface:Node' and (o.get('info', {}).get('props', {}).get('media.class') == cls)]


def sink_id(objects=None):
    for n in nodes(objects if objects is not None else dump(), 'Audio/Sink'):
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
    if target is None:
        subprocess.run(['pw-metadata', '-d', str(node), 'target.object'], capture_output=True, timeout=5)
    else:
        subprocess.run(['pw-metadata', str(node), 'target.object', target], capture_output=True, timeout=5)


def game_pids(ident):
    if ident.startswith('pid:'):            # the tests: one process given by its id
        return {int(ident[4:])}
    out = subprocess.run([str(HERE / 'game-ctl.sh'), 'pids', ident], capture_output=True, text=True, timeout=10).stdout
    return {int(p) for p in out.split() if p.isdigit()}


def follow(ident):
    """Moves the game's streams into the sink as they appear; remembers them so stop can put them back."""
    moved = set()
    record = STATE / 'moved'
    while True:
        pids = game_pids(ident)
        objects = dump()
        # The process of a stream: on the stream itself (PulseAudio clients: Wine, browsers) or on its client (native).
        clients = {}
        for o in objects:
            if o.get('type') == 'PipeWire:Interface:Client':
                cp = o.get('info', {}).get('props', {})
                clients[o['id']] = cp.get('application.process.id') or cp.get('pipewire.sec.pid')
        for n in nodes(objects, 'Stream/Output/Audio'):
            props = n['info']['props']
            try:
                pid = int(props.get('application.process.id') or clients.get(int(props.get('client.id') or -1)) or 0)
            except (TypeError, ValueError):
                continue
            if pid in pids and n['id'] not in moved:
                set_target(n['id'], SINK)
                moved.add(n['id'])
                record.write_text(json.dumps(sorted(moved)))
        time.sleep(1)


def start(kind, ident=''):
    stop()
    STATE.mkdir(parents=True, exist_ok=True)
    ensure_sink()
    if kind == 'desktop':
        default = subprocess.run(['pw-metadata', '0', 'default.audio.sink'], capture_output=True, text=True, timeout=5).stdout
        target = ''
        for line in default.splitlines():
            if "key:'default.audio.sink'" in line and '"name"' in line:
                target = line.split('"name":"', 1)[1].split('"', 1)[0]
        line = ['pw-loopback', '--capture-props', json.dumps({'stream.capture.sink': True, 'target.object': target, 'node.passive': True,
                                                              'node.name': 'opencode-watch-desktop-copy', 'node.dont-reconnect': True}),
                '--playback-props', json.dumps({'target.object': SINK, 'node.dont-reconnect': True, 'node.passive': True})]
        child = subprocess.Popen(line, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)
    else:
        child = subprocess.Popen([sys.executable, '-I', str(Path(__file__).resolve()), 'follow', ident],
                                 stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)
    (STATE / 'pid').write_text(str(child.pid))


def stop():
    try:
        pid = int((STATE / 'pid').read_text())
        os.kill(pid, signal.SIGTERM)
    except (OSError, ValueError):
        pass
    (STATE / 'pid').unlink(missing_ok=True)
    try:
        for node in json.loads((STATE / 'moved').read_text()):
            set_target(node, None)          # back where it plays by default
    except (OSError, ValueError):
        pass
    (STATE / 'moved').unlink(missing_ok=True)
    remove_sink()


if __name__ == '__main__':
    a = sys.argv[1:]
    if a[:1] == ['start'] and a[1:2] == ['desktop']:
        start('desktop')
    elif a[:1] == ['start'] and a[1:2] == ['game'] and len(a) > 2:
        start('game', a[2])
    elif a[:1] == ['follow'] and len(a) > 1:
        follow(a[1])
    elif a[:1] == ['stop']:
        stop()
    else:
        sys.exit('stream-audio.py start game <id> | start desktop | stop')
