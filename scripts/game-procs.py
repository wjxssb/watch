#!/usr/bin/env python3
"""game-procs.py games | of <game>  — the process scan of game-ctl.sh, in one process (the shell loop forked two or three
programs per process on the PC: 0.4-0.6 s a call, on every loading-screen ask; 2026-11-29). Same rules, same output,
same order: this user's processes only; a process's program is the first word of its command line (Windows paths too).
  games        "pid name" of each running game program: a .exe that is not one of Wine's or Steam's own helpers
  of <game>    "pid name" of each .exe process of that game: steam:<appid> (SteamAppId=<appid> in its environment),
               nexus (its command line under Nexus's games folder), nexus:<folder> (under that game's own folder)"""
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


def environ_has(pid, entry):
    try:
        with open(f'/proc/{pid}/environ', 'rb') as f:
            return entry in f.read().split(b'\0')
    except (FileNotFoundError, ProcessLookupError):
        return False            # ended meanwhile; other errors fail the scan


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
        for pid, base, _ in procs():
            low = base.lower()
            if low.endswith('.exe') and not HELPERS.fullmatch(low):
                out.append(f'{pid} {base}')
    elif len(argv) == 2 and argv[0] == 'of':
        want = argv[1]
        for pid, base, words in procs():
            if not base.lower().endswith('.exe'):
                continue
            line = b' '.join(words).decode('utf-8', 'surrogateescape')
            if want.startswith('steam:'):
                ok = environ_has(pid, b'SteamAppId=' + want[6:].encode())
            elif want == 'nexus':
                ok = '/Games/Xodus Nexus/' in line or '\\Games\\Xodus Nexus\\' in line
            elif want.startswith('nexus:'):
                folder = want[6:]
                ok = f'/Games/Xodus Nexus/{folder}/' in line or f'\\Games\\Xodus Nexus\\{folder}\\' in line
            else:
                return 1
            if ok:
                out.append(f'{pid} {base}')
    else:
        return 2
    if out:
        sys.stdout.write('\n'.join(out) + '\n')
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
