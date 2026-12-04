import importlib.util
from pathlib import Path
import unittest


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

    def test_accepted_click_cannot_prove_scroll_or_playback(self):
        self.assertEqual("compare-all-streams", self.result(stream_page_changes=0))
        self.assertEqual("compare-all-streams", self.result(stream_scan="visible-only"))
        self.assertEqual("select-stream", self.result(stream_click_accepted=False))
        self.assertEqual("verify-playback", self.result(playback_observed=False))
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
        self.assertTrue(check.stremio_session_playing(wrong_app + "\n" + session))
        self.assertFalse(check.stremio_session_playing(wrong_app + "\n" + buffering))
        self.assertFalse(check.stremio_session_playing(session.replace("active=true", "active=false")))
        self.assertFalse(check.stremio_session_playing(session + "\n" + session))
