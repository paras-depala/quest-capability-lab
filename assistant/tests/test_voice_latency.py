import importlib.util
from pathlib import Path
import unittest


path = Path(__file__).parents[1] / "scripts" / "check-voice-latency.py"
spec = importlib.util.spec_from_file_location("voice_latency", path)
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)


class VoiceLatencyTest(unittest.TestCase):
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
