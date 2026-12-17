import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location("room", Path(__file__).resolve().parents[1] / "scripts/check-quest-room.py")
room = importlib.util.module_from_spec(spec)
spec.loader.exec_module(room)

RUN = """check=armed
xr_focus=false
xr_focus=true
panel_ready
avatar_listeners_ready
selection=Chat
selection=Work
selection=Chat
check=tabs_verified"""


def fixture(**updates):
    values = {key: False for key in room.MEDIA_FLAGS}
    values.update({key: True for key in room.PROOF})
    values.update(room=True, xr_ready=True, voice_probe="verified", decode_ms=444,
                  first_frame_ms=380, duration_ms=2000, elapsed_ms=2360, position_ms=1980,
                  speech_track=True, continuous=True, hold=True, resume=True, automatic=False)
    values.update(updates)
    return "INSTRUMENTATION_RESULT: unknown=private\n" + "".join(
        f"INSTRUMENTATION_RESULT: {key}={str(value).lower()}\n" for key, value in values.items()
    ) + "INSTRUMENTATION_CODE: -1\n"


class SyntheticTests(unittest.TestCase):
    def test_requires_xr_and_playback_for_room_and_redacts_failures(self):
        report = {}
        room.synthetic_evidence(fixture(), True, report)
        self.assertNotIn("private", str(report))
        room.synthetic_evidence(fixture(room=False, xr_ready=False), False, report)
        for result in (fixture(room=False), fixture(xr_ready=False), fixture(advanced=False),
                       fixture(position_ms=0), fixture(signal=False), fixture(rosie=False),
                       fixture(media_before=True), fixture(unknown_after=True),
                       fixture(exact=False), fixture(voice_probe="private"), fixture() * 2,
                       fixture().replace("CODE: -1", "CODE: 0")):
            with self.assertRaises(room.Blocked):
                room.synthetic_evidence(result, True, report)
            self.assertNotIn("private", str(report))

    def test_only_scoped_mixer_and_complete_held_speech(self):
        audio = {key: True for key in room.MEDIA_FLAGS if not key.startswith("media_") and not key.endswith("initial")}
        room.synthetic_evidence(fixture(**audio), True, {})
        for patch in (dict(raw_initial=True), dict(unknown_initial=True, mixer_initial=True),
                      dict(mixer_before=False), dict(unknown_at_reply=False), dict(media_after=True),
                      dict(hold=False), dict(resume=False), dict(continuous=False), dict(speech_track=False)):
            with self.assertRaises(room.Blocked):
                room.synthetic_evidence(fixture(**(audio | patch)), True, {})
        with self.assertRaises(room.Blocked):
            room.synthetic_evidence(fixture(room=False, xr_ready=False, **audio), False, {})

    def test_missing_mixer_evidence_is_only_valid_on_legacy_candidate(self):
        old = "\n".join(s for s in fixture().splitlines() if "mixer_" not in s and "raw_" not in s)
        room.synthetic_evidence(old, True, {}, legacy=True)
        with self.assertRaises(room.Blocked):
            room.synthetic_evidence(old, True, {})
        with self.assertRaises(room.Blocked):
            room.synthetic_evidence(fixture().replace("mixer_before=false", "missing=false"), True, {})

    def test_measured_decoder_metrics_are_required_on_new_candidates(self):
        for count in (1, 2, 4):
            report = {}
            room.synthetic_evidence(fixture(workers=count, scope_ms=2, fallback=False), True, report)
            room.decoder_evidence(report["evidence"])
        for patch in (dict(workers=0), dict(workers=3), dict(scope_ms=500), dict(fallback="private")):
            report = {}
            room.synthetic_evidence(fixture(**(dict(workers=2, scope_ms=2, fallback=True) | patch)), True, report)
            self.assertNotIn("private", str(report))
            with self.assertRaises(room.Blocked):
                room.decoder_evidence(report["evidence"])

    def test_explicit_plan_requires_verified_reply(self):
        room.synthetic_evidence(fixture(chat_ready=True, plan_match=True, plan_ms=351), True, {"job": room.PLAN})
        for raw in (fixture(), fixture(chat_ready=True, plan_ms=200), fixture(plan_match=True, plan_ms=200)):
            with self.assertRaises(room.Blocked):
                room.synthetic_evidence(raw, True, {"job": room.PLAN})

    def test_rejects_non_idle_scope_before_instrumentation(self):
        from unittest.mock import Mock
        app = room.SyntheticVoice("never-run", "private")
        app.verify_candidate = Mock()
        app.idle_level = Mock(return_value=10)
        app.instrument = Mock(return_value=fixture())
        owner = "u0 com.oculus.vrshell/.MainActivity"
        samples = {
            "settings": "dev.quest.assistant/.MediaNavigationService",
            "am": "0", "cmd": "package:com.oculus.vrshell uid:10069",
            "power": "  lastUserActivityTime=3000000 (131000 ms ago)",
            "battery": "level: 41", "input_method": "mInputShown=false",
            "services": "MediaNavigationService", "audio": "riid 123; active? false",
            "activities": "mResumedActivity: ActivityRecord{222 " + owner + " t1}",
            "window": "Display: mDisplayId=0\nmCurrentFocus=Window{abcd " + owner + "}\n",
        }

        def shell(*args):
            return samples[args[0] if args[0] != "dumpsys" else args[2] if args[1] == "activity" else args[1]]

        app.shell = shell
        report = {"job": "synthetic-room-voice"}
        bar = "topResumedActivity=ActivityRecord{c u0 com.oculus.vrshell/com.oculus.panelapp.controlbar.ControlBarActivity t2}"
        for key, changed in (("services", "BackgroundVoiceService"), ("services", "VisionCaptureService"),
                             ("audio", "riid 24; active? true"), ("activities", bar),
                             ("activities", samples["activities"] + "\n" + bar.replace("ControlBar", "Library")),
                             ("activities", samples["activities"] + "\nActivityRecord{a u0 dev.quest.assistant/.RoomActivity}"),
                             ("activities", "mResumedActivity: ActivityRecord{b u0 other/.App}"),
                             ("window", samples["window"].replace("MainActivity", "intents.AndroidIntentsRelayActivity")),
                             ("power", "  lastUserActivityTime=4000000 (500 ms ago)"), ("power", ""),
                             ("battery", "level: 5"), ("input_method", "mInputShown=true"), ("am", "1")):
            old, samples[key] = samples[key], changed
            with self.assertRaises(room.Blocked):
                app.run("0.12.91", "a" * 64, report)
            samples[key] = old
            app.instrument.assert_not_called()
        main = samples["activities"]
        placeholder = main.replace(".MainActivity", ".FocusPlaceholderActivity")
        samples["activities"] = placeholder
        with self.assertRaises(room.Blocked):
            app.idle_shell()
        samples["activities"] += "\n" + main.replace(".MainActivity", ".HomeActivity")
        with self.assertRaises(room.Blocked):
            app.idle_shell()
        original = samples["window"]
        samples["window"] = original.replace(".MainActivity", "com.oculus.vrshell.FocusPlaceholderActivity")
        self.assertEqual(app.idle_shell(), "abcd")
        samples["activities"] = main + "\n" + bar
        samples["window"] = original
        app.run("0.12.91", "a" * 64, report)
        app.instrument.assert_called_once_with("synthetic-room-voice")
        self.assertEqual(report["result"], "SYNTHETIC_VERIFIED")
        self.assertEqual(report["follow_up"], "verify-media-service-connection")

    def test_an_enabled_service_and_a_live_connection_are_separate(self):
        enabled = "dev.quest.assistant/.MediaNavigationService"
        running = "ServiceRecord{def u0 " + enabled + "}\n app=ProcessRecord{abc}\n hasBound=true"
        self.assertEqual(room.media_connection(enabled, running), "bound")
        self.assertEqual(room.media_connection("null", running), "not-enabled")
        for state in ("", running.replace("hasBound=true", "hasBound=false"),
                      running.replace("app=ProcessRecord{abc}", "app=null"),
                      running.replace("MediaNavigationService", "OtherService")):
            self.assertEqual(room.media_connection(enabled, state), "enabled-unconfirmed")


class RoomTests(unittest.TestCase):
    def test_current_room_alternates_and_restores(self):
        for lines in (RUN, RUN.replace("Work", "tmp").replace("Chat", "Work").replace("tmp", "Chat")):
            result = room.evidence("private\n" + lines)
            self.assertTrue(all(result.values()))
            self.assertNotIn("Chat", str(result))
            self.assertNotIn("private", str(result))

    def test_stale_partial_and_interrupted_checks(self):
        for lines in (RUN.split("\n", 1)[1], RUN + "\n" + RUN):
            with self.assertRaises(room.Blocked):
                room.evidence(lines)
        for line in RUN.splitlines()[2:]:
            self.assertFalse(all(room.evidence(RUN.replace(line, "", 1)).values()))
        for change in ("xr_focus=false\nselection=Work", "selection=Work\nselection=Chat", "selection=Chat"):
            self.assertFalse(all(room.evidence(RUN.replace("selection=Work", change)).values()))
        self.assertFalse(all(room.evidence(RUN + "\nxr_focus=false").values()))
        self.assertFalse(all(room.evidence("panel_ready\n" + RUN.replace("panel_ready", "")).values()))

    def test_private_scene_requires_single_selected_tab_and_owner(self):
        def tab(name, x, selected):
            return (f'resource-id="dev.quest.assistant:id/room_{name}"\n'
                    f'package="dev.quest.assistant"\n clickable="true"\n enabled="true"\n'
                    f'selected="{selected}"\nbounds="[{x},10][{x+10},30]"\n')
        layout = ('display id="9"\n' + tab("chat", 10, "true") + tab("work", 40, "false") +
                  tab("toggle", 70, "false") + 'resource-id="dev.quest.assistant:id/room_options"\n'
                  'package="dev.quest.assistant"\n')
        display, buttons, selected, options = room.scene_controls(layout)
        self.assertEqual((9, "chat", True), (display, selected, options))
        self.assertEqual((40, 10, 50, 30), buttons["work"])
        for invalid in (layout * 2, layout.replace('id="9"', 'id="0"'),
                        layout.replace('selected="false"', 'selected="true"', 1),
                        layout.replace('package="dev.quest.assistant"', 'package="other"', 1),
                        layout.replace('enabled="true"', 'enabled="false"', 1),
                        layout.replace('selected="true"', 'selected="false"')):
            with self.assertRaises(room.Blocked):
                room.scene_controls(invalid)

    def test_only_the_attached_surface_can_take_focus(self):
        app = room.SceneTabs("never-run", "private")
        app.app_pid, app.app_uid = "111", "10015"
        buttons = {"chat": (10, 10, 30, 40), "work": (50, 10, 80, 40), "toggle": (100, 10, 130, 40)}
        meta = {
            "cmd": "RECORD_AUDIO: allow", "am": "0", "pidof": "111", "input_method": "",
            "window": "mCurrentFocus=Window{ffaa u0 dev.quest.assistant/scene}",
            "activity": "mResumedActivity: dev.quest.assistant/.RoomActivity",
            "input": ("name='ffaa dev.quest.assistant', displayId=9, inputConfig=0x0, alpha=1.00, "
                      "frame=[0,0][300,400], globalScale=1.000000, ownerPid=111, ownerUid=10015,"),
        }
        def stub(*args):
            return meta[args[1] if args[0] == "dumpsys" else args[0]]
        app.shell = stub
        self.assertEqual("ffaa", app.scope(9, buttons))
        for key, value in (("cmd", "RECORD_AUDIO: running"), ("pidof", "222"),
                           ("window", meta["window"].replace("ffaa", "ffbb")),
                           ("input", meta["input"].replace("ownerPid=111", "ownerPid=222")),
                           ("input", meta["input"]+"\n"+meta["input"])):
            old = meta[key]
            meta[key] = value
            with self.assertRaises(room.Blocked):
                app.scope(9, buttons)
            meta[key] = old

    def test_no_dispatch_on_old_version(self):
        job = room.Room("never-run", "private")
        with self.assertRaisesRegex(room.Blocked, "room-check-build-required"):
            job.run("0.12.89", "a" * 64, {})
