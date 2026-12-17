"""Analyse one redacted QuestLevels run from raw logcat, without accessing the device."""
import argparse
import io
import json
import re
import sys
from pathlib import Path


FLOORS = (50, 75, 100, 125, 150, 175, 200, 250, 300, 400, 500, 650, 800,
          1000, 1250, 1500, 2000, 2500, 3000)
STAGES = ("media", "voice", "mixed")
TRIALS = [(stage, i) for stage in STAGES for i in range(1, 5)]
SAMPLE = {"run", "stage", "trial", "peak20", "sustained60", "p95", "minGate",
          "maxGate", "starts", "complete", "nonzero", "clipped", "score",
          "silence", "match", "control"} | {f"f{x}" for x in FLOORS}


class InvalidRun(Exception):
    """Only fixed diagnostic messages. Never echo input or a path."""


def event(line):
    parts = line.split()
    values = {}
    for part in parts[1:]:
        key, _, value = part.partition("=")
        if key in values or not key:
            raise InvalidRun("Invalid or duplicate field.")
        if key == "stage" and value in STAGES:
            values[key] = value
        elif re.fullmatch(r"-?[0-9]{1,19}", value):
            values[key] = int(value)
        else:
            raise InvalidRun("Invalid field value.")
    return parts[0], values


def validate(row):
    if set(row) != SAMPLE:
        raise InvalidRun("Missing or unexpected trial data.")
    if not (0 <= row["sustained60"] <= row["peak20"] <= 32768
            and 0 <= row["p95"] <= row["peak20"]
            and row["minGate"] == 125 <= row["maxGate"] <= 2250
            and 0 <= row["complete"] <= row["starts"] == row["f125"]
            and 0 <= row["nonzero"] <= 175
            and 0 <= row["clipped"] <= 320 * row["nonzero"]
            and (row["nonzero"] or row["peak20"] == 0)
            and -1 <= row["score"] <= 100 and -1 <= row["silence"] <= 100
            and 0 <= row["match"] <= row["control"] <= 1):
        raise InvalidRun("Inconsistent trial measurements.")
    # Each onset needs three consecutive frames and at least 32 quiet frames
    # before the next. The adaptive gate can only raise the requested floor.
    for floor in FLOORS:
        count = row[f"f{floor}"]
        if (not 0 <= count <= min(5, row["nonzero"] // 3)
                or (count and row["sustained60"] < floor)):
            raise InvalidRun("Inconsistent speech starts.")


def read_run(lines):
    start = None
    rows = []
    ended = False
    for raw in lines:
        line = raw.lstrip("\ufeff").strip()
        if not line or re.fullmatch(r"-+ (?:beginning of|switch to) [a-z_]+", line):
            continue
        if ended or len(line) > 2048:
            raise InvalidRun("Supply exactly one complete run.")
        kind, data = event(line)
        if start is None:
            if (kind != "begin" or not {"run", "volume", "max"} <= data.keys()
                    or data.keys() - {"run", "volume", "max", "source", "echo", "route", "alternate"}
                    or not 0 < data["run"] <= 2**63 - 1
                    or not 0 <= data["volume"] <= data["max"] <= 10000 or not data["max"]):
                raise InvalidRun("Missing or invalid beginning of test.")
            start = data
        elif data.get("run") != start["run"]:
            raise InvalidRun("Mixed or missing run identifiers.")
        elif kind == "cancel":
            raise InvalidRun("Test cancelled.")
        elif kind == "end" and set(data) == {"run"} and len(rows) == len(TRIALS):
            ended = True
        elif kind == "sample" and len(rows) < len(TRIALS):
            validate(data)
            if (data["stage"], data["trial"]) != TRIALS[len(rows)]:
                raise InvalidRun("Missing, duplicated or out-of-order trial.")
            rows.append(data)
        else:
            raise InvalidRun("Incomplete or unexpected test event.")
    if not ended:
        raise InvalidRun("Incomplete test. Expected all 12 trials and an end event.")
    return start["volume"], start["max"], rows


def report(lines, floor=125, score=45, html_path=None):
    volume, maximum, rows = read_run(lines)
    if floor not in FLOORS or not 0 <= score <= 100:
        raise InvalidRun("Unsupported floor or score.")

    def percent(value):
        return f"{value}%" if value >= 0 else "-"

    out = [
        f"Media volume {volume}/{maximum}. Each trial lasts 3.5 seconds.",
        "Mic levels in RMS units. Peak and sustained levels cover 20 ms and 60 ms.",
        f"Trial      Peak   60ms    P95   Live gate  Start/End  @{floor:<4}  Score  Silence  Parsed",
    ]
    for row in rows:
        name = f"{row['stage']} {row['trial']}"
        gate = f"{row['minGate']}-{row['maxGate']}"
        counts = f"{row['starts']}/{row['complete']}"
        parsed = "match" if row["match"] else "control" if row["control"] else "-"
        out.append(f"{name:<8} {row['peak20']:>6} {row['sustained60']:>6} {row['p95']:>6}"
                   f"  {gate:>10}  {counts:>9}  {row[f'f{floor}']:>5}  {percent(row['score']):>5}"
                   f"  {percent(row['silence']):>7}  {parsed}")

    def hits(candidate):
        return [sum(row[f"f{candidate}"] > 0 for row in rows if row["stage"] == stage)
                for stage in STAGES]

    def passes(row):
        return row["score"] >= score and 0 <= row["silence"] <= 35

    media = rows[:4]
    starts = hits(floor)
    picked = [sum(passes(row) and row["control" if stage == "media" else "match"]
                  for row in rows if row["stage"] == stage) for stage in STAGES]
    out.extend([
        "",
        f"Media alone peaked at {max(r['peak20'] for r in media)} RMS for 20 ms and "
        f"sustained {max(r['sustained60'] for r in media)} RMS for 60 ms.",
        f"At floor {floor}, speech starts in media {starts[0]}/4, voice {starts[1]}/4, mixed {starts[2]}/4.",
        f"With score >= {score}% and silence <= 35%, media controls {picked[0]}/4, "
        f"voice matches {picked[1]}/4, mixed matches {picked[2]}/4.",
        "P95 is the 95th percentile. Start/End counts trials' onsets and completions at floor 125.",
        "The @ column simulates starts only. Scores screen the original decodes separately.",
        "A dash means unavailable or no control. A match means the expected command was parsed.",
        "These estimates cannot predict live actions. No settings changed.",
    ])
    candidates = [x for x in FLOORS if hits(x) == [0, 4, 4]]
    if not volume or any(not row["nonzero"] or row["clipped"] for row in rows):
        out.append("No floor recommendation. Check for muted playback, empty mic input or clipping.")
    elif candidates:
        best = min(candidates, key=lambda x: abs(x - 125))
        out.append(f"Floor {best} separated all 12 trials by speech onset and is closest to 125. Validate on fresh speech.")
    else:
        out.append("No tested floor separated media from every voice and mixed trial.")
    if html_path is not None:
        # Whitelisted numeric samples only. No run ID, paths, raw input or device details.
        table = [{k: row[k] for k in sorted(SAMPLE - {"run", "stage"})} for row in rows]
        data = dict(volume=volume, max=maximum, rows=table, floors=FLOORS, floor=floor, score=score)
        template = Path(__file__).with_suffix(".html").read_text(encoding="utf-8")
        with Path(html_path).open("x", encoding="utf-8") as file:
            file.write(template.replace("__MEASUREMENTS__", json.dumps(data, separators=(",", ":"))))
    return "\n".join(out)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("path", nargs="?", default="-", help="Raw QuestLevels log, or - for stdin")
    parser.add_argument("--floor", type=int, choices=FLOORS, default=125, help="Minimum RMS (default 125)")
    parser.add_argument("--score", type=int, choices=range(101), metavar="0..100", default=45,
                        help="Recognition score in percent (default 45)")
    parser.add_argument('--html', type=Path, help='Create a new offline comparison report')
    args = parser.parse_args(argv)
    try:
        if args.path == "-":
            result = report(sys.stdin, args.floor, args.score, args.html)
        else:
            with Path(args.path).open("rb") as raw:
                # Windows PowerShell can redirect command output as UTF-16.
                encoding = "utf-16" if raw.peek(2)[:2] in (b"\xff\xfe", b"\xfe\xff") else "utf-8-sig"
                with io.TextIOWrapper(raw, encoding) as text:
                    result = report(text, args.floor, args.score, args.html)
    except InvalidRun as exc:
        print(f"No result. {exc}", file=sys.stderr)
        return 1
    except FileExistsError:
        print("No result. Use a new output filename.", file=sys.stderr)
        return 1
    except (OSError, UnicodeError):
        print("No result. Cannot read the test data or create the report.", file=sys.stderr)
        return 1
    print(result)
    return 0


if __name__ == "__main__":
    sys.exit(main())
