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
    "stremio-alternate": ("ALTERNATE", 12, "Check alternate subtitles"),
    "stremio-restore": ("RESTORE", 11, "Check subtitle restore"),
    "stremio-film": ("FILM", 14, "Check movie menus"),
    "stremio-tracks": ("TRACKS", 16, "Check Overlord menus"),
    "stremio": ("STREMIO", 3, "Check stream recovery"),
}
PLAYER_PROOFS = ("PLAYER_CONTROL", "PAUSED", "RESUMED", "MENU", "MENU", "OPTIONS", "MENU",
                 "MENU", "OPTIONS", "MOVED", "MOVED", "MENU", "MENU", "MENU")
RESTORE_PROOFS = ("PLAYER_CONTROL", "MENU", "OPTIONS", "MOVED", "MOVED", "OPTIONS",
                  "TRACK", "TRACK", "TRACK", "MENU", "MENU")
def expected_proofs(app):
    if app == "TRACKS":
        return PLAYER_PROOFS + ("MOVED", "MOVED")
    if app == "ALTERNATE":
        return ("PLAYER_CONTROL",) + RESTORE_PROOFS
    return RESTORE_PROOFS if app == "RESTORE" else PLAYER_PROOFS


EVENT = re.compile(r"check (?=TRACKS |[A-Z]+ step=(?:[1-9]|1[0-4]) )"
                   r"(YOUTUBE|STREMIO|CONTEXT|PLAYER|TRACKS|FILM|RESTORE|ALTERNATE) step=([1-9]|1[0-6]) "
                   r"(running|observed|stopped|expired|changed|unverified|unavailable|no_background|lost_focus|unrecognized|limited|skipped|partial)"
                   r"(?: attempt=([0-9]{1,19}) evidence=(UNVERIFIED|STOPPED|INTERRUPTED|PLAYER_CONTROL|"
                   r"PAUSED|RESUMED|MENU|OPTIONS|MOVED|BOUNDARY|TRACK))?")


def progress(job, messages):
    app, count, _ = JOBS[job]
    step, running = 1, False
    second_result = attempt = limited = None
    complete = False
    resume_at = 0
    proofs = expected_proofs(app)
    for message in messages:
        match = EVENT.fullmatch(message)
        if not match:
            if running and step == 2 and message in ("result=MATCHING_RESULTS", "result=PLAYER_CONTROL"):
                second_result = message
            continue
        name, n, state, token, proof = match.groups()
        if complete:
            return "FAIL", step, "duplicate"
        if resume_at > step:
            if (name != app or int(n) != step or token != attempt or state != "skipped" or
                    proof not in ("UNVERIFIED", "BOUNDARY")):
                return "FAIL", step, "invalid-skip"
            step += 1
            continue
        if name != app or int(n) != step or state == "skipped" or running == (state == "running"):
            return "FAIL", step, "sequence"
        if app in ("PLAYER", "TRACKS", "FILM", "RESTORE", "ALTERNATE"):
            attempt = attempt or token
            if not token or attempt != token:
                return "FAIL", step, "attempt"
            if state == "running" and proof != "UNVERIFIED":
                return "FAIL", step, "stale"
            if state == "limited":
                allowed = {"ALTERNATE": (5, 6, 7), "RESTORE": (4, 5, 6)}.get(app, (2, 3, 5, 6, 8, 9, 10, 11))
                if step not in allowed or proof not in ("UNVERIFIED", "BOUNDARY"):
                    return "FAIL", step, "invalid-limit"
                skips = {"ALTERNATE": {7: 11}, "RESTORE": {6: 10}}.get(app, {2: 4, 5: 8, 8: 13})
                resume_at = skips.get(step, 0)
                limited = limited or step
                step, running = step + 1, False
                continue
            if state in ("observed", "partial") and (proof != proofs[step-1] or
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
