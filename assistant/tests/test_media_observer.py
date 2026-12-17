import importlib.util
from pathlib import Path
import unittest


path = Path(__file__).parents[1] / "scripts" / "observe-media-check.py"
spec = importlib.util.spec_from_file_location("observer", path)
observer = importlib.util.module_from_spec(spec)
spec.loader.exec_module(observer)


class ObserverTest(unittest.TestCase):
    def test_padded_android_timestamp(self):
        prefix = "         1234567890.001 12345 12345 I QuestContinuous: "
        self.assertEqual([("1234567890.001", "check YOUTUBE step=1 running")],
                         list(observer.receipts(prefix + "check YOUTUBE step=1 running\n" + prefix + "personal")))

    def test_live_observer_only_emits_anonymous_operations(self):
        prefix = "      1234567890.010 123 123 I QuestContinuous: "
        ok = ["decoded=empty retry=true pass=LANGUAGE initial=conversation_score id=1 endpoint_ms=640 "
              "queue_ms=1 first_ms=632 fallback=false retry_ms=931 ready_ms=2204",
              "ignored media=false kind=control_score reason=LENGTH", "inference_wait_ms=413",
              "decode_limit pass=preview", "recovery_budget id=2", "ignored kind=track_scope", "ignored media=true kind=incidental",
              "player_ui=SET sheet=SUBS overlay=false hidden=false transport=false rows=2 sources=1 selection=0 scroll=false",
              "player_ui=ASK sheet=AUDIO overlay=false hidden=false transport=false rows=2 sources=0 selection=0 scroll=false",
              "player_layout children=10 anonymous=6 interactive=5 delay=true","mic_gap_ms=512","chat tools=true",
              "player_end=UNVERIFIED effects=1 ms=2250 reason=none retry=animation",
              "completed id=3 action_ms=2250 total_ms=3421 outcome=UNVERIFIED", "voice_off"]
        invalid = [ok[0] + " text=personal", "decoded=personal", "media=personal", "decode_limit pass=personal",
                   "ignored media=false kind=control_score reason=personal", "inference_wait_ms=15 text=private", "result=personal",
                   "player_end=MENU effects=1 ms=365 reason=personal retry=none", "ignored kind=personal", "voice_off secret", "check TRACKS step=1 running",
                   "player_layout children=10 anonymous=6 interactive=5 delay=true secret","chat tools=personal"]
        rows = [prefix + s for s in ok + invalid] + [prefix.replace("QuestContinuous", "Other") + "voice_off"]
        self.assertEqual(ok, [s for _, s in observer.live_receipts("\n".join(rows))])

    def test_microphone_diagnostics_emit_only_known_restrictions(self):
        prefix = "1234567890.011 123 456 I QuestContinuous: mic_blocked reason="
        expected = ["PERMISSION", "MUTED", "SILENCED", "UNAVAILABLE"]
        data = "\n".join(prefix + reason for reason in expected + ["personal", "MUTED text=private", "SILENCED_OTHER"])
        self.assertEqual(["mic_blocked reason=" + reason for reason in expected],
                         [msg for _, msg in observer.live_receipts(data)])
        self.assertEqual([], list(observer.receipts(data)))

    def test_speech_mute_events_are_closed_and_live_only(self):
        prefix = "1234567890.011 123 456 I QuestContinuous: "
        valid = ["speech_mute=" + state for state in
                 ("on", "unavailable", "skipped", "off", "override", "restore_failed")]
        invalid = ["speech_mute=", "speech_mute=ON", "speech_mute=failed", "speech_mute=on detail=private",
                   "speech_mute=offscreen", "speech_mute=restore_failed: private", "prefix speech_mute=on"]
        rows = [prefix + message for message in valid + invalid]
        rows.append(prefix.replace("QuestContinuous", "Other") + "speech_mute=on")
        data = "\n".join(rows)
        self.assertEqual(valid, [msg for _, msg in observer.live_receipts(data)])
        self.assertEqual([], list(observer.receipts(data)))

    def test_complete_ordered_receipts_required(self):
        for job, (app, count, _) in observer.JOBS.items():
            events = []
            for n in range(1, count + 1):
                player = app in ("PLAYER", "TRACKS", "FILM", "RESTORE", "ALTERNATE")
                events.append(f"check {app} step={n} running" + (" attempt=17 evidence=UNVERIFIED" if player else ""))
                self.assertEqual("WAIT", observer.progress(job, events)[0])
                if n == 2:
                    events.append("result=MATCHING_RESULTS" if job == "youtube" else "result=PLAYER_CONTROL")
                events.append(f"check {app} step={n} observed" + (
                    " attempt=17 evidence=" + observer.expected_proofs(app)[n-1] if player else ""))
            self.assertEqual(("PASS", count, "observed"), observer.progress(job, events))
            self.assertEqual("FAIL", observer.progress(job, events[1:])[0])
            if job == "youtube-flow":
                self.assertEqual("job-mismatch", observer.progress("youtube", events)[2])

    def test_player_receipt_not_recovery(self):
        events = ["check PLAYER step=1 running", "check PLAYER step=1 observed",
                  "check PLAYER step=2 running", "check PLAYER step=2 unverified"]
        self.assertEqual("attempt", observer.progress("stremio-player", events)[2])
        events = [e+" attempt=20 evidence="+("PLAYER_CONTROL" if "observed" in e else "UNVERIFIED") for e in events]
        self.assertEqual(("FAIL", 2, "unverified"), observer.progress("stremio-player", events))
        self.assertEqual("attempt", observer.progress("stremio-player", events[:1]+[events[1].replace("20","21")])[2])
        self.assertEqual("evidence", observer.progress("stremio-player", events[:1]+[events[1].replace("PLAYER_CONTROL","MENU")])[2])
        self.assertEqual("sequence", observer.progress("stremio", events)[2])
        self.assertFalse(observer.EVENT.fullmatch("check PLAYER step=15 running"))

    def test_short_picker_cannot_pass_or_mask_later_failures(self):
        events = []
        for n, proof in enumerate(observer.PLAYER_PROOFS, 1):
            events.append(f"check PLAYER step={n} running attempt=5 evidence=UNVERIFIED")
            state = "partial" if n == len(observer.PLAYER_PROOFS) else "observed"
            if n in (10, 11):
                state, proof = "limited", "BOUNDARY"
            events.append(f"check PLAYER step={n} {state} attempt=5 evidence={proof}")
        self.assertEqual(("FAIL", 10, "limited"), observer.progress("stremio-player", events))
        self.assertEqual("duplicate", observer.progress("stremio-player", events + events[-1:])[2])
        events[-1] = "check PLAYER step=14 unverified attempt=5 evidence=UNVERIFIED"
        self.assertEqual(("FAIL", 14, "unverified"), observer.progress("stremio-player", events))

    def test_transport_failure_skips_only_dependent_play(self):
        def event(n, state, proof="UNVERIFIED"):
            return f"check FILM step={n} {state} attempt=42 evidence={proof}"
        prefix = [event(1,"running"),event(1,"observed","PLAYER_CONTROL"),
                  event(2,"running"),event(2,"limited")]
        self.assertEqual("FAIL", observer.progress("stremio-film",prefix+[event(3,"running")])[0])
        ok = prefix+[event(3,"skipped"),event(4,"running")]
        self.assertEqual(("WAIT",4,"observing"),observer.progress("stremio-film",ok))
        self.assertEqual("FAIL",observer.progress("stremio-film",ok+[event(4,"skipped")])[0])
        self.assertEqual("FAIL",observer.progress("stremio-film",prefix+[event(3,"skipped","PAUSED")])[0])

    def test_unknown_original_prevents_a_restore_pass(self):
        for job, original in (("stremio-restore", 6), ("stremio-alternate", 7)):
            app, count, _ = observer.JOBS[job]
            events = []

            def receipt(step, state, proof):
                return f"check {app} step={step} {state} attempt=47 evidence={proof}"

            for n, proof in enumerate(observer.expected_proofs(app), 1):
                if original < n <= original + 3:
                    events.append(receipt(n, "skipped", "UNVERIFIED"))
                    continue
                events.append(receipt(n, "running", "UNVERIFIED"))
                if n == original:
                    events.append(receipt(n, "limited", "UNVERIFIED"))
                else:
                    events.append(receipt(n, "partial" if n == count else "observed", proof))
            self.assertEqual(("FAIL", original, "limited"), observer.progress(job, events))
            fake = [e.replace("skipped", "observed") for e in events]
            self.assertEqual("invalid-skip", observer.progress(job, fake)[2])
            self.assertEqual("evidence", observer.progress(job, events[:-1] + [
                receipt(count, "observed", "MENU")])[2])

    def test_episode_scroll_does_not_count_as_picker_motion(self):
        events = []
        for n, proof in enumerate(observer.expected_proofs("TRACKS"), 1):
            events.append(f"check TRACKS step={n} running attempt=99 evidence=UNVERIFIED")
            state = "partial" if n == 16 else "observed"
            if n in (10, 11):
                state, proof = "limited", "UNVERIFIED"
            events.append(f"check TRACKS step={n} {state} attempt=99 evidence={proof}")
        self.assertEqual(("FAIL", 10, "limited"), observer.progress("stremio-tracks", events))
        self.assertEqual("sequence", observer.progress("stremio-tracks", events[:-4]+events[-2:])[2])

    def test_no_raw_log_payload_returned(self):
        events = ["check YOUTUBE step=1 running", "personal", "check YOUTUBE step=1 unverified"]
        self.assertEqual(("FAIL", 1, "unverified"), observer.progress("youtube-flow", events))
