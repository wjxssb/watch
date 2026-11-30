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
  nexus-key <name>   "<profile id>:<game id>" of that Nexus game (for of nexus-id:<profile>:<game>[:<folder>], kept by a
                   quit; the folder only for its programs that carry no Nexus id)
  nexus-game <name>  "<game id> <profile dir>" of the Nexus game called <name> (Forza Horizon 6 or Forza-Horizon-6), for
                   the launcher's --launch-game; exit 1 when Nexus has no such game (or more than one by that name)
  preparing        "pid name" of each launcher still preparing a game (Steam's reaper, Nexus's xodus-cli run)
This user's processes only; a process's program is the first word of its command line (Windows paths too)."""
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


NEXUS_APP_ID = re.compile(rb'^WINE_APPLICATION_ID=xodus-nexus-game-([0-9a-f]+)-([0-9a-f]+)$')

# Programs that carry a game's id only because they were started from its environment, never the game: a quit must not
# end them (the Steam client, the Nexus launcher itself, browsers, terminals, editors).
NEVER = re.compile(r'(steam|steamwebhelper|steam\.sh|xodus-nexus\.bin|nexus-launcher.*|.*\.appimage|chrome|chromium|'
                   r'google-chrome.*|firefox.*|electron|code|kitty|gnome-terminal.*|bash|zsh|fish)', re.I)
# The non-Windows programs of a game's own launch chain (Steam's reaper and Proton's wrapper, Nexus's preparing step and
# its Proton script, Wine's server and loader, the container tools): with the id, they are the game's.
CHAIN = re.compile(r'(reaper|steam-launch-wrapper|xodus-cli|wineserver|wine(64)?(-preloader)?|pressure-vessel.*|'
                   r'srt-bwrap|_v2-entry-point)', re.I)


def nexus_id_of(env):
    """(profile id, game id) of the Nexus game a process was started for (from its environment), or None."""
    for e in env:
        m = NEXUS_APP_ID.match(e)
        if m:
            return m.group(1).decode(), m.group(2).decode()
    return None


def chain_member(base, words):
    """A non-Windows process of a game's launch chain (only these, besides .exe programs, are ever the game's)."""
    if NEVER.fullmatch(base):
        return False
    if CHAIN.fullmatch(base):
        return True
    line = b' '.join(words[:3]).decode('utf-8', 'surrogateescape')
    # Proton itself (python3 …/proton run) and Nexus's game script (/bin/sh …/xodus-proton-game).
    return (base in ('python3', 'python') and '/proton' in line) or (base in ('sh', 'dash') and 'xodus-proton-game' in line)


def _norm(name):
    """A game's name for comparing: case and spaces, dashes, underscores do not matter; every other character does."""
    return re.sub(r'[\s_-]+', '', name.casefold())


def nexus_games():
    """{(profile id, game id): (name, profile dir)} from the shortcuts Nexus writes for its games (one .desktop file
    each). A shortcut that cannot be read fails the scan (OSError: not known), never "no such game"."""
    found = {}
    home = os.path.expanduser('~')
    apps = os.path.join(home, '.local/share/applications')
    try:
        names = os.listdir(apps)
    except FileNotFoundError:
        names = []                      # no applications folder: no Nexus games (any other error: not known)
    for path in sorted(os.path.join(apps, n) for n in names if n.startswith('xodus-nexus-game-') and n.endswith('.desktop')):
        name = gid = pid_ = script = None
        try:
            f = open(path, encoding='utf-8', errors='replace')
        except FileNotFoundError:
            continue                    # removed meanwhile
        with f:
            for line in f:
                line = line.rstrip('\n')
                if line.startswith('Name='):
                    name = line[5:]
                elif line.startswith('X-Xodus-Nexus-Game='):
                    gid = line[19:]
                elif line.startswith('X-Xodus-Nexus-Profile='):
                    pid_ = line[22:]
                elif line.startswith('Exec='):
                    m = re.search(r'"([^"]*launch-game)"', line)
                    script = m.group(1) if m else None
        if not pid_:
            m = re.match(r'xodus-nexus-game-([0-9a-f]+)-', os.path.basename(path))
            pid_ = m.group(1) if m else None
        if not (name and gid and pid_ and re.fullmatch(r'[0-9a-f]+', gid) and re.fullmatch(r'[0-9a-f]+', pid_)):
            continue
        # Its profile folder, from the script the shortcut runs (a script that is gone: the shortcut cannot start it).
        if not script:
            continue
        try:
            with open(script, encoding='utf-8', errors='replace') as f:
                m = re.search(r"--nexus-profile '([^']+)'", f.read())
        except FileNotFoundError:
            continue
        if not m:
            continue
        found[(pid_, gid)] = (name, m.group(1))
    return found


AMBIGUOUS = ('?', '?')


def nexus_id_for(name):
    """(profile id, game id) of the one Nexus game called <name> (spaces or dashes alike); None when there is none;
    AMBIGUOUS when more than one shortcut has that name (it never picks a game to start or end)."""
    want = _norm(name)
    if not want:
        return None
    hits = [key for key, (n, _) in nexus_games().items() if _norm(n) == want]
    return hits[0] if len(hits) == 1 else (AMBIGUOUS if hits else None)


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
            if low.endswith('.exe') and not HELPERS.fullmatch(low):
                out.append(f'{pid} {base}')
    elif argv[:1] == ['preparing']:
        # A launcher preparing a game (its program not up yet): Steam's reaper, Nexus's xodus-cli run, with the id.
        for pid, base, words in procs():
            low = base.lower()
            if low == 'reaper' and any(e.startswith(b'SteamAppId=') and e != b'SteamAppId=0' for e in environ(pid)):
                out.append(f'{pid} {base}')
            elif low == 'xodus-cli' and words[1:2] == [b'run'] and nexus_id_of(environ(pid)):
                out.append(f'{pid} {base}')
    elif len(argv) == 2 and argv[0] == 'nexus-key':
        key = nexus_id_for(argv[1])
        if not key or key == AMBIGUOUS:
            return 1
        out.append(f'{key[0]}:{key[1]}')
    elif len(argv) == 2 and argv[0] == 'nexus-game':
        key = nexus_id_for(argv[1])
        if not key or key == AMBIGUOUS:
            return 1
        out.append(f'{key[1]} {nexus_games()[key][1]}')
    elif len(argv) == 2 and argv[0] == 'of':
        want = argv[1]
        if not (want.startswith('steam:') or want == 'nexus' or want.startswith('nexus:') or want.startswith('nexus-id:')):
            return 1
        if want.startswith('nexus-id:'):
            # Ids resolved once by the caller (a quit keeps its game even if Nexus's shortcut goes): no folder fallback.
            p_, g_, folder_ = (want[9:].split(':', 2) + ['', ''])[:3]
            if not (re.fullmatch(r'[0-9a-f]+', p_) and re.fullmatch(r'[0-9a-f]+', g_)):
                return 1
            key = (p_, g_)
        else:
            key = nexus_id_for(want[6:]) if want.startswith('nexus:') else None
        if key == AMBIGUOUS:
            return 1                    # more than one Nexus game by that name: none is anyone's to start or end
        unresolved = want.startswith('nexus:') and key is None
        unknown = False
        steam_entry = b'SteamAppId=' + want[6:].encode() if want.startswith('steam:') else None
        for pid, base, words in procs():
            exe = base.lower().endswith('.exe')
            # Only a .exe or a member of a launch chain can be the game; their environment must be readable (else not
            # known); every other program is never the game's, whatever it inherited.
            if not exe and not chain_member(base, words):
                continue
            env = environ(pid)
            if steam_entry is not None:
                ok = steam_entry in env         # its reaper and Proton wrapper too: the game from the first seconds
            else:
                ident = nexus_id_of(env)
                # Every process Nexus started for that game (its preparing step too), by the id in its environment;
                # a .exe under the game's own folder as well (started some other way).
                line = b' '.join(words).decode('utf-8', 'surrogateescape')
                if want.startswith('nexus-id:'):
                    # Those ids; the game's folder only for a program with no Nexus id (started some other way).
                    ok = ident == key if ident is not None else bool(folder_) and exe and \
                        (f'/Games/Xodus Nexus/{folder_}/' in line or f'\\Games\\Xodus Nexus\\{folder_}\\' in line)
                elif want == 'nexus':
                    ok = ident is not None or (exe and ('/Games/Xodus Nexus/' in line or '\\Games\\Xodus Nexus\\' in line))
                else:
                    folder = want[6:]
                    # The id decides when there is one (another game run from this folder is never this one); the
                    # folder only for a program with no Nexus id (started some other way).
                    ok = (key is not None and ident == key) if ident is not None else \
                        (exe and (f'/Games/Xodus Nexus/{folder}/' in line or f'\\Games\\Xodus Nexus\\{folder}\\' in line))
                    if unresolved and ident is not None:
                        # A Nexus game while this name's shortcut cannot be found (gone meanwhile?): it may be this
                        # one, so not known, never "none".
                        unknown = True
            if ok:
                out.append(f'{pid} {base}')
        if unknown:
            if out:
                sys.stdout.write('\n'.join(out) + '\n')
            return 3
    else:
        return 2
    if out:
        sys.stdout.write('\n'.join(out) + '\n')
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
