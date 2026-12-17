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

    def test_complete_ordered_receipts_required(self):
        for job, (app, count, _) in observer.JOBS.items():
            events = []
            for n in range(1, count + 1):
                player = app in ("PLAYER", "TRACKS", "FILM", "RESTORE")
                events.append(f"check {app} step={n} running" + (" attempt=17 evidence=UNVERIFIED" if player else ""))
                self.assertEqual("WAIT", observer.progress(job, events)[0])
                if n == 2:
                    events.append("result=MATCHING_RESULTS" if job == "youtube" else "result=PLAYER_CONTROL")
                events.append(f"check {app} step={n} observed" + (
                    " attempt=17 evidence=" + (observer.RESTORE_PROOFS if app=="RESTORE" else observer.PLAYER_PROOFS)[n-1] if player else ""))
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

    def test_no_raw_log_payload_returned(self):
        events = ["check YOUTUBE step=1 running", "personal", "check YOUTUBE step=1 unverified"]
        self.assertEqual(("FAIL", 1, "unverified"), observer.progress("youtube-flow", events))
