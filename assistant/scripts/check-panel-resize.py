"""Exercise the production resize planner on one idle Stremio 2D panel over local USB."""
import argparse
import base64
import importlib.util
import json
import os
from pathlib import Path
import re
import signal
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
JOB = "stremio-panel-resize"
RESIZE = re.compile(r"cmd volumetric_window set size ([a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}) ([1-9]\d{2,3}) ([1-9]\d{2,3})", re.ASCII)
SAMPLE = re.compile(r"(before|after|restored) (\d{3,4}) (\d{3,4}) (\d{1,5}) (\d{1,5})", re.ASCII)
RESULT = re.compile(r"result (verified|parser|before|plan|dispatch|verification) (not-needed|verified|changed|unsafe|unconfirmed)")


def load(name):
    spec = importlib.util.spec_from_file_location(name, ROOT / "scripts" / (name + ".py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


device = load("check-stremio-on-quest")
replay = load("replay-stremio")
Blocked = device.Blocked


def compile_check(output):
    try:
        java, kotlin = replay.tools()
    except SystemExit as error:
        raise Blocked("local-kotlin-toolchain") from error
    sources = [replay.MAIN / (name + ".kt") for name in
               ("PanelResizeRequest", "PanelGeometry", "ShellV2Result")]
    sources.append(ROOT / "panel-check" / "PanelCheck.kt")
    jar = output / "panel.jar"
    subprocess.run([java, "-Xmx1g", "-cp", str(kotlin / "lib/*"),
                    "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-kotlin-home", str(kotlin),
                    "-jvm-target", "17", "-language-version", "2.1", "-no-reflect",
                    *map(str, sources), "-d", str(jar)], timeout=90, check=True)
    return [java, "-cp", os.pathsep.join((str(jar), str(kotlin / "lib/kotlin-stdlib.jar"))),
            "dev.quest.assistant.PanelCheckKt"]


def idle_uid(quest):
    if quest.call("shell", "am", "get-current-user", stage="current-user").strip() != "0":
        raise Blocked("primary-user-required")
    packages = quest.call("shell", "cmd", "package", "list", "packages", "-U", "--user", "0",
                          device.STREMIO, stage="stremio-uid")
    matches = re.findall(r"^package:com\.stremio\.twod uid:([1-9]\d{4})\s*$", packages, re.M)
    if len(matches) != 1:
        raise Blocked("stremio-uid")
    uid = matches[0]
    mic = quest.call("shell", "cmd", "appops", "get", device.ASSISTANT, "RECORD_AUDIO", stage="mic-state")
    if not mic.strip() or "running" in mic.lower():
        raise Blocked("assistant-mic-not-idle")
    audio = quest.call("shell", "dumpsys", "audio", stage="audio-state")
    sessions = quest.call("shell", "dumpsys", "media_session", stage="player-state")
    if not audio.strip() or not sessions.strip() or device.stremio_audio(audio, uid):
        raise Blocked("stremio-not-idle")
    for block in re.split(r"(?m)^[ \t]*package=", sessions)[1:]:
        if block.splitlines()[:1] == [device.STREMIO] and re.search(r"(?m)^\s*active=true\s*$", block):
            states = re.findall(r"(?m)^\s*state=PlaybackState \{state=([^,]+),", block)
            if len(states) != 1 or states[0] not in {"0", "1", "2", "NONE(0)", "STOPPED(1)", "PAUSED(2)"}:
                raise Blocked("stremio-not-idle")
    return uid


def target_task(snapshot, token, uid, pixels):
    records = re.findall(r"(?ms)^    VolumetricWindow \{\n(.*?)^    \}$", snapshot)
    matches = [record for record in records for line in record.splitlines()
               if line.startswith("      volumetricWindowToken: VolumetricWindowToken {")
               and line.endswith("persistableToken = " + token + " }")]
    if len(matches) != 1 or "      creatorUid: " + uid not in matches[0].splitlines():
        raise Blocked("unsafe-target")
    w, h = pixels
    owners = re.findall(r"(?m)^         taskId=(\d+): com\.stremio\.twod/[\w.$]+ bounds=\[0,0\]\["
                        + str(w) + "," + str(h) + r"\] userId=0 visible=true$", matches[0])
    if len(owners) != 1:
        raise Blocked("unsafe-target")
    return owners[0]


def drive(quest, program, uid, report, cancelled=lambda: False):
    # The pipe is private. No window dumps or tokens go to disk, logs or process arguments.
    snapshot = ""
    token = None
    task = None
    writes = 0
    error = None
    result = None
    # Ctrl+C must not terminate the planner in between a write and its finally block.
    group = ({"creationflags": subprocess.CREATE_NEW_PROCESS_GROUP} if os.name == "nt"
             else {"start_new_session": True})
    with subprocess.Popen([*program, uid], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                          stderr=subprocess.DEVNULL, text=True, encoding="ascii", bufsize=1, **group) as peer:
        try:
            for output in peer.stdout:
                line = output.rstrip("\r\n")
                if sample := SAMPLE.fullmatch(line):
                    key, w, h, x, y = sample.groups()
                    report[key] = {"pixels": [int(w), int(h)], "mm": [int(x), int(y)]}
                    continue
                if result := RESULT.fullmatch(line):
                    break
                reply = "-"
                try:
                    if line == "dumpsys volumetric_window":
                        snapshot = quest.call("shell", "dumpsys", "volumetric_window", stage="read-panel")
                        data = snapshot.encode("utf-8")
                        if not 0 < len(data) <= 256 * 1024:
                            raise Blocked("snapshot-size")
                        reply = base64.b64encode(data).decode("ascii")
                    elif match := RESIZE.fullmatch(line):
                        if not writes and cancelled():
                            raise Blocked("interrupted")
                        key, w, h = match.groups()
                        if "before" not in report or writes >= 2 or token is not None and key != token:
                            raise Blocked("unsafe-target")
                        width, height = int(w), int(h)
                        original = report["before"]["pixels"]
                        enlarged = [(v * 3 + 1) // 2 for v in original]
                        current = target_task(snapshot, key, uid, original if writes == 0 else enlarged)
                        if task is not None and task != current:
                            raise Blocked("unsafe-target")
                        goal = enlarged if writes == 0 else original
                        if not (320 <= width <= 4096 and 300 <= height <= 3072 and [width, height] == goal):
                            raise Blocked("unsafe-size")
                        token = key
                        task = current
                        writes += 1
                        report["dispatches"] = writes
                        response = quest.call("shell", "cmd", "volumetric_window", "set", "size",
                                              key, w, h, stage="resize" if writes == 1 else "restore")
                        if response.strip() != f"Resizing VolumetricWindow (via Transaction) for '{key}' to {w}x{h}":
                            raise Blocked("unexpected-acknowledgement")
                        reply = "ok"
                    else:
                        raise Blocked("planner-protocol")
                except (Blocked, KeyboardInterrupt) as failure:
                    # Keep serving reads after a lost response so the Kotlin finally can restore.
                    error = error or (str(failure) if isinstance(failure, Blocked) else "interrupted")
                peer.stdin.write(reply + "\n")
                peer.stdin.flush()
            if peer.wait(timeout=5) != 0 or not result:
                raise Blocked("planner-process")
        finally:
            if peer.poll() is None:
                peer.kill()
    stage, cleanup = result.groups()
    report.update(resize_stage=stage, restore_stage=cleanup)
    if error:
        raise Blocked(error)
    if cancelled():
        raise Blocked("interrupted")
    if stage != "verified":
        raise Blocked(stage)
    if cleanup != "verified" or writes != 2 or any(k not in report for k in ("before", "after", "restored")):
        raise Blocked("restore-verification")


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--job", required=True, choices=[JOB])
    for name in ("adb", "serial", "version", "sha256"):
        parser.add_argument("--" + name, required=True)
    args = parser.parse_args()
    report = {"job": JOB, "result": "FAIL", "dispatches": 0}
    try:
        if not re.fullmatch(r"[A-Za-z0-9]{6,48}", args.serial):
            raise Blocked("usb-serial")
        if not re.fullmatch(r"\d+\.\d+\.\d+", args.version) or not re.fullmatch(r"[a-fA-F0-9]{64}", args.sha256):
            raise Blocked("candidate-identity")
        quest = device.Quest(args.adb, args.serial)
        build = ROOT / "build"
        build.mkdir(exist_ok=True)
        with tempfile.TemporaryDirectory(dir=build) as tmp:
            program = compile_check(Path(tmp))
            quest.verify_candidate(args.version, args.sha256)
            report["version"] = args.version
            uid = idle_uid(quest)
            interrupted = False

            def interrupt(*_):
                nonlocal interrupted
                interrupted = True

            previous = signal.signal(signal.SIGINT, interrupt)
            try:
                drive(quest, program, uid, report, lambda: interrupted)
            finally:
                signal.signal(signal.SIGINT, previous)
        report["result"] = "PASS"
    except Blocked as failure:
        report["failure_stage"] = str(failure)
    except (OSError, ValueError, subprocess.SubprocessError, KeyboardInterrupt):
        report["failure_stage"] = "host-or-compiler"
    print(json.dumps(report))
    return int(report["result"] != "PASS")


if __name__ == "__main__":
    raise SystemExit(main())
