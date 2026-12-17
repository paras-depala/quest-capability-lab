"""Read-only USB observer. Start this first, then run the named job in Checks."""
import argparse
import importlib.util
import json
from pathlib import Path
import re
import time

spec = importlib.util.spec_from_file_location("device_check", Path(__file__).with_name("check-stremio-on-quest.py"))
device = importlib.util.module_from_spec(spec)
spec.loader.exec_module(device)

JOBS = {
    "context": ("CONTEXT", 7, "Check title and ChatGPT pause"),
    "youtube-flow": ("YOUTUBE", 9, "Check YouTube while playing"),
    "youtube": ("YOUTUBE", 6, "Check YouTube follow-ups"),
    "stremio-player": ("PLAYER", 14, "Check Stremio player"),
    "stremio-film": ("FILM", 14, "Check movie menus"),
    "stremio-tracks": ("TRACKS", 14, "Check Overlord menus"),
    "stremio": ("STREMIO", 3, "Check stream recovery"),
}
PLAYER_PROOFS = ("PLAYER_CONTROL", "PAUSED", "RESUMED", "MENU", "MENU", "OPTIONS", "MENU",
                 "MENU", "OPTIONS", "MOVED", "MOVED", "MENU", "MENU", "MENU")
EVENT = re.compile(r"check (YOUTUBE|STREMIO|CONTEXT|PLAYER|TRACKS|FILM) step=([1-9]|1[0-4]) "
                   r"(running|observed|stopped|expired|changed|unverified|unavailable|no_background|lost_focus|unrecognized|limited|partial)"
                   r"(?: attempt=([0-9]{1,19}) evidence=(UNVERIFIED|STOPPED|INTERRUPTED|PLAYER_CONTROL|"
                   r"PAUSED|RESUMED|MENU|OPTIONS|MOVED|BOUNDARY))?")


def progress(job, messages):
    app, count, _ = JOBS[job]
    step, running = 1, False
    second_result = attempt = limited = None
    complete = False
    for message in messages:
        match = EVENT.fullmatch(message)
        if not match:
            if running and step == 2 and message in ("result=MATCHING_RESULTS", "result=PLAYER_CONTROL"):
                second_result = message
            continue
        name, n, state, token, proof = match.groups()
        if complete:
            return "FAIL", step, "duplicate"
        if name != app or int(n) != step or running == (state == "running"):
            return "FAIL", step, "sequence"
        if app in ("PLAYER", "TRACKS", "FILM"):
            attempt = attempt or token
            if not token or attempt != token:
                return "FAIL", step, "attempt"
            if state == "running" and proof != "UNVERIFIED":
                return "FAIL", step, "stale"
            if state == "limited":
                if step not in (6, 9, 10, 11) or proof not in ("UNVERIFIED", "BOUNDARY"):
                    return "FAIL", step, "invalid-limit"
                limited = limited or step
                step, running = step + 1, False
                continue
            if state in ("observed", "partial") and (proof != PLAYER_PROOFS[step-1] or
                    (state == "partial") != (limited is not None and step == count)):
                return "FAIL", step, "evidence"
        elif token or state in ("partial", "limited"):
            return "FAIL", step, "sequence"
        if state == "running":
            running = True
        elif state not in ("observed", "partial"):
            return "FAIL", step, state
        elif step == 2 and app == "YOUTUBE" and second_result != (
                "result=PLAYER_CONTROL" if job == "youtube-flow" else "result=MATCHING_RESULTS"):
            return "FAIL", step, "job-mismatch"
        elif step == count:
            complete = True
        else:
            step += 1
            running = False
    if complete:
        return ("FAIL", limited, "limited") if limited else ("PASS", step, "observed")
    return "WAIT", step, "observing" if running else "waiting"


def receipts(data):
    for line in data.splitlines():
        stamp, _, payload = line.lstrip().partition(" ")
        message = payload.partition(": ")[2].strip()
        if re.fullmatch(r"[0-9]+\.[0-9]+", stamp) and (EVENT.fullmatch(message) or message in (
                "result=MATCHING_RESULTS", "result=PLAYER_CONTROL")):
            yield stamp, message


def observe(args):
    q = device.Quest(args.adb, args.serial)
    q.verify_candidate(args.version, args.sha256)

    def owner():
        value = q.call("shell", "pidof", device.ASSISTANT, stage="assistant-process").strip()
        if not value.isdecimal():
            raise device.Blocked("assistant-process")
        return value

    pid = owner()

    def read():
        data = q.call("shell", "logcat", "-d", "-v", "epoch", "--pid=" + pid,
                      "-s", "QuestContinuous:I", stage="check-events")
        yield from receipts(data)

    seen = set(read())
    print("Ready for " + JOBS[args.job][2], flush=True)
    start = time.monotonic()
    events = []
    last = None
    while time.monotonic() - start < 540:
        if owner() != pid:
            raise device.Blocked("assistant-restarted")
        for row in read():
            if row not in seen:
                if events or EVENT.fullmatch(row[1]):
                    events.append(row[1])
                seen.add(row)
        result, step, stage = progress(args.job, events)
        if result != "WAIT":
            q.verify_candidate(args.version, args.sha256)
            if owner() != pid:
                raise device.Blocked("assistant-restarted")
        if last != (step, stage):
            print(json.dumps(dict(job=args.job, synthetic=True, result=result, step=step,
                                  stage=stage, elapsed_s=round(time.monotonic() - start, 1))), flush=True)
            last = step, stage
        if result != "WAIT":
            return int(result != "PASS")
        if not events and time.monotonic() - start > 60:
            raise device.Blocked("job-not-started")
        time.sleep(1)
    raise device.Blocked("check-timeout")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--job", required=True, choices=JOBS)
    for field in ("adb", "serial", "version", "sha256"):
        parser.add_argument("--" + field, required=True)
    try:
        raise SystemExit(observe(parser.parse_args()))
    except device.Blocked as error:
        print(json.dumps(dict(result="FAIL", stage=str(error))))
        raise SystemExit(1)
