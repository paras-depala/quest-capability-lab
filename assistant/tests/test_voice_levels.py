import contextlib
import importlib.util
import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch


path = Path(__file__).parents[1] / "scripts" / "voice-levels.py"
spec = importlib.util.spec_from_file_location("voice_levels", path)
levels = importlib.util.module_from_spec(spec)
spec.loader.exec_module(levels)


def fixture(media=130, voice=350, mixed=220):
    lines = ["--------- beginning of main",
             "begin run=123 volume=12 max=15 source=7 echo=1 route=15 alternate=0"]
    for stage, rms in (("media", media), ("voice", voice), ("mixed", mixed)):
        for trial in range(1, 5):
            starts = int(rms >= 125)
            floors = " ".join(f"f{x}={int(rms >= x)}" for x in levels.FLOORS)
            decode = ("score=-1 silence=-1 match=0 control=0" if stage == "media"
                      else "score=45 silence=35 match=1 control=1")
            lines.append(f"sample run=123 stage={stage} trial={trial} peak20={rms + 200} "
                         f"sustained60={rms} p95={rms} minGate=125 maxGate=174 "
                         f"starts={starts} complete={starts} nonzero=175 clipped=0 {floors} {decode}")
    return lines + ["end run=123"]


class VoiceLevelsTest(unittest.TestCase):
    def test_interactive_report_is_local_and_excludes_run_identifiers(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "levels.html"
            with self.assertRaises(levels.InvalidRun):
                levels.report(fixture()[:-1], html_path=path)
            self.assertFalse(path.exists())
            levels.report(fixture(), 150, 55, path)
            html = path.read_text(encoding="utf-8")
            self.assertIn('"floor":150,"score":55', html)
            for key in ('"run"', '__MEASUREMENTS__', 'run=123', 'http://', 'https://'):
                self.assertNotIn(key, html)
            with self.assertRaises(FileExistsError):
                levels.report(fixture(), html_path=path)

    def test_floor_and_confidence_are_independent(self):
        lines = fixture()
        default = levels.report(lines)
        self.assertIn("floor 125, speech starts in media 4/4, voice 4/4, mixed 4/4", default)
        self.assertIn("media controls 0/4, voice matches 4/4, mixed matches 4/4", default)
        self.assertIn("Floor 150 separated", default)
        higher = levels.report(lines, 250, 46)
        self.assertIn("media 0/4, voice 4/4, mixed 0/4", higher)
        self.assertIn("voice matches 0/4, mixed matches 0/4", higher)
        self.assertIn("Floor 150 separated", higher)
        self.assertIn("Floor 125 separated", levels.report(fixture(media=110)))

    def test_only_valid_scores_and_expected_controls_count(self):
        lines = fixture()
        lines[2] = lines[2].replace("score=-1 silence=-1 match=0 control=0", "score=70 silence=3 match=0 control=1")
        lines[6] = lines[6].replace("silence=35", "silence=36")
        lines[7] = lines[7].replace("match=1", "match=0")
        lines[10] = lines[10].replace("silence=35", "silence=-1")
        lines[11] = lines[11].replace("score=45", "score=-1")
        self.assertIn("media controls 1/4, voice matches 2/4, mixed matches 2/4",
                      levels.report(lines, 150, 0))

    def test_no_recommendation_on_overlap_clipping_muted_or_empty(self):
        empty = fixture()
        empty[2] = ("sample run=123 stage=media trial=1 peak20=0 sustained60=0 p95=0 "
                    "minGate=125 maxGate=125 starts=0 complete=0 nonzero=0 clipped=0 "
                    + " ".join(f"f{x}=0" for x in levels.FLOORS) + " score=-1 silence=-1 match=0 control=0")
        good = "\n".join(fixture())
        for lines in (fixture(mixed=130), fixture(voice=90), empty,
                      good.replace("clipped=0", "clipped=1", 1).splitlines(),
                      good.replace("volume=12", "volume=0").splitlines()):
            self.assertNotIn("separated all", levels.report(lines))

    def test_incomplete_invalid_or_mixed_runs(self):
        lines = fixture()
        for invalid in ([], lines[:-1], lines[:-2] + lines[-1:], lines + lines,
                        lines[:3] + lines[2:], lines[:-1] + ["cancel run=123"],
                        lines[:-1] + ["end run=456"], lines[:-1] + ["end run=123 extra=1"]):
            with self.assertRaises(levels.InvalidRun):
                levels.report(invalid)
        for old, new in (("volume=12", "volume=20"), ("run=123", "run=45"),
                         ("stage=media", "stage=voice"), ("trial=1", "trial=2"),
                         ("p95=130", "p95=500"), ("nonzero=175", "nonzero=176"),
                         ("peak20=330", "peak20=2"), ("minGate=125", "minGate=0"),
                         ("f125=1", "f125=0"), ("f150=0", "f150=1"), ("f50=1", ""),
                         ("score=-1", "score=-1 score=80"), ("control=1", "control=0"),
                         ("score=45", "score=101"), ("silence=35", "silence=-2")):
            with self.subTest(old=old, new=new), self.assertRaises(levels.InvalidRun):
                levels.report("\n".join(lines).replace(old, new, 1).splitlines())

    def test_cli_stdin_file_and_unsupported_values(self):
        data = "\n\n".join("   " + line + "  " for line in fixture())
        expected = levels.report(fixture(), 200, 70) + "\n"
        with tempfile.TemporaryDirectory() as folder:
            file = Path(folder) / "raw.log"
            file.write_text(data, encoding="utf-16")
            for source in ("-", str(file)):
                with patch("sys.stdin", io.StringIO(data)), contextlib.redirect_stdout(io.StringIO()) as out:
                    self.assertEqual(levels.main([source, "--floor", "200", "--score", "70"]), 0)
                    self.assertEqual(out.getvalue(), expected)
        for args in (["--floor", "135"], ["--score", "-1"], ["--score", "102"], ["--score", "4.5"]):
            with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                levels.main(args)

    def test_invalid_log_does_not_disclose_lines_or_partial_results(self):
        lines = fixture()
        lines[-2] += " private-speech"
        with patch("sys.stdin", io.StringIO("\n".join(lines))), contextlib.redirect_stdout(io.StringIO()) as out, \
                contextlib.redirect_stderr(io.StringIO()) as err:
            self.assertEqual(levels.main([]), 1)
            self.assertFalse(out.getvalue())
            self.assertNotIn("private", err.getvalue())


if __name__ == "__main__":
    unittest.main()
