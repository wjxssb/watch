"""Which program a desktop window belongs to (scripts/desktop-windows.py match): the side panel finds a program's windows by
its entry's window class and id, so the entry chosen must be one whose class names the window."""
import importlib.util
import unittest
from pathlib import Path
from unittest import mock

spec = importlib.util.spec_from_file_location('desktop_windows', Path(__file__).resolve().parent.parent / 'scripts' / 'desktop-windows.py')
dw = importlib.util.module_from_spec(spec)
spec.loader.exec_module(dw)

APPS = {
    'com.google.Chrome': ('Google Chrome', 'google-chrome', 'google-chrome-stable'),
    'google-chrome': ('Google Chrome', 'google-chrome', 'google-chrome-stable'),
    'org.gnome.Terminal': ('Terminal', '', 'gnome-terminal'),
    'wechat': ('WeChat', '', 'wechat'),
    'launcher-thing': ('Thing', 'other-class', 'thing'),
}
BY_LOWER = {k.lower(): k for k in APPS}


class Match(unittest.TestCase):
    def test_window_class_first_and_the_unit_breaks_a_tie(self):
        with mock.patch.object(dw, 'unit_ids', return_value=['google-chrome']):
            self.assertEqual(dw.match(APPS, BY_LOWER, 42, ['google-chrome', 'google-chrome']), 'google-chrome')
        with mock.patch.object(dw, 'unit_ids', return_value=[]):
            self.assertEqual(dw.match(APPS, BY_LOWER, 42, ['google-chrome']), 'com.google.Chrome')

    def test_a_unit_whose_entry_names_another_class_does_not_win_over_the_class(self):
        with mock.patch.object(dw, 'unit_ids', return_value=['launcher-thing']):
            self.assertEqual(dw.match(APPS, BY_LOWER, 42, ['google-chrome']), 'com.google.Chrome')

    def test_id_from_the_class_then_the_unit_then_the_program(self):
        with mock.patch.object(dw, 'unit_ids', return_value=[]):
            self.assertEqual(dw.match(APPS, BY_LOWER, 42, ['gnome-terminal-server', 'org.gnome.terminal']), 'org.gnome.Terminal')
        with mock.patch.object(dw, 'unit_ids', return_value=['wechat']):
            self.assertEqual(dw.match(APPS, BY_LOWER, 42, ['weixin']), 'wechat')
        with mock.patch.object(dw, 'unit_ids', return_value=[]), mock.patch.object(dw, 'exe_names', return_value=['thing']):
            self.assertEqual(dw.match(APPS, BY_LOWER, 42, ['unknown']), 'launcher-thing')
        with mock.patch.object(dw, 'unit_ids', return_value=[]), mock.patch.object(dw, 'exe_names', return_value=[]):
            self.assertEqual(dw.match(APPS, BY_LOWER, 42, ['unknown']), '')

    def test_the_id_a_program_gives_its_window_before_units(self):
        apps = {**APPS, 'org.gnome.Calculator': ('Calculator', '', 'gnome-calculator'), 'com.anthropic.Claude': ('Claude', '', 'claude-desktop')}
        by_lower = {k.lower(): k for k in apps}
        with mock.patch.object(dw, 'unit_ids', return_value=['com.anthropic.Claude']):
            self.assertEqual(dw.match(apps, by_lower, 42, ['gnome-calculator'], ['org.gnome.Calculator']), 'org.gnome.Calculator')


class Units(unittest.TestCase):
    """A unit names what was launched: a program started from a shell or a terminal inside it is not that program."""
    APPS = {'com.anthropic.Claude': ('Claude', '', 'claude-desktop'), 'kitty': ('kitty', '', 'kitty'),
            'wechat': ('WeChat', '', 'wechat'), 'org.example.Flat': ('Flat', '', 'flat')}
    TREE = {  # pid -> (parent, exe names)
        100: (1, ['electron']),                    # Claude itself: the scope's first process
        200: (150, ['gnome-calculator']), 150: (100, ['bash']),      # a calculator started from a shell in Claude
        300: (1, ['gnome-calculator']),            # the same, left behind by setsid (no longer below the scope's process)
        400: (390, ['steam-game']), 390: (380, ['reaper']), 380: (1, ['steam']),
        500: (499, ['wechat']), 499: (1, ['sh']),  # a launcher script that did not exec
        600: (2, ['flat']),
        700: (690, ['bash']), 690: (680, ['bash']), 680: (1, ['Foo.AppImage']),      # AppImage: AppRun runs the program
        800: (790, ['wine64']), 790: (780, ['python3']), 780: (770, ['reaper']), 770: (1, ['steam']),   # Proton
        900: (890, ['xclock']), 890: (880, ['zsh']), 880: (1, ['kitty']),             # typed in a kitty shell
        950: (940, ['xclock']), 940: (930, ['bash']), 930: (920, ['claude']), 920: (100, ['disclaimer']),  # run by Claude Code
    }
    TTY = {890: 34816, 150: 34817}

    def ids(self, pid, units):
        with mock.patch.object(dw, 'units_of', return_value=units), \
                mock.patch.object(dw, 'stat_of', side_effect=lambda q: (self.TREE.get(q, (0, []))[0], self.TTY.get(q, 0))), \
                mock.patch.object(dw, 'exe_names', side_effect=lambda q: self.TREE.get(q, (0, []))[1]):
            return dw.unit_ids(pid, self.APPS)

    def test_the_scopes_own_program(self):
        self.assertEqual(self.ids(100, [('com.anthropic.Claude', 'gnome', 100)]), ['com.anthropic.Claude'])

    def test_not_a_program_started_from_a_shell_in_it(self):
        self.assertEqual(self.ids(200, [('com.anthropic.Claude', 'gnome', 100)]), [])
        self.assertEqual(self.ids(300, [('com.anthropic.Claude', 'gnome', 100)]), [])

    def test_a_program_its_program_starts(self):
        self.assertEqual(self.ids(400, [('steam', 'gnome', 380)]), ['steam'])

    def test_the_entrys_own_executable_whatever_started_it(self):
        self.assertEqual(self.ids(500, [('wechat', 'gnome', 499)]), ['wechat'])

    def test_launchers_without_a_person_count(self):
        self.assertEqual(self.ids(700, [('Foo', 'gnome', 680)]), ['Foo'])
        self.assertEqual(self.ids(800, [('steam', 'gnome', 770)]), ['steam'])

    def test_a_program_typed_in_a_terminal_is_not_the_terminal(self):
        self.assertEqual(self.ids(900, [('kitty', 'gnome', 880)]), [])
        self.assertEqual(self.ids(950, [('com.anthropic.Claude', 'gnome', 100)]), [])

    def test_a_sandboxed_app(self):
        self.assertEqual(self.ids(600, [('org.example.Flat', 'flatpak', 12345)]), ['org.example.Flat'])

    def test_the_unit_name_is_read(self):
        text = '0::/user.slice/user-1000.slice/user@1000.service/app.slice/app-gnome-kitty-512929.scope\n'
        with mock.patch.object(dw.Path, 'read_text', return_value=text):
            self.assertEqual(dw.units_of(1)[0], ('kitty', 'gnome', 512929))


class Opencode(unittest.TestCase):
    def test_the_conversation_a_terminal_shows(self):
        with mock.patch.object(dw, 'opencode_folder', return_value='/home/me'):
            self.assertEqual(dw.opencode_of(1, 'OC | CS163 课程全盘复习'), {'dir': '/home/me', 'session': 'CS163 课程全盘复习'})
            self.assertEqual(dw.opencode_of(1, 'OpenCode'), {'dir': '/home/me', 'session': ''})


if __name__ == '__main__':
    unittest.main()
