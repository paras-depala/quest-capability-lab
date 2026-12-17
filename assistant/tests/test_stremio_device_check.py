import importlib.util
from pathlib import Path
import unittest
from unittest import mock
import xml.etree.ElementTree as ET


path = Path(__file__).parents[1] / "scripts" / "check-stremio-on-quest.py"
spec = importlib.util.spec_from_file_location("stremio_device_check", path)
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)


class StremioDeviceReportTest(unittest.TestCase):
    def test_named_exact_wordings_keep_the_requested_episode(self):
        for name in check.WORDINGS:
            phrase = check.exact_phrase(name, "Example Series", 2, 11)
            self.assertEqual(phrase.count("Example Series"), 1)
            self.assertRegex(phrase.lower(), r"season 2 episode 11|episode 11 of season 2|s02e11")
            self.assertRegex(phrase, r"^[a-zA-Z0-9 .]+$")
        with self.assertRaises(KeyError):
            check.exact_phrase("arbitrary", "Example Series", 2, 11)

    def test_route_evidence_redacts_everything_but_the_flag(self):
        for flag in (True, False):
            evidence = check.redacted({"model_episode_tool": flag, "prompt": "private"})
            self.assertIs(evidence["model_episode_tool"], flag)
            self.assertNotIn("prompt", evidence)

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

    def test_movie_requires_matching_player_clock_without_episode(self):
        report = dict(request_kind="movie", assistant_version="0.12.39", stremio_package=check.STREMIO,
                      movie_confirmed=True, player_clock_advanced=True, playback_observed=True,
                      stream_scan="background", direct_dispatched=True, background_lookup="ranked",
                      unique_ranked_stream_seen=True, stream_scrolls_attempted=0, stream_click_attempted=False,
                      active_window_seen=True, selected_resolution=1080, selected_seed_count=5,
                      last_stage="playback-observed")
        def result(**changes):
            return check.check_result({**report, **changes}, "movie", "0.12.39", (None, None), (1080, 5))
        self.assertIsNone(result())
        self.assertEqual("verify-playback", result(player_clock_advanced=False))
        self.assertEqual("unexpected-episode", result(episode_season=1))
        self.assertEqual("catalogue-ambiguous", result(movie_confirmed=False, last_stage="catalogue-ambiguous"))
        self.assertNotIn("title", check.redacted({**report, "title": "private"}))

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

    def test_background_needs_no_scroll_but_does_need_playback_and_identity(self):
        direct = dict(stream_scan="background", background_lookup="ranked", direct_dispatched=True,
                      unique_ranked_stream_seen=True, active_window_seen=True, stream_click_accepted=False,
                      stream_click_attempted=False, stream_scrolls_attempted=0, stream_scrolls_accepted=0,
                      stream_page_changes=0)
        self.assertIsNone(self.result(**direct))
        self.assertEqual("verify-playback", self.result(**direct, playback_observed=False))
        self.assertEqual("confirm-episode", self.result(**direct, episode_confirmed=False))
        self.assertEqual("launch-player", self.result(**{**direct, "stream_scrolls_attempted": 1}))
        self.assertEqual("launch-player", self.result(**{**direct, "direct_dispatched": False}))
        self.assertNotIn("background_lookup", check.redacted({"background_lookup": "private"}))

    def test_independent_evidence_excludes_wrong_package_and_invalid_frames(self):
        layer = "SurfaceView[com.stremio.twod/.Player]#123"
        self.assertEqual([layer], check.player_layers("\n".join([
            layer, layer.replace("twod", "twod.other"), layer.replace("com.", "other.com."),
            layer + "'; command", "SurfaceView[unrelated/.Player]#9"])))
        self.assertEqual(100, check.latest_frame("16000\n1 100 2\n0 9223372036854775807 0\n0 0 0"))
        self.assertTrue(check.stremio_audio("u/pid:123/456 state:started", "123"))
        self.assertFalse(check.stremio_audio("u/pid:1234/456 state:started", "123"))
        self.assertFalse(check.stremio_audio("uid:123 state:paused", "123"))

    @mock.patch.object(check.time, "sleep")
    def test_independent_player_handles_delayed_start_without_mixing_audio_samples(self, _sleep):
        quest = check.Quest("adb", "quest")
        layer = "SurfaceView[com.stremio.twod/.Player]#123"
        def observe(enabled):
            calls = ["package:com.stremio.twod uid:123"]
            for i in range(12):
                calls.extend(["u/pid:123/456 state:started" if enabled(i) else "",
                              layer, f"0 {(i+1)*500000000} 0"])
            evidence = {}
            with mock.patch.object(quest, "call", side_effect=calls):
                ok = quest.independent_player(evidence)
            self.assertEqual({"audio_started": True, "video_timing_seen": True, "video_advanced": True}, evidence)
            return ok
        self.assertTrue(observe(lambda i: i >= 6))
        self.assertFalse(observe(lambda i: i % 2 == 0))

    def test_voice_job_requires_both_voice_events_on_the_same_successful_attempt(self):
        def observed(**fields):
            return check.check_result({**self.report, **fields}, "next-season", "0.12.13",
                                      (2, 1), (2160, 48), require_spoken=True)
        self.assertEqual("spoken-request-unverified", observed())
        self.assertEqual("spoken-request-unverified", observed(spoken_approval=True))
        self.assertEqual("spoken-approval-unverified", observed(spoken_request=True, spoken_approval=False))
        self.assertEqual("spoken-approval-unverified", observed(spoken_request=True, spoken_approval=1))
        self.assertEqual("verify-playback", observed(spoken_request=True, spoken_approval=True,
                                                     playback_observed=False))
        self.assertIsNone(observed(spoken_request=True, spoken_approval=True))

    def test_spoken_request_and_spoken_decision_are_separate(self):
        self.assertEqual({"spoken_request": True, "spoken_approval": False},
                         check.redacted({"spoken_request": True, "spoken_approval": False, "transcript": "private"}))
        self.assertEqual({}, check.redacted({"spoken_approval": "Approve", "spoken_request": 1}))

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
        self.assertTrue(check.stremio_session_playing(wrong_app + "\n" + session))
        self.assertFalse(check.stremio_session_playing(wrong_app + "\n" + buffering))
        self.assertFalse(check.stremio_session_playing(session.replace("active=true", "active=false")))
        self.assertFalse(check.stremio_session_playing(session + "\n" + session))

    def test_quest_named_states_with_adjacent_package_blocks(self):
        session = ("  package=com.stremio.twod\n  active=true\n"
                   "  state=PlaybackState {state=PLAYING(3), position=610, buffered position=981, speed=1.0, updated=1932}\n")
        other = session.replace("com.stremio.twod", "another.player")
        self.assertTrue(check.stremio_session_playing(other + session + other))
        for invalid in ("PAUSED(2)", "PAUSED(3)", "PLAYING(2)", "BUFFERING(6)", "ERROR(7)"):
            self.assertFalse(check.stremio_session_playing(session.replace("PLAYING(3)", invalid) + other))
        for invalid in (session.replace("position=610", "position=0"), session.replace("speed=1", "speed=0"),
                        session.split("state=")[0], session + session.split("state=", 1)[0],
                        session + "  state=unknown\n"):
            self.assertFalse(check.stremio_session_playing(invalid + other))

    @mock.patch.object(check.time, "sleep")
    def test_transient_hierarchy_retries_only_with_same_panel(self, _sleep):
        quest = check.Quest("adb", "quest")
        valid = '<hierarchy><node package="dev.quest.assistant"/></hierarchy>'
        with mock.patch.object(quest, "require_panel_focus", return_value="a"), \
                mock.patch.object(quest, "call", side_effect=["", valid]) as read:
            self.assertEqual(1, len(quest.panel_nodes()))
            self.assertEqual([c.args[:3] for c in read.call_args_list], [("exec-out", "uiautomator", "dump")] * 2)
        for frames, focus in (([""], ["a", "b"]), (["", valid], ["a", "a", "b"])):
            with mock.patch.object(quest, "require_panel_focus", side_effect=focus), \
                    mock.patch.object(quest, "call", side_effect=frames):
                with self.assertRaisesRegex(check.Blocked, "assistant-focus"):
                    quest.panel_nodes()
        with mock.patch.object(quest, "require_panel_focus", return_value="a"), \
                mock.patch.object(quest, "call", side_effect=["", ""]):
            with self.assertRaisesRegex(check.Blocked, "assistant-hierarchy"):
                quest.panel_nodes()

    @staticmethod
    def composer(text):
        row = ET.Element("node", {"enabled": "true", "content-desc": "Media actions ready"})
        field = ET.SubElement(row, "node", {**check.COMPOSER, "enabled": "true", "text": text})
        send = ET.SubElement(row, "node", {"enabled": "true", "clickable": "true", "text": "Send"})
        return row, field, send

    def test_media_ready_panel_needs_no_taps(self):
        quest = check.Quest("adb", "quest")
        start = ET.Element("node", {"enabled": "true", "clickable": "true", "text": "Start Rosie"})
        for hint in ("", "Message Rosie", "Message Work"):
            row, field, send = self.composer(hint)
            nodes = [start, row, field, send]
            with self.subTest(hint=hint), mock.patch.object(quest, "launch_panel"), \
                    mock.patch.object(quest, "panel_nodes", return_value=nodes), \
                    mock.patch.object(quest, "tap_control") as tap:
                self.assertIs(field, quest.ready_composer(nodes))
                quest.configure_media_session()
                tap.assert_not_called()

    @mock.patch.object(check.time, "sleep")
    def test_missing_media_marker_never_starts_voice_or_opens_permissions(self, _sleep):
        quest = check.Quest("adb", "quest")
        legacy = ET.Element("node", {"enabled": "true", "clickable": "true", "text": "Permissions"})
        for key in ("text", "content-desc"):
            start = ET.Element("node", {"enabled": "true", "clickable": "true", key: "Start Rosie"})
            row, field, send = self.composer("Message Rosie")
            row.set("content-desc", "")
            nodes = [start, legacy, row, field, send]
            with self.subTest(key=key), mock.patch.object(quest, "launch_panel"), \
                    mock.patch.object(quest, "panel_nodes", return_value=nodes), \
                    mock.patch.object(quest, "tap_control") as tap:
                with self.assertRaisesRegex(check.Blocked, "session-media-actions-not-enabled"):
                    quest.configure_media_session()
                tap.assert_not_called()

    @mock.patch.object(check.time, "sleep")
    def test_ready_marker_still_requires_empty_composer_and_send(self, _sleep):
        quest = check.Quest("adb", "quest")
        row, field, send = self.composer("private draft")
        with mock.patch.object(quest, "launch_panel"), \
                mock.patch.object(quest, "panel_nodes", return_value=[row, field, send]), \
                mock.patch.object(quest, "tap_control") as tap:
            with self.assertRaisesRegex(check.Blocked, "composer-has-draft"):
                quest.configure_media_session()
            field.set("text", "Message Work")
            field.set("showing-hint", "false")
            with self.assertRaisesRegex(check.Blocked, "composer-has-draft"):
                quest.configure_media_session()
            field.set("text", "")
            send.set("enabled", "false")
            with self.assertRaisesRegex(check.Blocked, "assistant-control-not-unique"):
                quest.configure_media_session()
            tap.assert_not_called()

    def test_legacy_panel_still_uses_permissions_dialog(self):
        quest = check.Quest("adb", "quest")
        _, field, send = self.composer("Message the selected avatar")
        button = {"enabled": "true", "clickable": "true"}
        permissions = ET.Element("node", {**button, "text": "Permissions"})
        panel = [permissions, field, send]
        title = ET.Element("node", {"resource-id": "android:id/alertTitle", "text": "Permissions"})
        submit = ET.Element("node", {**button, "resource-id": "android:id/button1", "text": "Continue"})
        checkboxes = [ET.Element("node", {**button, "class": "android.widget.CheckBox",
                                         "content-desc": label, "checked": "true"})
                      for label in ("Native tools", "Installed apps")]
        dialog = [title, *checkboxes, submit]
        with mock.patch.object(quest, "launch_panel"), \
                mock.patch.object(quest, "panel_nodes", side_effect=[panel] + [dialog] * 5 + [panel]), \
                mock.patch.object(quest, "tap_control") as tap:
            quest.configure_media_session()
            self.assertEqual(tap.call_args_list, [mock.call(permissions), mock.call(submit)])

    def test_named_approval_rejects_another_episode_in_the_same_dialog(self):
        quest = check.Quest("adb", "quest")
        expected = "Play Example season 1 episode 1 in Stremio?"
        suffix = " The action is limited to the selected app and its supported media controls."
        title = ET.Element("node", {"resource-id": "android:id/alertTitle", "text": "Approve media navigation?"})
        message = ET.Element("node", {"resource-id": "android:id/message", "enabled": "true",
                                      "text": expected.replace("episode 1", "episode 2") + suffix})
        button = ET.Element("node", {"resource-id": "android:id/button1", "enabled": "true",
                                     "clickable": "true", "text": "APPROVE"})
        with mock.patch.object(quest, "read_report", return_value={}), \
                mock.patch.object(quest, "panel_nodes", return_value=[title, message, button]), \
                mock.patch.object(quest, "tap_control") as tap:
            with self.assertRaisesRegex(check.Blocked, "unexpected-media-approval"):
                quest.approve_named_playback(expected, None)
            tap.assert_not_called()
            message.set("text", expected + suffix)
            self.assertTrue(quest.approve_named_playback(expected, None))
            tap.assert_called_once_with(button)

    def test_tap_checks_the_input_config_of_the_focused_window(self):
        quest = check.Quest("adb", "quest")
        button = ET.Element("node", {"bounds": "[4,6][16,20]"})
        component = "dev.quest.assistant/dev.quest.assistant.PanelActivity"
        displays = f"Display: mDisplayId=0\n  mCurrentFocus=Window{{a123 u0 {component}}}\n"
        hidden_background = f"  1: name='b456 {component}', id=3, displayId=0, inputConfig=NOT_VISIBLE, alpha=0\n"
        foreground = f"  0: name='a123 {component}', id=2, displayId=0, inputConfig=0, alpha=1\n"

        for failure, input_state in [
            ("assistant-panel-not-touchable", foreground.replace("inputConfig=0", "inputConfig=NOT_VISIBLE")),
            ("assistant-input-window-unavailable", hidden_background),
        ]:
            with self.subTest(failure=failure), mock.patch.object(quest, "call", side_effect=[displays, input_state]) as call:
                with self.assertRaisesRegex(check.Blocked, failure):
                    quest.tap_control(button)
                self.assertEqual(2, call.call_count)

        with mock.patch.object(quest, "call", side_effect=[displays, hidden_background + foreground, ""]) as call:
            quest.tap_control(button)
        self.assertEqual(("shell", "input", "-d", "0", "tap", "10", "13"), call.call_args.args)
