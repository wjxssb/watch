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


if __name__ == '__main__':
    unittest.main()
