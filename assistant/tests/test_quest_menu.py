"""Exercise the fixed Menu path with a simulated panel and two separate dialog windows."""
import importlib.util
from pathlib import Path
import unittest
from unittest.mock import patch


script = Path(__file__).resolve().parents[1] / "scripts" / "check-quest-menu.py"
spec = importlib.util.spec_from_file_location("menu", script)
menu = importlib.util.module_from_spec(spec)
spec.loader.exec_module(menu)
device = menu.controls.device
VOLUME = "Media volume is 67 percent."
SOUND = """- STREAM_MUSIC:
   Muted: false
   Min: 0
   Max: 15
   Devices: speaker(2)
PlaybackActivityMonitor dump time: 10:00
  players:
"""
BUTTON = {"class": "android.widget.Button", "enabled": "true", "clickable": "true"}


class Simulated(menu.Menu):
    def __init__(self):
        super().__init__("never-run", "private")
        self.candidate = False
        self.inputs = []
        self.key = "aaaa"
        self.screen = self.tabs = 0
        self.user, self.index = 0, 10
        self.mic = "RECORD_AUDIO: allow"
        self.keyboard = "mInputShown=false"
        self.draft = self.status = ""
        self.reply = VOLUME
        self.focus_at = [0, 1, 2]
        self.speech_uid, self.speech_samples = "10124", 0
        self.on_dialog = self.after_reply = lambda *_: None

    def verify_candidate(self, version, digest):
        self.candidate = True

    def _read_panel_nodes(self):
        if self.screen == 0:
            return [{**BUTTON, "text": "Start Rosie"}, {"content-desc": "Media actions ready"},
                    {**BUTTON, "content-desc": "Menu", "bounds": "[20,20][30,30]"},
                    {**BUTTON, "text": "Send"},
                    {**device.COMPOSER, "enabled": "true", "text": self.draft},
                    {"class": "android.widget.TextView", "clickable": "true", "text": self.status},
                    {"class": "android.widget.TextView", "clickable": "false", "text": VOLUME}]
        title, label = ("Menu", "Headset controls") if self.screen == 1 else ("Headset controls", "Volume")
        focused = self.tabs == self.focus_at[self.screen]
        nodes = [{"resource-id": "android:id/alertTitle", "text": title},
                 {**BUTTON, "text": label, "focused": str(focused).lower()},
                 {**BUTTON, "text": "Close", "focused": str(not focused).lower()}]
        self.on_dialog(nodes)
        return nodes

    def call(self, *args, **kwargs):
        if not self.candidate or args[0] != "shell":
            raise AssertionError("Unexpected operation")
        cmd = args[1:]
        if cmd == ("am", "get-current-user"):
            return str(self.user)
        if cmd == ("dumpsys", "input_method"):
            return self.keyboard
        if cmd[:3] == ("cmd", "package", "list"):
            return "package:" + cmd[-1] + (" uid:10124" if cmd[-1] == device.ASSISTANT else " uid:10069")
        if cmd[:3] == ("cmd", "appops", "get"):
            return self.mic
        if cmd == ("cmd", "media_session", "volume", "--stream", "3", "--get"):
            return f"volume is {self.index} in range [0..15]\n"
        if cmd == ("dumpsys", "audio"):
            if self.speech_samples:
                self.speech_samples -= 1
                return SOUND + f"  AudioPlaybackConfiguration u/pid:{self.speech_uid}/7 state:started usage=USAGE_MEDIA\n"
            return SOUND
        if cmd == ("dumpsys", "window", "displays"):
            return f"Display: mDisplayId=0\n mCurrentFocus=Window{{{self.key} u0 {device.PANEL}}}\n"
        if cmd == ("dumpsys", "input"):
            return f"  1: name='{self.key} {device.PANEL}', displayId=0, inputConfig=DEFAULT,\n"
        if cmd[:3] != ("input", "-d", "0"):
            raise AssertionError("Unexpected operation")
        if cmd[3:] == ("tap", "25", "25") and self.screen == 0:
            self.inputs.append("Menu")
            self.screen, self.key = 1, "bbbb"
        elif cmd[3:] == ("keyevent", "KEYCODE_TAB") and self.screen:
            self.inputs.append("Tab")
            self.tabs += 1
        elif cmd[3:] == ("keyevent", "KEYCODE_ENTER") and self.screen and self.tabs == self.focus_at[self.screen]:
            self.tabs = 0
            if self.screen == 1:
                self.inputs.append("Headset controls")
                self.screen, self.key = 2, "cccc"
            else:
                self.inputs.append("Volume")
                self.screen, self.key = 0, "aaaa"
                self.status = self.reply
                self.speech_samples = 2
                self.after_reply()
        else:
            raise AssertionError("Unexpected input")
        return ""


class MenuTests(unittest.TestCase):
    def setUp(self):
        hook = patch.object(menu.time, "sleep", return_value=None)
        hook.start()
        self.addCleanup(hook.stop)
        self.q = Simulated()
        self.report = {}

    def check(self):
        self.q.run("0.12.85", "a" * 64, self.report)

    def test_exact_read_waits_for_own_speech_and_leaves_panel_open(self):
        self.check()
        self.assertEqual(["Menu", "Tab", "Headset controls", "Tab", "Tab", "Volume"], self.q.inputs)
        self.assertEqual((0, "aaaa", 0), (self.q.screen, self.q.key, self.q.speech_samples))
        self.assertEqual({"stage": "complete", "volume_verified": True, "level_unchanged": True}, self.report)

    def test_no_input_with_draft_mic_keyboard_playback_wrong_user_or_stale_status(self):
        for field, value in [("draft", "private"), ("mic", "RECORD_AUDIO: running"), ("user", 10),
                             ("keyboard", "mInputShown=true"), ("keyboard", ""), ("keyboard", "mInputShown=false " * 2),
                             ("speech_samples", 1), ("status", VOLUME)]:
            with self.subTest(field=field, value=value):
                self.q = Simulated()
                setattr(self.q, field, value)
                with self.assertRaises(menu.Blocked):
                    self.check()
                self.assertEqual([], self.q.inputs)

    def test_dialog_target_and_title_must_be_exact_and_unambiguous(self):
        for alter in (lambda ns: ns[0].update(text="Tools"), lambda ns: ns.append(ns[0].copy()),
                      lambda ns: ns[1].update(text="Volume up"), lambda ns: ns.append(ns[1].copy()),
                      lambda ns: ns[1].update(enabled="false"), lambda ns: ns[1].update(clickable="false"),
                      lambda ns: ns[1].update({"class": "android.widget.TextView"})):
            self.q = Simulated()
            self.q.on_dialog = alter
            with self.assertRaises(menu.Blocked):
                self.check()
            self.assertEqual(["Menu"], self.q.inputs)

    def test_panel_replaced_during_touch_check_prevents_menu_tap(self):
        with patch.object(device.Quest, "require_panel_touch", lambda q: setattr(q, "key", "ffff")):
            with self.assertRaisesRegex(menu.Blocked, "focus-changed"):
                self.check()
        self.assertEqual([], self.q.inputs)

    def test_five_tabs_maximum_and_no_blind_enter(self):
        self.q.focus_at = [0, 0, 6]
        with self.assertRaisesRegex(menu.Blocked, "button-not-focused"):
            self.check()
        self.assertEqual(["Menu", "Headset controls"] + ["Tab"] * 5, self.q.inputs)

    def test_new_window_or_two_focused_buttons_prevents_enter(self):
        for alter in (lambda ns: setattr(self.q, "key", "ffff"), lambda ns: ns[-1].update(focused="true")):
            self.q = Simulated()
            self.q.on_dialog = lambda ns: alter(ns) if self.q.tabs else None
            with self.assertRaises(menu.Blocked):
                self.check()
            self.assertEqual(["Menu", "Tab"], self.q.inputs)

    def test_unconfirmed_or_changed_result_fails_without_further_input(self):
        for field, value in [("key", "ffff"), ("index", 9), ("draft", "private"), ("status", ""),
                             ("speech_uid", "12345"), ("mic", "RECORD_AUDIO: running")]:
            with self.subTest(field=field):
                self.q = Simulated()
                self.q.after_reply = lambda: setattr(self.q, field, value)
                with self.assertRaises(menu.Blocked):
                    self.check()
                self.assertEqual("Volume", self.q.inputs[-1])
                self.assertEqual("volume-read", self.report["stage"])


if __name__ == "__main__":
    unittest.main()
