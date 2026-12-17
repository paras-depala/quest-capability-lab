import importlib.util
from pathlib import Path
import unittest


path = Path(__file__).parents[1] / "scripts" / "check-voice-latency.py"
spec = importlib.util.spec_from_file_location("voice_latency", path)
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)


class VoiceLatencyTest(unittest.TestCase):
    def test_retry_study_times_limits_and_thresholds_are_distinct(self):
        rows = [f"RETRY case={i} mode={mode} ms={100 + i} limit={'na' if mode == 'candidate' else 'false'} "
                f"match={str(i < 5).lower()} allowed={str(i < 5).lower()}"
                for mode in ("320", "448", "full", "candidate") for i in range(7)]
        data = "\n".join(rows)
        varied = data.replace("limit=false match=true allowed=true", "limit=true match=false allowed=false", 1)
        varied = varied.replace("match=true allowed=true", "match=false allowed=true", 1)
        varied = varied.replace("match=true allowed=true", "match=true allowed=false", 1)
        varied = varied.replace("match=false allowed=false\nRETRY case=6", "match=false allowed=true\nRETRY case=6", 1)
        result = check.retry_summary("private\n" + "\n".join(reversed(varied.splitlines())))
        self.assertNotIn("private", str(result))
        self.assertEqual(result["320"]["limited"], [0])
        self.assertEqual(result["320"]["missed"], [0, 1, 2])
        self.assertEqual(result["320"]["wrong_allowed"], [1])
        self.assertEqual(result["320"]["matched_allowed"], 2)
        self.assertEqual(result["320"]["false_positives"], [5])
        self.assertEqual(result["448"]["limited"], [])
        self.assertEqual(result["full"]["median_decode_ms"], 103)
        self.assertEqual(result["candidate"]["per_case_ms"], list(range(100, 107)))
        self.assertEqual(result["candidate"]["total_ms"], 721)
        self.assertIsNone(result["candidate"]["limited"])
        self.assertEqual(result["candidate"]["matched_allowed"], 5)
        for invalid in ("\n".join(rows[:-1]), data + "\n" + rows[0], data + "\nRETRY invalid",
                        data.replace("limit=na", "limit=false", 1), data.replace("case=6", "case=7", 1),
                        data.replace("limit=false", "limit=true", 1), data.replace("limit=false", "limit=na", 1),
                        data.replace("match=false", "match=true", 1), data.replace("ms=100", "ms=0", 1),
                        data.replace("allowed=true", "allowed=true transcript", 1)):
            with self.assertRaises(RuntimeError):
                check.retry_summary(invalid)

    def test_stremio_flow_distinguishes_matching_gate_and_negatives(self):
        rows = [f"FLOW mix={mix} case={i} ms=710 match=true allowed={str(i < 7).lower()} recovered=false"
                for mix in ("clean", "mixed") for i in range(11)]
        data = "\n".join(rows)
        changed = data.replace("match=true", "match=false", 1).replace("recovered=false", "recovered=true", 1)
        changed = changed.replace("allowed=false", "allowed=true", 1)
        report = check.flow_summary("private\n" + changed)
        self.assertEqual(report["clean"]["matched_allowed"], 6)
        self.assertEqual(report["clean"]["false_positives"], [7])
        self.assertTrue(report["clean"]["cases"]["0"]["recovered"])
        self.assertEqual(report["mixed"]["matched_allowed"], 7)
        self.assertEqual(report["mixed"]["false_positives"], [])
        self.assertNotIn("private", str(report))
        for invalid in ("\n".join(rows[1:]), data + "\n" + rows[0], data + "\nFLOW invalid",
                        data.replace("case=10", "case=11"), data.replace("ms=710", "ms=0", 1),
                        data.replace("recovered=false", "recovered=false transcript", 1)):
            with self.assertRaises(RuntimeError):
                check.flow_summary(invalid)

    def test_stremio_strict_synthetic_report(self):
        rows = [f"STREMIO mix={mix} case={i} mode={mode} ms=900 exact=true control=true"
                for mix in ("clean", "mixed") for mode in ("fast", "full", "beam")
                for i in range(4 if mode == "beam" else 6)]
        data = "\n".join(rows)
        report = check.stremio_summary("private\n" + data.replace("control=true", "control=false", 1))
        self.assertEqual(report["clean"]["fast"]["missed_control"], [0])
        self.assertEqual(report["clean"]["fast"]["exact"], 6)
        self.assertEqual(report["mixed"]["beam"]["control"], 4)
        self.assertEqual(report["mixed"]["full"]["median_decode_ms"], 900)
        self.assertNotIn("private", str(report))
        for invalid in ("\n".join(rows[1:]), data + "\n" + rows[0], data + "\nSTREMIO invalid",
                        data.replace("ms=900", "ms=0", 1), data.replace("exact=true", "exact=false", 1),
                        data.replace("case=3 mode=beam", "case=4 mode=beam", 1)):
            with self.assertRaises(RuntimeError):
                check.stremio_summary(invalid)

    def test_explicit_media_baseline(self):
        self.assertEqual("d3b11c2d26f600762c86fb327621802d26ce54bd439a603c66cef6421cfd74cc", check.baseline_digest(False, True))
        self.assertEqual(check.BASE, check.baseline_digest(False, False))
        self.assertEqual(check.PREVIOUS, check.baseline_digest(True, False))
        with self.assertRaises(ValueError):
            check.baseline_digest(True, True)

    def setUp(self):
        self.rows = [
            f"VOICE round={r} case={i} samples=40000 ms=1200 exact=true prompt=true control=true fallback=false"
            for r in (1, 2) for i in range(6)
        ]

    def test_reject_duplicate_missing_and_unmatched_audio(self):
        for rows in (self.rows[:-1], self.rows + self.rows[:1]):
            with self.assertRaises(RuntimeError):
                check.summary("\n".join(rows))
        old = check.summary("\n".join(self.rows))
        new = check.summary("\n".join(self.rows).replace("40000", "41000"))
        with self.assertRaises(RuntimeError):
            check.compare(old, new)

    def test_isolate_confidence_regressions(self):
        data = "\n".join(self.rows)
        old = check.summary(data)
        changed = check.summary(data.replace("control=true", "control=false", 1))
        result = check.compare(old, changed)
        self.assertEqual(result["lost_gates"], {"control": ["0"], "prompt": []})
        self.assertEqual(result["lost_exact_cases"], [])

    def test_report_speed_and_accuracy_separately(self):
        data = "\n".join(self.rows)
        old = check.summary(data)
        new = check.summary("do not publish\n" + data.replace("1200", "600").replace("exact=true", "exact=false", 1))
        result = check.compare(old, new)
        self.assertEqual(result["decode_speedup"], 2.0)
        self.assertEqual(result["candidate"]["exact"], 11)
        self.assertEqual(result["lost_exact_cases"], ["0"])
        self.assertNotIn("do not publish", str(result))
