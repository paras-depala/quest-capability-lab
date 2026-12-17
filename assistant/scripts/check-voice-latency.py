"""Time only bundled, synthetic English speech on one USB Quest. No microphone or UI access."""

import argparse
import hashlib
import json
from pathlib import Path
import re
from statistics import median
import subprocess
import sys
import tempfile
import zipfile


WORK = "/data/local/tmp/quest-voice-bench-v34"
BASE = "3f3075fa3aa99012f98787e959b57cebc1aefd2e1efd393f6ed30ba7849fafa6"
MEDIA_BASE = "d3b11c2d26f600762c86fb327621802d26ce54bd439a603c66cef6421cfd74cc"
PREVIOUS = "b04c344eab992d94dbbe2e972cfe492ee04dd236b0f05084c666762dc444b051"
MODEL = "4baf70dd0d7c4247ba2b81fafd9c01005ac77c2f9ef064e00dcf195d0e2fdd2f"
ROW = re.compile(r"VOICE round=([12]) case=([0-5]) samples=(\d+) ms=(\d+) "
                 r"exact=(true|false) prompt=(true|false) control=(true|false) fallback=(true|false)")


def stremio_summary(output):
    row = re.compile(r"STREMIO mix=(clean|mixed) case=([0-5]) mode=(fast|full|beam) "
                     r"ms=([1-9][0-9]{0,4}) exact=(true|false) control=(true|false)")
    rows = {}
    for line in output.splitlines():
        if not line.strip().startswith("STREMIO"):
            continue
        match = row.fullmatch(line.strip())
        if not match:
            raise RuntimeError("invalid-stremio-measurement")
        mix, case, mode, ms, exact, control = match.groups()
        key = (mix, mode, int(case))
        if key in rows or (mode == "beam" and int(case) >= 4) or (exact == "false" and control == "true"):
            raise RuntimeError("invalid-stremio-measurement")
        rows[key] = (int(ms), exact == "true", control == "true")
    if len(rows) != 32:
        raise RuntimeError("incomplete-stremio-measurement")
    result = {}
    for mix in ("clean", "mixed"):
        result[mix] = {}
        for mode in ("fast", "full", "beam"):
            data = [rows[mix, mode, i] for i in range(4 if mode == "beam" else 6)]
            result[mix][mode] = dict(cases=len(data), median_decode_ms=median(r[0] for r in data),
                                     exact=sum(r[1] for r in data), control=sum(r[2] for r in data),
                                     missed_control=[i for i, r in enumerate(data) if not r[2]],
                                     missed_exact=[i for i, r in enumerate(data) if not r[1]])
    return result


def flow_summary(output):
    row = re.compile(r"FLOW mix=(clean|mixed) case=([0-9]|10) ms=([1-9][0-9]{0,4}) "
                     r"match=(true|false) allowed=(true|false) recovered=(true|false)")
    rows = {"clean": {}, "mixed": {}}
    for line in output.splitlines():
        if not line.strip().startswith("FLOW"):
            continue
        match = row.fullmatch(line.strip())
        if not match:
            raise RuntimeError("invalid-flow-measurement")
        mix, case, ms, exact, allowed, recovered = match.groups()
        if case in rows[mix]:
            raise RuntimeError("duplicate-flow-measurement")
        rows[mix][case] = dict(ms=int(ms), match=exact == "true", allowed=allowed == "true",
                               recovered=recovered == "true")
    result = {}
    for mix, cases in rows.items():
        if len(cases) != 11:
            raise RuntimeError("incomplete-flow-measurement")
        result[mix] = dict(cases=cases, count=len(cases),
                           matched_allowed=sum(r["match"] and r["allowed"] for i, r in cases.items() if int(i) < 7),
                           false_positives=sorted(int(i) for i, r in cases.items() if int(i) >= 7 and r["allowed"]))
    return result


def retry_summary(output):
    row = re.compile(r"RETRY case=([0-6]) mode=(320|448|full|candidate) ms=([1-9][0-9]{0,4}) "
                     r"limit=(true|false|na) match=(true|false) allowed=(true|false)")
    groups = {mode: {} for mode in ("320", "448", "full", "candidate")}
    for line in output.splitlines():
        if not line.strip().startswith("RETRY"):
            continue
        match = row.fullmatch(line.strip())
        if not match:
            raise RuntimeError("invalid-retry-measurement")
        case, mode, ms, limit, exact, allowed = match.groups()
        index = int(case)
        if (index in groups[mode] or (limit == "na") != (mode == "candidate")
                or (limit == "true" and "true" in (exact, allowed))
                or (index >= 5 and exact == "true")):
            raise RuntimeError("inconsistent-retry-measurement")
        groups[mode][index] = (int(ms), limit == "true", exact == "true", allowed == "true")
    result = {}
    for mode, cases in groups.items():
        if len(cases) != 7:
            raise RuntimeError("incomplete-retry-measurement")
        times = [cases[i][0] for i in range(7)]
        result[mode] = dict(per_case_ms=times, median_decode_ms=median(times), total_ms=sum(times),
                            limited=None if mode == "candidate" else [i for i in range(7) if cases[i][1]],
                            matched_allowed=sum(cases[i][2] and cases[i][3] for i in range(5)),
                            missed=[i for i in range(5) if not (cases[i][2] and cases[i][3])],
                            wrong_allowed=[i for i in range(5) if cases[i][3] and not cases[i][2]],
                            false_positives=[i for i in (5, 6) if cases[i][3]])
    return result


def summary(output):
    rows = {}
    for line in output.splitlines():
        match = ROW.fullmatch(line.strip())
        if not match:
            continue
        run, case, samples, elapsed, exact, prompt, control, retry = match.groups()
        key = (run, case)
        if key in rows or not 32000 <= int(samples) <= 480000 or int(elapsed) <= 0:
            raise RuntimeError("invalid-measurement")
        rows[key] = (int(samples), int(elapsed), exact == "true", prompt == "true",
                     control == "true", retry == "true")
    if len(rows) != 12:
        raise RuntimeError("incomplete-measurement")
    return rows


def compare(baseline, candidate):
    if any(baseline[k][0] != candidate[k][0] for k in baseline):
        raise RuntimeError("different-clips")
    def results(data):
        return dict(median_decode_ms=median(row[1] for row in data.values()),
                    exact=sum(row[2] for row in data.values()),
                    prompt=sum(row[3] for row in data.values()),
                    control=sum(row[4] for row in data.values()),
                    fallback=sum(row[5] for row in data.values()),
                    per_case_ms=[median(data[r, str(i)][1] for r in ("1", "2")) for i in range(6)])
    old, new = results(baseline), results(candidate)
    regressions = sorted({case for run, case in baseline
                          if baseline[run, case][2] and not candidate[run, case][2]})
    lost_gates = {key: sorted({case for run, case in baseline
                                if baseline[run, case][column] and not candidate[run, case][column]})
                  for column, key in ((3, "prompt"), (4, "control"))}
    return dict(baseline=old, candidate=new, lost_exact_cases=regressions, lost_gates=lost_gates,
                decode_speedup=round(old["median_decode_ms"] / new["median_decode_ms"], 2))


def baseline_digest(previous, media):
    if previous and media:
        raise ValueError("choose-one-baseline")
    return MEDIA_BASE if media else PREVIOUS if previous else BASE


def main():
    p = argparse.ArgumentParser(description=__doc__)
    versions = p.add_mutually_exclusive_group()
    versions.add_argument("--stremio", action="store_true", help="Candidate-only synthetic player commands, clean and mixed.")
    versions.add_argument("--stremio-flow", action="store_true", help="Candidate-only fixed command and rejection probes.")
    versions.add_argument("--retry-study", action="store_true",
                          help="Compare 320, 448, full and candidate paths on seven fixed 3.5 s synthetic clips.")
    versions.add_argument("--media-base", action="store_true", help="Compare v0.12.60 with the candidate using each APK's driver.")
    versions.add_argument("--previous", action="store_true", help="Compare the v0.12.41 fast path against the new build using each APK's own driver.")
    p.add_argument("--profile", action="store_true", help="Measure fixed context windows on v0.12.35+.")
    p.add_argument("--adb", required=True)
    p.add_argument("--serial", required=True)
    p.add_argument("--baseline", type=Path)
    p.add_argument("--candidate", type=Path, required=True)
    p.add_argument("--apk-sha256", required=True, help="Verified candidate CI SHA-256")
    a = p.parse_args()
    candidate_only = a.stremio or a.stremio_flow or a.retry_study
    if candidate_only and (a.profile or a.baseline is not None):
        p.error("Candidate-only probes cannot use --profile or --baseline.")
    if not candidate_only and a.baseline is None:
        p.error("--baseline is required outside candidate-only probes.")
    if not re.fullmatch(r"[A-Za-z0-9._-]+", a.serial):
        p.error("Use a USB serial.")

    def call(*args, stage, timeout=45):
        result = subprocess.run([a.adb, "-s", a.serial, *args], capture_output=True,
                                timeout=timeout, encoding="utf-8", errors="replace")
        if result.returncode:
            markers = [s for s in ("UnsatisfiedLinkError", "ClassNotFoundException", "Permission denied",
                                    "IllegalStateException", "SIGABRT", "SIGILL", "SecurityException")
                       if s in result.stderr + result.stdout]
            raise RuntimeError(stage + " " + " ".join(markers))
        return result.stdout

    def shell(*args, stage="setup", timeout=45):
        return call("shell", *args, stage=stage, timeout=timeout)

    if shell("getprop", "ro.product.model").strip() != "Quest 3":
        raise RuntimeError("quest-required")
    digest_before = baseline_digest(a.previous, a.media_base)
    own_driver = a.previous or a.media_base
    apks = [(a.candidate, a.apk_sha256.lower())]
    if not candidate_only:
        apks.append((a.baseline, digest_before))
    for apk, digest in apks:
        if hashlib.sha256(apk.read_bytes()).hexdigest() != digest:
            raise RuntimeError("candidate-mismatch")

    with tempfile.TemporaryDirectory() as host:
        files = {}
        def asset(apk, key, name):
            with zipfile.ZipFile(apk) as z:
                path = Path(host) / name
                path.write_bytes(z.read(key))
                files[name] = path
        asset(a.candidate, "assets/quiet-speech/model.bin", "model.bin")
        if hashlib.sha256(files["model.bin"].read_bytes()).hexdigest() != MODEL:
            raise RuntimeError("model-mismatch")
        asset(a.candidate, "lib/arm64-v8a/libquestvoice.so", "libquestvoice.so")
        if not candidate_only:
            asset(a.baseline, "lib/arm64-v8a/libquestquiet.so", "old.so")
        asset(a.candidate, "lib/arm64-v8a/libquestquiet.so", "new.so")
        files["driver.apk"] = a.candidate
        if own_driver:
            files["previous.apk"] = a.baseline
        # A pre-existing directory never belongs to this invocation.
        shell("mkdir", "-m", "700", WORK, stage="create-exclusive-test-directory")
        placed = []
        try:
            def put(name, target):
                dest = WORK + "/" + target
                placed.append(dest)
                call("push", str(files[name]), dest, stage="transfer-fixture")
                shell("chmod", "444", dest)
                if shell("sha256sum", dest).split()[0] != hashlib.sha256(files[name].read_bytes()).hexdigest():
                    raise RuntimeError("transfer-hash")
            for name in ("model.bin", "libquestvoice.so", "driver.apk"):
                put(name, name)
            if own_driver:
                put("previous.apk", "previous.apk")
            def measure(mode, library, driver="driver.apk"):
                put(library, "libquestquiet.so")
                output = shell("CLASSPATH=" + WORK + "/" + driver, "app_process",
                               "-Djava.library.path=" + WORK, "/system/bin",
                               "dev.quest.assistant.SpeechTiming", mode, stage="measure-" + mode, timeout=240)
                if mode == "retry-study":
                    samples = retry_summary(output)
                elif mode == "stremio-flow":
                    samples = flow_summary(output)
                elif mode == "stremio":
                    samples = stremio_summary(output)
                elif mode == "profile":
                    samples = [line.strip() for line in output.splitlines() if re.fullmatch(
                        r"PROFILE case=[0-5] ctx=\d+ ms=\d+ exact=(true|false) control=(true|false)", line.strip())]
                    if len(samples) < 6:
                        raise RuntimeError("profile-incomplete")
                else:
                    samples = summary(output)
                shell("rm", placed[-1], stage="remove-test-library")
                placed.pop()
                return samples
            if candidate_only:
                mode = "retry-study" if a.retry_study else "stremio-flow" if a.stremio_flow else "stremio"
                print(json.dumps(measure(mode, "new.so")))
                return
            if a.profile:
                profile = measure("profile", "new.so")
                for case in range(6):
                    entries = [line.split() for line in profile if "case=" + str(case) + " " in line]
                    if not entries:
                        raise RuntimeError("missing-profile-case")
                    print("case", case, "window:ms/exact/control", " ".join(
                        r[2][4:] + ":" + r[3][3:] + "/" + r[4][6] + "/" + r[5][8] for r in entries))
                return
            baseline = (measure("candidate", "old.so", "previous.apk") if own_driver else measure("baseline", "old.so"))
            print('Baseline complete', file=sys.stderr, flush=True)
            candidate = measure("candidate", "new.so")
            print(json.dumps(compare(baseline, candidate)))
        finally:
            for dest in placed:
                shell("rm", "-f", dest, stage="remove-test-file")
            shell("rmdir", WORK, stage="remove-test-directory")


if __name__ == "__main__":
    try:
        main()
    except RuntimeError as e:
        raise SystemExit(str(e)) from None
    except (subprocess.TimeoutExpired, OSError, zipfile.BadZipFile):
        raise SystemExit("voice-test-host-or-device-error") from None
