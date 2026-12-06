#!/usr/bin/env python3
"""Ends the app Sunshine is streaming (its web API's /api/apps/close), with the web login the gateway made for itself
(~/.local/state/opencode-watch/sunshine-web.json). game-launch.sh calls it when it refuses to start a game, so no
session is left for a game that never started (a later tap would only resume that empty session). Silent; exit 0/1."""
import base64
import json
import os
import ssl
import sys
import urllib.request

try:
    # The gateway's own state folder, with its very default (gateway/src/main.ts: OCW_STATE_DIR, else ~/.local/state).
    path = os.path.join(os.environ.get('OCW_STATE_DIR') or os.path.expanduser('~/.local/state/opencode-watch'), 'sunshine-web.json')
    login = json.load(open(path))
    if login.get('applied') is False:
        sys.exit(1)
    ctx = ssl.create_default_context()
    ctx.check_hostname, ctx.verify_mode = False, ssl.CERT_NONE       # Sunshine's own certificate, on this PC
    auth = base64.b64encode(f"{login['user']}:{login['pass']}".encode()).decode()
    req = urllib.request.Request('https://127.0.0.1:47990/api/apps/close', data=b'{}', method='POST',
                                 headers={'Authorization': 'Basic ' + auth, 'Content-Type': 'application/json'})
    urllib.request.urlopen(req, context=ctx, timeout=5).read()
except Exception:
    sys.exit(1)
