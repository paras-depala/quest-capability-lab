"""Exercise the route job with an in-memory headset. No device calls."""
import importlib.util
from pathlib import Path
import unittest
from unittest.mock import patch


script = Path(__file__).resolve().parents[1] / "scripts" / "check-quest-routes.py"
spec = importlib.util.spec_from_file_location("routes", script)
routes = importlib.util.module_from_spec(spec)
spec.loader.exec_module(routes)
device = routes.controls.device
ASSISTANT = "dev.quest.assistant/.PanelActivity"
SHELL = "com.oculus.vrshell/com.oculus.vrshell.MainActivity"
RELAY = "com.oculus.vrshell/.intents.AndroidIntentsRelayActivity"
OTHER = "private/.Settings"
SOUND = """- STREAM_MUSIC:
   Muted: false
   Min: 0
   Max: 15
   Devices: speaker(2)
PlaybackActivityMonitor dump time: 10:00
  players:
"""


def display(component, key="abcdef", user=0):
    return f"Display: mDisplayId=0\n  mCurrentFocus=Window{{{key} u{user} {component}}}\n"


class Simulated(routes.Routes):
    def __init__(self):
        super().__init__("never-run", "private")
        self.component = ASSISTANT
        self.key = "abcdef"
        self.destination = SHELL
        self.user = 0
        self.candidates = 0
        self.digest = "a" * 64
        self.active_mic = self.active_media = False
        self.draft = self.status = ""
        self.commands = []
        self.launches = 0
        self.charge = 20
        self.after_type = self.after_send = lambda: None

    def _read_panel_nodes(self):
        if self.component != ASSISTANT:
            raise AssertionError("Read non-Assistant UI")
        button = {"enabled": "true", "clickable": "true"}
        return [{**button, "text": "Start Rosie"}, {"content-desc": "Media actions ready"},
                {**button, "text": "Send", "bounds": "[10,0][20,10]"},
                {**button, **device.COMPOSER, "text": self.draft, "focused": "true", "bounds": "[0,0][10,10]"},
                {**button, "class": "android.widget.TextView", "text": self.status},
                {"text": "Requested Quest settings.", "class": "android.widget.TextView", "clickable": "false"}]

    def simulate(self, *args, **kwargs):
        if args == ("devices", "-l"):
            self.candidates += 1
            return "private device model:Quest_3"
        if args[0] != "shell":
            raise AssertionError("Unexpected device operation")
        cmd = args[1:]
        if cmd == ("dumpsys", "package", device.ASSISTANT):
            return "  versionName=0.12.86\n"
        if cmd == ("pm", "path", device.ASSISTANT):
            return "package:/data/app/private/base.apk"
        if cmd == ("sha256sum", "/data/app/private/base.apk"):
            return self.digest
        if cmd == ("dumpsys", "battery"):
            return f"level: {self.charge}\n"
        if cmd == ("am", "get-current-user"):
            return str(self.user)
        if cmd[:3] == ("cmd", "package", "list"):
            return "package:com.oculus.vrshell uid:10069\n"
        if cmd[:3] == ("cmd", "appops", "get"):
            return "RECORD_AUDIO: allow" + (" running" if self.active_mic else "")
        if cmd == ("cmd", "media_session", "volume", "--stream", "3", "--get"):
            return "[V] volume is 10 in range [0..15]\n"
        if cmd == ("dumpsys", "audio"):
            return SOUND + ("  state:started\n" if self.active_media else "")
        if cmd == ("dumpsys", "window", "displays"):
            return display(self.component, self.key)
        if cmd == ("dumpsys", "input"):
            return f"  1: name='{self.key} {ASSISTANT}', displayId=0, inputConfig=DEFAULT,\n"
        if cmd[:2] == ("am", "start"):
            if cmd[-2:] != ("-n", ASSISTANT) or self.component not in (SHELL, RELAY):
                raise AssertionError("Unsafe return")
            self.launches += 1
            self.component, self.key = ASSISTANT, "bacaba"
            return ""
        if cmd[:3] != ("input", "-d", "0") or self.component != ASSISTANT:
            raise AssertionError("Unexpected operation or input outside Assistant")
        if cmd[3] == "text":
            self.draft = cmd[4].replace("%s", " ")
            self.after_type()
        elif cmd[3:] == ("tap", "15", "5"):
            self.commands.append(self.draft)
            self.status = dict(routes.ROUTES.values())[self.draft]
            if self.draft != "Bring Rosie back":
                self.component = self.destination
            self.draft = ""
            self.after_send()
        elif cmd[3:] != ("tap", "5", "5"):
            raise AssertionError("Unexpected input")
        return ""


class RouteTests(unittest.TestCase):
    def setUp(self):
        self.q = Simulated()
        self.report = {}
        for hook in (patch.object(device.Quest, "call", Simulated.simulate),
                     patch.object(routes.time, "sleep", return_value=None)):
            hook.start()
            self.addCleanup(hook.stop)

    def check(self, **options):
        self.q.run_routes("0.12.86", "a" * 64, self.report, **options)

    def test_only_known_components_on_primary_display(self):
        for component in [ASSISTANT, "dev.quest.assistant/dev.quest.assistant.PanelActivity"]:
            self.assertEqual(("assistant", "abcdef"), routes.focus_kind(display(component)))
        for component in (SHELL, RELAY):
            self.assertEqual(("shell", "abcdef"), routes.focus_kind(display(component)))
        for state in [display(OTHER), display(SHELL, user=10), display(ASSISTANT + "Extra"),
                      display("com.oculus.vrshell/.Other"), display("private/" + SHELL.split("/")[1]),
                      display(SHELL) + display(ASSISTANT), display(ASSISTANT).replace("Id=0", "Id=1")]:
            self.assertEqual(("other", None), routes.focus_kind(state))

    def test_core_distinguishes_accepted_from_visible_and_redacts(self):
        self.check()
        self.assertEqual(["Bring Rosie back", "Open Quest settings"], self.q.commands)
        self.assertEqual(2, self.q.candidates)
        self.assertEqual(1, self.q.launches)
        self.assertEqual("ACCEPTED", self.report["result"])
        self.assertTrue(self.report["routes"]["assistant"]["verified"])
        self.assertEqual({"sent": True, "accepted": True, "verified": False, "returned_from_shell": True},
                         self.report["routes"]["settings"])
        for name in ("private", "abcdef", SHELL, "Requested", "Open Quest"):
            self.assertNotIn(name, repr(self.report))

    def test_already_visible_is_verified(self):
        self.check(route="assistant")
        self.assertEqual("VERIFIED", self.report["result"])
        self.assertEqual(0, self.q.launches)

    def test_all_shortcuts_including_explicit_files_from_relay(self):
        self.q.component = self.q.destination = RELAY
        self.check(group="all", include_files=True)
        self.assertEqual(15, len(self.q.commands))
        self.assertEqual(15, self.q.candidates)
        self.assertEqual(15, self.q.launches)
        self.assertEqual(1, sum(v["verified"] for v in self.report["routes"].values()))

    def test_files_require_opt_in_and_selection_is_closed(self):
        self.assertTrue(set(routes.FILES).isdisjoint(routes.selection(None, "all", False)))
        for option in [dict(route=r) for r in routes.FILES] + [dict(group="files"), dict(group="custom"),
                     dict(route="Open Wi-Fi settings"), dict(group="all", route="assistant")]:
            with self.assertRaises(routes.Blocked):
                self.check(**option)
        self.assertEqual(0, self.q.candidates)

    def test_battery_reserve_before_each_route(self):
        self.q.after_send = lambda: setattr(self.q, "charge", 5)
        with patch.object(routes.sys, "stderr"), self.assertRaisesRegex(routes.Blocked, "battery-reserve"):
            self.check(group="all", reserve=5)
        self.assertEqual(["Bring Rosie back"], self.q.commands)
        self.assertFalse(self.report["routes"]["settings"]["sent"])

    def test_preflight_blocks_before_input(self):
        for attr, value, reason in [("user", 1, "primary-user-required"), ("digest", "b", "candidate-digest"),
                                    ("active_mic", True, "mic-not-idle"), ("active_media", True, "audio-active"),
                                    ("component", OTHER, "unsafe-start-focus"), ("draft", "private", "composer-has-draft"),
                                    ("status", "Requested Quest settings.", "stale-receipt")]:
            self.q = Simulated()
            setattr(self.q, attr, value)
            with self.assertRaisesRegex(routes.Blocked, reason):
                self.check(route="settings")
            self.assertEqual([], self.q.commands)
            self.assertEqual(0, self.q.launches)

    def test_changes_during_composition_block_send(self):
        for attr, value in [("user", 1), ("key", "1234"), ("component", SHELL), ("active_mic", True)]:
            self.q = Simulated()
            self.q.after_type = lambda: setattr(self.q, attr, value)
            with self.assertRaises(routes.Blocked):
                self.check(route="wifi")
            self.assertEqual([], self.q.commands)
            self.assertEqual(0, self.q.launches)

    def test_changed_focus_at_last_moment_blocks_restore_and_input(self):
        self.q.component = SHELL
        self.q.restoring = "1234"
        with self.assertRaisesRegex(routes.Blocked, "return-focus-changed"):
            self.q.launch_panel()
        self.q.window = self.q.key
        with self.assertRaisesRegex(routes.Blocked, "focus-changed"):
            self.q.call("shell", "input", "-d", "0", "tap", "5", "5", stage="test")

    def test_unknown_destination_blocks_without_inspection_or_restore(self):
        self.q.destination = OTHER
        with self.assertRaisesRegex(routes.Blocked, "destination-focus"):
            self.check(group="settings")
        self.assertEqual(["Open Quest settings"], self.q.commands)
        self.assertEqual(0, self.q.launches)
        self.assertFalse(self.report["routes"]["settings"]["accepted"])

    def test_stale_history_and_unexpected_reply_are_not_acceptance(self):
        self.q.after_send = lambda: setattr(self.q, "status", "private")
        with self.assertRaisesRegex(routes.Blocked, "reply-unconfirmed"):
            self.check(route="settings")
        self.assertNotIn("private", repr(self.report))
        self.assertTrue(self.report["routes"]["settings"]["sent"])
        self.assertFalse(self.report["routes"]["settings"]["accepted"])


if __name__ == "__main__":
    unittest.main()
