from contextlib import redirect_stdout
import importlib.util
import io
import json
from pathlib import Path
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET


path = Path(__file__).parents[1] / "scripts" / "check-stremio-on-quest.py"
spec = importlib.util.spec_from_file_location("stremio_device_check", path)
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)


class StremioDeviceReportTest(unittest.TestCase):
    def setUp(self):
        self.report = {
            "request_kind": "next", "assistant_version": "0.12.13",
            "stremio_package": "com.stremio.twod", "episode_confirmed": True,
            "episode_season": 2, "episode_number": 1, "stream_scan": "complete",
            "stream_scrolls_accepted": 3, "stream_page_changes": 3,
            "stream_click_accepted": True, "selected_resolution": 2160,
            "selected_seed_count": 48, "playback_observed": True,
        }

    def result(self, **change):
        return check.check_result({**self.report, **change}, "next-season", "0.12.13", (2, 1), (2160, 48))

    def test_season_transition_must_match_expected_episode_and_rank(self):
        self.assertIsNone(self.result())
        self.assertEqual("unexpected-episode", self.result(episode_season=1))
        self.assertEqual("unexpected-stream-rank", self.result(selected_seed_count=47))
        self.assertEqual("report-context-mismatch", self.result(request_kind="exact"))
        self.assertEqual("ranking-expectation-unavailable",
                         check.check_result(self.report, "next-season", "0.12.13", (2, 1), None))

    def test_accepted_click_cannot_prove_scroll_or_playback(self):
        self.assertEqual("compare-all-streams", self.result(stream_page_changes=0))
        self.assertEqual("compare-all-streams", self.result(stream_scan="visible-only"))
        self.assertEqual("select-stream", self.result(stream_click_accepted=False))
        self.assertEqual("verify-playback", self.result(playback_observed=False))
        self.assertEqual("viewport-did-not-change", self.result(stream_selection_issue="viewport-did-not-change"))
        self.assertEqual("choose-stream", self.result(episode_confirmed=False, last_stage="choose-stream"))

    def test_output_allowlist_omits_unrecognized_fields_and_values(self):
        info = check.redacted({**self.report, "attempt": "internal ID", "title": "private title",
                               "last_stage": "raw UI label", "stream_scan": "raw UI label"})
        self.assertTrue(info["playback_observed"])
        self.assertNotIn("attempt", info)
        self.assertNotIn("title", info)
        self.assertNotIn("last_stage", info)
        self.assertNotIn("stream_scan", info)

    def test_playback_evidence_is_bound_to_the_active_stremio_session(self):
        session = ("  Test player\n    package=com.stremio.twod\n    active=true\n"
                   "    state=PlaybackState {state=3, position=610, buffered position=981, speed=1.0, updated=1932}\n")
        wrong_app = session.replace("com.stremio.twod", "dev.quest.assistant")
        buffering = session.replace("state=3", "state=6")
        self.assertEqual(("playing", True), check.stremio_session_state(wrong_app + "\n" + session))
        self.assertEqual(("buffering", False), check.stremio_session_state(wrong_app + "\n" + buffering))
        self.assertEqual(("inactive", False), check.stremio_session_state(session.replace("active=true", "active=false")))
        self.assertEqual(("ambiguous", False), check.stremio_session_state(session + "\n" + session))
        self.assertEqual(("playing", False), check.stremio_session_state(session.replace("position=610", "position=0")))
        self.assertEqual(("no-session", False), check.stremio_session_state(wrong_app))
        self.assertEqual(("unavailable", False), check.stremio_session_state("Permission Denial"))

    def test_probe_reports_state_changes_without_raw_session_information(self):
        quest = check.Quest("adb", "quest")
        session = ("  Test player\n    package=com.stremio.twod\n    active=true\n"
                   "    state=PlaybackState {state=%d, position=0, buffered position=0, speed=0.0, "
                   "error=private provider error}\n")
        with patch.object(quest, "call", side_effect=[session % code for code in (8, 6, 6, 7)]), \
                patch.object(check.time, "sleep"):
            self.assertEqual({
                "android_stremio_session_states": ["connecting", "buffering", "error"],
                "android_playing_session_verified": False,
            }, quest.observe_playback())

    def test_playback_state_command_only_reads_the_quest_and_session(self):
        output = io.StringIO()
        args = ["runner", "playback-state", "--adb", "adb", "--serial", "quest"]
        with patch.object(check.sys, "argv", args), patch.object(check.time, "sleep"), \
                patch.object(check.Quest, "call", side_effect=[
                    "List of devices attached\nquest device usb:1 model:Quest_3\n",
                    *(["MEDIA SESSION SERVICE\n"] * 4),
                ]) as calls, redirect_stdout(output):
            self.assertEqual(0, check.main())
        self.assertEqual([("devices", "-l")] + [("shell", "dumpsys", "media_session")] * 4,
                         [call.args for call in calls.call_args_list])
        self.assertEqual({
            "job": "playback-state", "android_stremio_session_states": ["no-session"],
            "android_playing_session_verified": False, "result": "OBSERVED",
        }, json.loads(output.getvalue()))

    def test_named_approval_rejects_another_episode_in_the_same_dialog(self):
        import unittest.mock

        quest = check.Quest("adb", "quest")
        expected = "Play Example season 1 episode 1 in Stremio?"
        suffix = " The action is limited to the selected app and its supported media controls."
        title = ET.Element("node", {"resource-id": "android:id/alertTitle", "text": "Approve media navigation?"})
        message = ET.Element("node", {"resource-id": "android:id/message", "enabled": "true",
                                      "text": expected.replace("episode 1", "episode 2") + suffix})
        button = ET.Element("node", {"resource-id": "android:id/button1", "enabled": "true",
                                     "clickable": "true", "text": "APPROVE"})
        with unittest.mock.patch.object(quest, "read_report", return_value={}), \
                unittest.mock.patch.object(quest, "panel_nodes", return_value=[title, message, button]), \
                unittest.mock.patch.object(quest, "tap_control") as tap:
            with self.assertRaisesRegex(check.Blocked, "unexpected-media-approval"):
                quest.approve_named_playback(expected, None)
            tap.assert_not_called()
            message.set("text", expected + suffix)
            self.assertTrue(quest.approve_named_playback(expected, None))
            tap.assert_called_once_with(button)
