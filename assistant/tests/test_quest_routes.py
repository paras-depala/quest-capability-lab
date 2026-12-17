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
SETTINGS = "com.oculus.panelapp.settings/com.oculus.panelapp.settings.SettingsActivity"
FILES = "com.oculus.systemutilities/.FileManagerActivity"
SOUND_PAGE = "com.android.settings/.Settings$SoundSettingsActivity"
NOTIFICATIONS_PAGE = "com.android.settings/.Settings$ConfigureNotificationSettingsActivity"
SPA = "com.android.settings/com.android.settings.spa.SpaActivity"
WIFI = ('node index="0\nbounds="[0,0][1280,800]"\n'
        'node index="0\ntext="Wi-Fi"\nbounds="[370,41][1240,69]"\n')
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
        self.version = "0.12.86"
        self.plan_labels = []
        self.draft = self.status = ""
        self.commands = []
        self.launches = 0
        self.charge = 20
        self.is_system = True
        self.filtered = ""
        self.after_type = self.after_send = lambda: None
        self.markers = self.headings = 0
        self.after_heading = self.after_marker = lambda: None

    def _read_panel_nodes(self):
        if self.component != ASSISTANT:
            raise AssertionError("Read non-Assistant UI")
        button = {"enabled": "true", "clickable": "true"}
        return [{**button, "text": "Start Rosie"}, {"content-desc": "Media actions ready"},
                {**button, "text": "Send", "bounds": "[10,0][20,10]"},
                {**button, **device.COMPOSER, "text": self.draft, "focused": "true", "bounds": "[0,0][10,10]"},
                {**button, "class": "android.widget.TextView", "text": self.status},
                {"text": "Requested Quest settings.", "class": "android.widget.TextView", "clickable": "false"},
                *({"text": label} for label in self.plan_labels)]

    def simulate(self, *args, **kwargs):
        if args == ("devices", "-l"):
            self.candidates += 1
            return "private device model:Quest_3"
        if args[0] != "shell":
            raise AssertionError("Unexpected device operation")
        cmd = args[1:]
        if cmd[0].startswith("uiautomator dump --windows") and self.component in (SETTINGS, FILES, SPA):
            if self.commands == ["/check-wifi-sound"] and cmd != (routes.label_filter("settings"),):
                raise AssertionError("Unexpected filter")
            self.headings += 1
            filtered = self.filtered
            self.after_heading()
            return filtered
        if cmd == ("run-as", device.ASSISTANT, "touch", "cache/quest-wifi-sound.ready"):
            if self.commands != ["/check-wifi-sound"] or self.markers or self.component != SETTINGS:
                raise AssertionError("Unsafe marker")
            self.markers += 1
            self.status = "Requested sound settings."
            self.component = SOUND_PAGE
            self.after_marker()
            return ""
        if cmd == ("dumpsys", "package", device.ASSISTANT):
            return f"  versionName={self.version}\n"
        if cmd == ("pm", "path", device.ASSISTANT):
            return "package:/data/app/private/base.apk"
        if cmd == ("sha256sum", "/data/app/private/base.apk"):
            return self.digest
        if cmd == ("dumpsys", "battery"):
            return f"level: {self.charge}\n"
        if cmd == ("am", "get-current-user"):
            return str(self.user)
        if cmd[:5] == ("cmd", "package", "list", "packages", "-s"):
            return "package:" + cmd[-1] if self.is_system else ""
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
            if cmd[-2:] != ("-n", ASSISTANT) or self.component not in (SHELL, RELAY, SETTINGS, FILES, SOUND_PAGE, NOTIFICATIONS_PAGE, SPA):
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
            self.status = (routes.PLAN_RESULT if self.draft == routes.PLAN_ALERTS
                           else "Requested Wi-Fi settings." if self.draft == "/check-wifi-sound"
                           else dict(routes.ROUTES.values())[self.draft])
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

    def test_real_panel_roles_are_scoped_and_do_not_imply_a_specific_page(self):
        for component, role, subpage in [(SETTINGS, "settings", "wifi"), (FILES, "files", "downloads")]:
            for route in (role, subpage):
                self.q = Simulated()
                self.q.destination = component
                self.check(route=route, include_files=True)
                row = self.report["routes"][route]
                self.assertTrue(row["accepted"])
                self.assertEqual(role, row["system_app"])
                self.assertEqual(route == role, row["verified"])
                self.assertEqual(1, self.q.launches)

    def test_system_role_cannot_start_or_restore_a_mismatched_route(self):
        self.q.component = SETTINGS
        with self.assertRaisesRegex(routes.Blocked, "unsafe-start-focus"):
            self.check(route="settings")
        self.assertEqual([], self.q.commands)
        self.q.component = ASSISTANT
        self.q.destination = FILES
        with self.assertRaisesRegex(routes.Blocked, "destination-focus"):
            self.check(route="wifi")
        self.assertEqual(0, self.q.launches)

    def test_revisit_keeps_all_results_even_if_the_repeat_succeeds(self):
        self.q.destination = SETTINGS
        def page():
            page_name = next(name for name, (phrase, _) in routes.ROUTES.items()
                             if phrase == self.q.commands[-1])
            if page_name == "sound" and self.q.commands.count("Open sound settings") == 1:
                page_name = "notifications"
            text = next(text for text, role in routes.HEADINGS.items() if role == page_name)
            self.q.filtered = ('node index="0\nbounds="[0,0][1280,800]"\n'
                               f'node index="0\ntext="{text}"\nbounds="[370,41][1240,69]"')
        self.q.after_send = page
        self.check(group="revisit", verify_pages=True)
        rows = self.report["routes"]
        self.assertEqual(7, len(rows))
        self.assertEqual("wrong-page", self.report["failure_stage"])
        self.assertFalse(rows["sound"]["verified"])
        self.assertTrue(rows["sound#2"]["verified"])
        self.assertTrue(rows["notifications#2"]["verified"])

    def test_title_evidence_excludes_sidebar_and_multiple_headings(self):
        top = 'node index="0\nbounds="[0,0][1280,800]"\n'
        link = 'node index="2\ntext="Wi-Fi"\nbounds="[78,253][117,272]"\n'
        heading = 'node index="0\ntext="Display &amp; brightness"\nbounds="[370,41][1240,69]"\n'
        self.assertIsNone(routes.observed_page("settings", top + link))
        self.assertEqual("display", routes.observed_page("settings", top + link + heading))
        self.assertIsNone(routes.observed_page("settings", top + heading * 2))
        self.assertIsNone(routes.observed_page("settings", "<node " + top + heading))
        hands = 'node index="1\ntext="Hand and body tracking"\nbounds="[395,100][562,119]"\n'
        self.assertEqual("hands", routes.observed_page("settings", top + hands))
        self.q.destination = SETTINGS
        self.q.filtered = top + link + heading
        self.check(route="sound", verify_pages=True)
        self.assertEqual("wrong-page", self.report["failure_stage"])
        self.assertTrue(self.report["routes"]["sound"]["accepted"])
        self.assertFalse(self.report["routes"]["sound"]["verified"])

    def test_selected_parent_and_child_required_for_files(self):
        outer = 'node index="0\ncontent-desc="Media"\nselected="true"\nclickable="true"\nbounds="[40,240][279,295]"\n'
        child = 'node index="0\ntext="Media"\nselected="true"\nbounds="[93,257][141,279]"\n'
        for sample in [child, outer, outer + child.replace("Media", "Downloads"),
                       outer + child.replace("257", "200"), outer + child.replace("true", "false")]:
            self.assertIsNone(routes.observed_page("files", sample))
        self.q.destination = FILES
        self.q.filtered = outer + child
        self.check(route="media", include_files=True, verify_pages=True)
        self.assertTrue(self.report["routes"]["media"]["verified"])

    def test_only_specific_trusted_android_destinations_count(self):
        self.q.destination = SOUND_PAGE
        self.check(route="sound")
        self.assertTrue(self.report["routes"]["sound"]["verified"])
        self.q = Simulated()
        self.q.destination = SOUND_PAGE
        with self.assertRaisesRegex(routes.Blocked, "destination-focus"):
            self.check(route="battery")
        self.assertEqual(0, self.q.launches)
        for text, verified in [("All apps", True), ("", False)]:
            self.q = Simulated()
            self.q.destination = SPA
            self.q.filtered = 'node index="0\ntext="' + text + '"\nbounds="[30,133][189,194]"\n'
            self.check(route="apps", verify_pages=True)
            self.assertEqual(verified, self.report["routes"]["apps"]["verified"])

    def test_unverified_package_and_changing_destination_are_blocked(self):
        self.q.destination = SETTINGS
        self.q.is_system = False
        with self.assertRaisesRegex(routes.Blocked, "unverified-system-owner"):
            self.check(route="settings")
        self.assertEqual(0, self.q.launches)
        self.q = Simulated()
        self.q.destination = SETTINGS
        original = self.q.idle_level
        def changed():
            if self.q.component == SETTINGS:
                self.q.key = "dabc"
            return original()
        self.q.idle_level = changed
        with self.assertRaisesRegex(routes.Blocked, "destination-focus"):
            self.check(route="settings")
        self.assertEqual(0, self.q.launches)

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

    def test_plan_alerts_requires_both_a_new_receipt_and_the_right_window(self):
        self.q.version = "0.12.89"
        self.q.destination = NOTIFICATIONS_PAGE
        self.q.after_send = lambda: self.q.plan_labels.extend([routes.PLAN_ALERTS, routes.ROUTES["notifications"][1]])
        self.q.run_routes(self.q.version, self.q.digest, self.report, plan_alerts=True)
        self.assertEqual("VERIFIED", self.report["result"])
        self.assertEqual([routes.PLAN_ALERTS], self.q.commands)
        self.assertNotIn(routes.PLAN_ALERTS, repr(self.report))
        with self.assertRaisesRegex(routes.Blocked, "stale-plan-evidence"):
            self.q.run_routes(self.q.version, self.q.digest, {}, plan_alerts=True)
        self.assertEqual([routes.PLAN_ALERTS], self.q.commands)

    def test_plan_alerts_blocks_unsupported_build_and_unexpected_page(self):
        with self.assertRaisesRegex(routes.Blocked, "settings-tool-build-required"):
            self.check(plan_alerts=True)
        self.assertEqual([], self.q.commands)
        self.q.version = "0.12.89"
        self.q.destination = SOUND_PAGE
        with self.assertRaisesRegex(routes.Blocked, "plan-focus-changed"):
            self.q.run_routes(self.q.version, self.q.digest, self.report, plan_alerts=True)
        self.assertEqual(0, self.q.launches)

    def test_plan_alerts_does_not_claim_success_from_an_activity_alone(self):
        self.q.version = "0.12.89"
        self.q.destination = NOTIFICATIONS_PAGE
        with self.assertRaisesRegex(routes.Blocked, "plan-receipt-unconfirmed"):
            self.q.run_routes(self.q.version, self.q.digest, self.report, plan_alerts=True)
        row = self.report["routes"]["plan-alerts"]
        self.assertTrue(row["page_verified"])
        self.assertFalse(row["verified"] or row["accepted"])

    def test_wifi_sound_single_composer_request_and_verified_background_handoff(self):
        self.q.destination, self.q.filtered = SETTINGS, WIFI
        self.check(wifi_sound=True)
        self.assertEqual(["/check-wifi-sound"], self.q.commands)
        self.assertEqual((2, 2, 1, 1), (self.q.candidates, self.q.headings, self.q.markers, self.q.launches))
        self.assertEqual("VERIFIED", self.report["result"])
        row = self.report["routes"]["wifi-sound"]
        for key in ("sent", "wifi_verified", "marker_sent", "sound_verified", "accepted", "verified"):
            self.assertTrue(row[key])
        for value in ("private", "abcdef", SOUND_PAGE, SETTINGS, "Requested", "/check-", "cache/", "bounds"):
            self.assertNotIn(value, repr(self.report))

    def test_wifi_sound_never_part_of_a_group_and_blocks_stale_final_reply(self):
        for selection in ({"route": "wifi"}, {"group": "all"}):
            with self.assertRaisesRegex(routes.Blocked, "multiple-selections"):
                self.check(wifi_sound=True, **selection)
        self.assertNotIn("wifi-sound", routes.selection(None, "all", True))
        self.q.status = "Requested sound settings."
        with self.assertRaisesRegex(routes.Blocked, "stale-receipt"):
            self.check(wifi_sound=True)
        self.assertEqual([], self.q.commands)
        self.assertEqual(0, self.q.markers)

    def test_wifi_sound_no_marker_on_missing_wrong_or_changed_wifi_evidence(self):
        for component, filtered in [(SHELL, ""), (OTHER, ""), (SOUND_PAGE, ""), (SETTINGS, ""),
                                    (SETTINGS, WIFI.replace("Wi-Fi", "Bluetooth")),
                                    (SETTINGS, WIFI.replace("[370,41][1240,69]", "[78,253][117,272]")),
                                    (SETTINGS, WIFI * 2)]:
            self.q = Simulated()
            self.q.destination, self.q.filtered = component, filtered
            with self.assertRaises(routes.Blocked):
                self.check(wifi_sound=True)
            self.assertEqual((0, 0), (self.q.markers, self.q.launches))
        for field, value in [("key", "abcd"), ("filtered", ""), ("digest", "b" * 64),
                             ("active_media", True), ("active_mic", True), ("user", 1),
                             ("sent_at", -100), ("is_system", False)]:
            with self.subTest(field=field):
                self.q = Simulated()
                self.q.destination, self.q.filtered = SETTINGS, WIFI
                self.q.after_heading = lambda: setattr(self.q, field, value)
                with self.assertRaises(routes.Blocked):
                    self.check(wifi_sound=True)
                self.assertEqual((0, 0), (self.q.markers, self.q.launches))

    def test_wifi_sound_one_marker_no_restore_for_wrong_or_unstable_sound_activity(self):
        for component in (SETTINGS, SHELL, OTHER, SPA, ASSISTANT):
            self.q = Simulated()
            self.q.destination, self.q.filtered = SETTINGS, WIFI
            self.q.after_marker = lambda: setattr(self.q, "component", component)
            with self.assertRaisesRegex(routes.Blocked, "sound-unconfirmed|sound-focus"):
                self.check(wifi_sound=True)
            self.assertEqual((1, 0), (self.q.markers, self.q.launches))
            self.assertFalse(self.report["routes"]["wifi-sound"]["verified"])
        for change_at in (2, 3):
            self.q = Simulated()
            self.q.destination, self.q.filtered = SETTINGS, WIFI
            focus = self.q.focus
            count = 0
            def changing():
                nonlocal count
                if self.q.markers:
                    count += 1
                    if count == change_at:
                        self.q.component = SHELL
                return focus()
            self.q.focus = changing
            with self.assertRaisesRegex(routes.Blocked, "sound-changed|destination-focus"):
                self.check(wifi_sound=True)
            self.assertEqual((1, 0), (self.q.markers, self.q.launches))

    def test_wifi_sound_observed_activity_cannot_replace_the_fresh_reply(self):
        self.q.destination, self.q.filtered = SETTINGS, WIFI
        self.q.after_marker = lambda: setattr(self.q, "status", "Requested Wi-Fi settings.")
        with self.assertRaisesRegex(routes.Blocked, "reply-unconfirmed"):
            self.check(wifi_sound=True)
        row = self.report["routes"]["wifi-sound"]
        self.assertTrue(row["sound_verified"])
        self.assertFalse(row["accepted"])
        self.assertFalse(row["verified"])
        self.assertEqual((1, 1), (self.q.markers, self.q.launches))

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
