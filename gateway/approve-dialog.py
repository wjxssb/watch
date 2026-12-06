#!/usr/bin/env python3
"""Desktop prompt shown when a watch asks to pair with this computer.

Exit status: 0 = approved, 3 = denied, 2 = closed or expired without an answer
(the request stays pending and can still be approved with `opencode-watch approve`).
"""

import argparse
import os
import subprocess
import sys


def session_display() -> None:
    """The gateway starts at boot, before the desktop session, without DISPLAY: take the session's display from the
    user's systemd manager (GNOME and other desktops import it there at login). Each one not given is taken from the
    session; values already given are kept."""
    keys = ("DISPLAY", "WAYLAND_DISPLAY", "XAUTHORITY")
    if all(os.environ.get(k) for k in keys):
        return
    try:
        out = subprocess.run(["systemctl", "--user", "show-environment"], capture_output=True, text=True, timeout=5).stdout
    except (OSError, subprocess.SubprocessError):
        return
    for row in out.splitlines():
        key, _, value = row.partition("=")
        if key in keys and value and not value.startswith("$'") and not os.environ.get(key):
            os.environ[key] = value


session_display()

import gi  # noqa: E402

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, Gdk, GLib, Gtk  # noqa: E402

CSS = """
.ocw-code {
  font-family: monospace;
  font-size: 40px;
  font-weight: 300;
  letter-spacing: 6px;
  color: #fab283;
}
.ocw-card {
  background: alpha(currentColor, 0.06);
  border-radius: 16px;
  padding: 14px 22px;
}
.ocw-device { font-weight: 600; font-size: 15px; }
.ocw-note { font-size: 13px; }
"""


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--code", required=True)
    ap.add_argument("--name", default="Galaxy Watch")
    ap.add_argument("--model", default="")
    ap.add_argument("--origin", default="")
    ap.add_argument("--expires", type=int, default=600)
    ap.add_argument("--icon", default="")
    args = ap.parse_args()

    result = {"code": 2}
    app = Adw.Application(application_id="io.ocwatch.Approve")

    def activate(app: Adw.Application) -> None:
        Adw.StyleManager.get_default().set_color_scheme(Adw.ColorScheme.PREFER_DARK)
        provider = Gtk.CssProvider()
        provider.load_from_data(CSS.encode())
        Gtk.StyleContext.add_provider_for_display(Gdk.Display.get_default(), provider, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)

        win = Adw.ApplicationWindow(application=app, title="OpenCode Watch", default_width=420, resizable=False)

        box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=10, margin_top=6, margin_bottom=22, margin_start=28, margin_end=28)

        if args.icon:
            try:
                icon = Gtk.Picture.new_for_filename(args.icon)
                icon.set_size_request(72, 72)
                icon.set_can_shrink(True)
                clip = Gtk.Box(halign=Gtk.Align.CENTER, overflow=Gtk.Overflow.HIDDEN)
                clip.set_size_request(72, 72)
                clip.add_css_class("card")
                clip.append(icon)
                box.append(clip)
            except Exception:
                pass

        title = Gtk.Label(label="手表请求连接这台电脑")
        title.add_css_class("title-2")
        box.append(title)

        device = Gtk.Label(label=" · ".join(x for x in (args.name, args.model) if x))
        device.add_css_class("ocw-device")
        box.append(device)
        if args.origin:
            origin = Gtk.Label(label=args.origin)
            origin.add_css_class("dim-label")
            origin.add_css_class("caption")
            box.append(origin)

        code = args.code
        shown = f"{code[:3]} {code[3:]}" if len(code) == 6 else code
        code_label = Gtk.Label(label=shown, selectable=False)
        code_label.add_css_class("ocw-code")
        card = Gtk.Box(halign=Gtk.Align.CENTER, margin_top=6, margin_bottom=2)
        card.add_css_class("ocw-card")
        card.append(code_label)
        box.append(card)

        note = Gtk.Label(
            label="先核对手表屏幕上是不是同一组数字。\n批准后，这块手表可以操作这台电脑上的\nOpenCode 和终端。",
            wrap=True, justify=Gtk.Justification.CENTER, max_width_chars=40,
        )
        note.add_css_class("ocw-note")
        note.add_css_class("dim-label")
        box.append(note)

        countdown = Gtk.Label()
        countdown.add_css_class("caption")
        countdown.add_css_class("dim-label")
        box.append(countdown)

        buttons = Gtk.Box(spacing=12, homogeneous=True, margin_top=8)
        deny = Gtk.Button(label="拒绝")
        deny.add_css_class("pill")
        deny.add_css_class("destructive-action")
        approve = Gtk.Button(label="批准")
        approve.add_css_class("pill")
        approve.add_css_class("suggested-action")
        buttons.append(deny)
        buttons.append(approve)
        box.append(buttons)

        def finish(value: int) -> None:
            result["code"] = value
            win.close()

        deny.connect("clicked", lambda *_: finish(3))
        approve.connect("clicked", lambda *_: finish(0))

        remaining = {"s": max(5, args.expires)}

        def tick() -> bool:
            remaining["s"] -= 1
            if remaining["s"] <= 0:
                finish(2)
                return False
            countdown.set_label(f"{remaining['s'] // 60}:{remaining['s'] % 60:02d} 后失效")
            return True

        countdown.set_label(f"{remaining['s'] // 60}:{remaining['s'] % 60:02d} 后失效")
        GLib.timeout_add_seconds(1, tick)

        view = Adw.ToolbarView()
        view.add_top_bar(Adw.HeaderBar(show_title=False))
        view.set_content(box)
        win.set_content(view)
        # No default button: a stray Enter must not approve a device.
        win.set_focus(None)
        win.present()

    app.connect("activate", activate)
    app.run([sys.argv[0]])
    return result["code"]


if __name__ == "__main__":
    sys.exit(main())
