"""Simulate the named composer job without a headset."""
import importlib.util
from pathlib import Path
import unittest


script = Path(__file__).resolve().parents[1] / "scripts" / "check-quest-controls.py"
spec = importlib.util.spec_from_file_location("controls", script)
controls = importlib.util.module_from_spec(spec)
spec.loader.exec_module(controls)


def volume(index):
    return f"[V] volume is {index} in range [0..15]\n"


def audio(route="speaker(2)", muted=False):
    return f"""
- STREAM_MUSIC:
   Muted: {str(muted).lower()}
   Min: 0
   Max: 15
   Current: speaker: 10
   Devices: {route}
- STREAM_ALARM:
   Muted: false
   Devices: private-name
PlaybackActivityMonitor dump time: 10:00
  players:
    AudioPlaybackConfiguration piid:4 deviceId:0 type:1 u/pid:10069/2 state:started attr:AudioAttributes: usage=USAGE_GAME
"""


class Simulated(controls.Controls):
    def __init__(self):
        super().__init__("never-run", "private")
        self.index = 10
        self.commands = []
        self.route = "speaker(2)"
        self.reply = ""
        self.draft = ""
        self.after_down = lambda: None
        self.before_restore = lambda: None
        self.focus = "test"
        self.block_mic = False
        self.candidate = False
        self.ignore_down = False

    def verify_candidate(self, version, digest):
        self.candidate = True

    def require_panel_focus(self):
        return self.focus

    def require_panel_touch(self):
        return self.focus

    def launch_panel(self):
        if not self.candidate:
            raise AssertionError("Missing preflight")

    def shell(self, *args):
        if args == ("am", "get-current-user"):
            return "0"
        if args[:3] == ("cmd", "package", "list"):
            return "package:com.oculus.vrshell uid:10069\n"
        if args[:3] == ("cmd", "appops", "get"):
            return "RECORD_AUDIO: allow" + (" running" if self.block_mic else "")
        if args == ("cmd", "media_session", "volume", "--stream", "3", "--get"):
            return volume(self.index)
        if args == ("dumpsys", "audio"):
            return audio(self.route)
        if args == ("dumpsys", "battery"):
            return "status: 3\nlevel: 31\n"
        raise AssertionError("Unexpected shell command")

    def panel_nodes(self):
        button = {"enabled": "true", "clickable": "true"}
        return [{**button, "text": "Start Rosie"}, {"content-desc": "Media actions ready"},
                {**button, "text": "Send", "bounds": "[10,0][20,10]"},
                {**button, **controls.device.COMPOSER, "text": self.draft, "focused": "true", "bounds": "[0,0][10,10]"},
                {**button, "text": self.reply, "class": "android.widget.TextView"},
                {"text": "private", "class": "android.widget.TextView", "clickable": "false"}]

    def call(self, *args, **kwargs):
        if args[:4] != ("shell", "input", "-d", "0"):
            raise AssertionError("Unexpected operation")
        if args[4] == "text":
            self.draft = args[5].replace("%s", " ")
            if self.draft == "Volume up":
                self.before_restore()
        elif args[4:] == ("tap", "15", "5"):
            self.commands.append(self.draft)
            if self.draft == "Battery level":
                self.reply = "Battery 31 percent."
            elif self.draft == "How loud is it":
                self.reply = "Media volume is 67 percent."
            elif self.draft == "Volume down":
                if not self.ignore_down:
                    self.index -= 1
                self.reply = "Media volume is 60 percent."
                self.after_down()
            elif self.draft == "Volume up":
                self.index += 1
                self.reply = "Media volume is 67 percent."
            else:
                raise AssertionError("Unexpected phrase")
            self.draft = ""
        elif args[4:] != ("tap", "5", "5"):
            raise AssertionError("Unexpected action")
        return ""


class ControlTests(unittest.TestCase):
    def setUp(self):
        self.q = Simulated()
        self.report = {}

    def check(self):
        self.q.run("0.12.85", "a" * 64, self.report)

    def test_roundtrip_and_redaction(self):
        self.check()
        self.assertEqual(["Battery level", "How loud is it", "Volume down", "Volume up"], self.q.commands)
        self.assertEqual(10, self.q.index)
        self.assertEqual("verified", self.report["restore"])
        self.assertNotIn("private", repr(self.report))
        self.assertNotIn("speaker", repr(self.report))

    def test_stream_sections_can_be_indented(self):
        sample = audio().replace("- STREAM_", "  - STREAM_")
        self.assertEqual(controls.Level(10, 15, "speaker(2)"),
                         controls.level_from(volume(10), sample, "10069"))

    def test_active_audio_unknown_shell_and_unknown_route_fail(self):
        for sample in [audio().replace("10069/", "100690/"), audio().replace("USAGE_GAME", "USAGE_MEDIA"),
                       audio(muted=True), audio("bluetooth"), audio().replace("players:", "unknown"),
                       audio() + "AudioPlaybackConfiguration u/pid:10010/42 state:started\n"]:
            with self.assertRaises(controls.Blocked):
                controls.level_from(volume(10), sample, "10069")

    def test_active_mic_and_low_start_fail_before_typing(self):
        for active, index in [(True, 10), (False, 2), (False, 0)]:
            self.q.block_mic, self.q.index = active, index
            with self.assertRaises(controls.Blocked):
                self.check()
            self.assertEqual([], self.q.commands)

    def test_never_overwrite_draft(self):
        self.q.draft = "private"
        with self.assertRaisesRegex(controls.Blocked, "composer-has-draft"):
            self.check()
        self.assertEqual([], self.q.commands)

    def test_no_increase_on_ignored_lower(self):
        self.q.ignore_down = True
        with self.assertRaisesRegex(controls.Blocked, "lower-unconfirmed"):
            self.check()
        self.assertNotIn("Volume up", self.q.commands)

    def test_restore_after_bad_reply(self):
        self.q.after_down = lambda: setattr(self.q, "reply", "private")
        with self.assertRaisesRegex(controls.Blocked, "reply-unconfirmed"):
            self.check()
        self.assertEqual(10, self.q.index)
        self.assertEqual("verified", self.report["restore"])

    def test_changed_device_user_index_or_window_blocks_raise(self):
        for name, value in [("route", "usb"), ("index", 8), ("focus", "different"), ("block_mic", True)]:
            self.q = Simulated()
            self.q.after_down = lambda: setattr(self.q, name, value)
            with self.assertRaises(controls.Blocked):
                self.check()
            self.assertNotIn("Volume up", self.q.commands)

    def test_last_pre_send_guard_catches_manual_adjustment_while_typing(self):
        self.q.before_restore = lambda: setattr(self.q, "index", 8)
        with self.assertRaisesRegex(controls.Blocked, "level-changed"):
            self.check()
        self.assertEqual(8, self.q.index)
        self.assertNotIn("Volume up", self.q.commands)


if __name__ == "__main__":
    unittest.main()
