#!/usr/bin/env python3
"""game-procs.py games | of <game> | nexus-game <name>  — the process scan of game-ctl.sh, in one process.

A game is known by the id its launcher puts in the environment of every process it starts for it (from its first
seconds: Steam's reaper and Proton wrapper, Nexus's preparing step), never by where its
files are (2026-11-30: Nexus ran Forza from a temporary ~/Games/Xodus Nexus/.xodus-chain-XXXX/ folder, so a match on
the game's own folder never saw it: the watch's loading screen, 工作台, the one-game rule and 退出 all missed a running
game). Steam: SteamAppId=<appid>. Nexus: WINE_APPLICATION_ID=xodus-nexus-game-<profile>-<game id>, also on the
launcher's own preparing step (xodus-cli run: saves, content check), so a quit while it prepares ends that too.

  games            "pid name" of each running game program: a .exe that is not one of Wine's or Steam's own helpers,
                   and a Nexus game's preparing step (xodus-cli run)
  of <game>        "pid name" of every process of that game: steam:<appid>, nexus (any Nexus game), nexus:<folder>
                   (one Nexus game, its folder name, Forza-Horizon-6: its id from Nexus's own shortcut for it)
  nexus-game <name>  "<game id> <profile dir>" of the Nexus game called <name> (Forza Horizon 6 or Forza-Horizon-6), for
                   the launcher's --launch-game; exit 1 when Nexus has no such game
This user's processes only; a process's program is the first word of its command line (Windows paths too)."""
import glob
import os
import re
import sys

HELPERS = re.compile(r'(xalia.exe|services.exe|winedevice.exe|plugplay.exe|explorer.exe|rpcss.exe|svchost.exe|tabtip.exe|'
                     r'conhost.exe|steam.exe|start.exe|wineboot.exe|winemenubuilder.exe|steamwebhelper.exe|steamservice.exe|'
                     r'rundll32.exe|cmd.exe)')
ME = os.geteuid()


def procs():
    """(pid, argv0 base name, command line words) of this user's processes, in the shell glob's order (as text)."""
    for pid in sorted(p for p in os.listdir('/proc') if p.isdigit()):
        try:
            if os.stat(f'/proc/{pid}').st_uid != ME:
                continue
            with open(f'/proc/{pid}/cmdline', 'rb') as f:
                words = f.read().split(b'\0')
        except (FileNotFoundError, ProcessLookupError):
            continue            # ended while looked at; any other error fails the scan (not known, never "none")
        exe = words[0].decode('utf-8', 'surrogateescape') if words else ''
        base = re.split(r'[\\/]', exe)[-1]
        yield pid, base, words


def environ(pid, strict=True):
    """A process's environment. Ended meanwhile: empty. Not readable (a sandboxed or protected program, which no game
    launcher starts): empty unless [strict] (a .exe, which must be readable: else the scan fails, not known)."""
    try:
        with open(f'/proc/{pid}/environ', 'rb') as f:
            return f.read().split(b'\0')
    except (FileNotFoundError, ProcessLookupError):
        return []
    except PermissionError:
        if strict:
            raise
        return []


NEXUS_APP_ID = re.compile(rb'^WINE_APPLICATION_ID=xodus-nexus-game-[0-9a-f]+-([0-9a-f]+)$')


def nexus_id_of(env):
    """The Nexus game id a process was started for (from its environment), or None."""
    for e in env:
        m = NEXUS_APP_ID.match(e)
        if m:
            return m.group(1).decode()
    return None


def _norm(name):
    return re.sub(r'[^0-9a-z]+', '', name.lower())


def nexus_games():
    """{game id: (name, profile dir)} from the shortcuts Nexus writes for its games (one .desktop file each)."""
    found = {}
    home = os.path.expanduser('~')
    for path in glob.glob(os.path.join(home, '.local/share/applications/xodus-nexus-game-*.desktop')):
        name = gid = script = None
        try:
            with open(path, encoding='utf-8', errors='replace') as f:
                for line in f:
                    line = line.rstrip('\n')
                    if line.startswith('Name='):
                        name = line[5:]
                    elif line.startswith('X-Xodus-Nexus-Game='):
                        gid = line[19:]
                    elif line.startswith('Exec='):
                        m = re.search(r'"([^"]*launch-game)"', line)
                        script = m.group(1) if m else None
        except OSError:
            continue
        if not (name and gid and re.fullmatch(r'[0-9a-f]+', gid)):
            continue
        profile = os.path.join(home, '.config/xodus-nexus')
        if script:
            try:
                m = re.search(r"--nexus-profile '([^']+)'", open(script, encoding='utf-8', errors='replace').read())
                if m:
                    profile = m.group(1)
            except OSError:
                pass
        found[gid] = (name, profile)
    return found


def nexus_id_for(name):
    """The Nexus game id of the game called <name> (spaces or dashes alike), or None."""
    want = _norm(name)
    for gid, (n, _) in nexus_games().items():
        if _norm(n) == want:
            return gid
    return None


def main(argv):
    out = []
    try:
        return scan(argv, out)
    except OSError:
        # A process that could not be read (not one that ended): what was found is still printed, then "not known".
        if out:
            sys.stdout.write('\n'.join(out) + '\n')
        return 3


def scan(argv, out):
    if argv[:1] == ['games']:
        for pid, base, words in procs():
            low = base.lower()
            if low.endswith('.exe'):
                if not HELPERS.fullmatch(low):
                    out.append(f'{pid} {base}')
            elif low == 'xodus-cli' and words[1:2] == [b'run'] and nexus_id_of(environ(pid, strict=False)):
                out.append(f'{pid} {base}')     # a Nexus game being prepared: it is starting, it holds the PC
    elif len(argv) == 2 and argv[0] == 'nexus-game':
        gid = nexus_id_for(argv[1])
        if not gid:
            return 1
        out.append(f'{gid} {nexus_games()[gid][1]}')
    elif len(argv) == 2 and argv[0] == 'of':
        want = argv[1]
        if not (want.startswith('steam:') or want == 'nexus' or want.startswith('nexus:')):
            return 1
        gid = nexus_id_for(want[6:]) if want.startswith('nexus:') else None
        steam_entry = b'SteamAppId=' + want[6:].encode() if want.startswith('steam:') else None
        for pid, base, words in procs():
            exe = base.lower().endswith('.exe')
            env = environ(pid, strict=exe)
            if steam_entry is not None:
                ok = steam_entry in env         # its reaper and Proton wrapper too: the game from the first seconds
            else:
                ident = nexus_id_of(env)
                # Every process Nexus started for that game (its preparing step too), by the id in its environment;
                # a .exe under the game's own folder as well (started some other way).
                line = b' '.join(words).decode('utf-8', 'surrogateescape')
                if want == 'nexus':
                    ok = ident is not None or (exe and ('/Games/Xodus Nexus/' in line or '\\Games\\Xodus Nexus\\' in line))
                else:
                    folder = want[6:]
                    ok = (gid is not None and ident == gid) or \
                        (exe and (f'/Games/Xodus Nexus/{folder}/' in line or f'\\Games\\Xodus Nexus\\{folder}\\' in line))
            if ok:
                out.append(f'{pid} {base}')
    else:
        return 2
    if out:
        sys.stdout.write('\n'.join(out) + '\n')
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
