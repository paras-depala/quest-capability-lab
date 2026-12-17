"""Fixed status, volume and mute checks through Rosie's composer."""
import argparse
import importlib.util
import json
from pathlib import Path
import re
import time
from typing import NamedTuple


spec = importlib.util.spec_from_file_location("device", Path(__file__).with_name("check-stremio-on-quest.py"))
device = importlib.util.module_from_spec(spec)
spec.loader.exec_module(device)
Blocked = device.Blocked
JOB = "control-checks"
AUDIO_JOB = "audio-checks"


class Level(NamedTuple):
    index: int
    maximum: int
    route: str
    muted: bool = False

    def percent(self):
        # Positive Kotlin roundToInt rounds halves upwards.
        return (200 * self.index + self.maximum) // (2 * self.maximum)

    def set_request(self):
        percent = self.percent()
        if not 1 <= percent <= 100 or (self.maximum * percent + 50) // 100 != self.index:
            raise Blocked("unrepresentable-level")
        return f"Set volume to {percent} percent"

    def reply(self):
        return "Media muted." if self.muted else f"Media volume is {self.percent()} percent."


def one(pattern, source, stage):
    matches = re.findall(pattern, source, re.M | re.I)
    if len(matches) != 1:
        raise Blocked(stage)
    return matches[0]


def level_from(volume, audio, shell_uid, check_saved=False, reply_uid=None):
    index, low, maximum = map(int, one(
        r"^\s*(?:\[V\] )?volume is (\d+) in range \[(\d+)\.\.(\d+)\]\s*$",
        volume, "volume-unavailable"))
    if low != 0 or not 0 <= index <= maximum <= 100 or maximum == 0:
        raise Blocked("volume-range")
    music = one(r"^[ \t]*- STREAM_MUSIC:[ \t]*\r?\n((?:(?![ \t]*- STREAM_)[ \t]+[^\n]*\n?)+)",
                audio, "media-stream")
    muted = one(r"^[ \t]*Muted: (true|false)[ \t]*$", music, "mute-state").lower() == "true"
    if muted and not check_saved:
        raise Blocked("media-muted")
    if (one(r"^[ \t]*Min: (\d+)[ \t]*$", music, "stream-min") != "0" or
            one(r"^[ \t]*Max: (\d+)[ \t]*$", music, "stream-max") != str(maximum)):
        raise Blocked("stream-range")
    route = one(r"^[ \t]*Devices:[ \t]*([^\n]+)$", music, "output-route").strip()
    # A speaker-only test avoids making any level changes on headphones or external devices.
    if not re.fullmatch(r"speaker(?:\(2\))?", route):
        raise Blocked("speaker-required")
    if check_saved:
        # Android returns zero while muted. Independently verify the level that
        # unmuting would restore, including just before tapping Send.
        current = one(r"^[ \t]*Current:[ \t]*([^\n]+)$", music, "saved-level")
        saved = int(one(r"(?:^|,)\s*2 \(speaker\):\s*(\d+)\s*(?=,|$)", current, "saved-speaker"))
        if not 1 <= saved <= maximum or index != (0 if muted else saved):
            raise Blocked("saved-level-mismatch")
        index = saved
    elif index == 0:
        raise Blocked("volume-range")
    monitor = audio.partition("PlaybackActivityMonitor dump time:")[2]
    if not re.search(r"^[ \t]*players:[ \t]*$", monitor, re.M):
        raise Blocked("playback-unavailable")
    speaking = False
    for line in monitor.splitlines():
        if re.search(r"\bstate:\s*started\b", line, re.I):
            if (reply_uid and "AudioPlaybackConfiguration" in line and
                    re.search(r"\bu/pid:" + re.escape(reply_uid) + r"/\d+\b", line) and
                    re.search(r"\busage=USAGE_MEDIA\b", line)):
                speaking = True
                continue
            # Only the verified Horizon shell's persistent ambient game player is exempt.
            if not ("AudioPlaybackConfiguration" in line and
                    re.search(r"\bu/pid:" + re.escape(shell_uid) + r"/\d+\b", line) and
                    re.search(r"\busage=USAGE_GAME\b", line)):
                raise Blocked("audio-active")
    if speaking:
        raise Blocked("assistant-speaking")
    return Level(index, maximum, route, muted)


class Controls(device.Quest):
    sent_down = False
    check_saved = False
    reply_uid = None
    sent_at = None

    def shell(self, *args):
        return self.call("shell", *args, stage="device-state")

    def idle_level(self):
        # A typed request can trigger a spoken answer. Wait only for our own
        # previous reply to finish. Other playback still stops the job immediately.
        for attempt in range(14):
            try:
                return self.observe_idle()
            except Blocked as error:
                if (str(error) != "assistant-speaking" or attempt == 13 or self.sent_at is None
                        or time.monotonic() - self.sent_at > 16):
                    raise
                time.sleep(0.45)

    def observe_idle(self):
        mic = self.shell("cmd", "appops", "get", device.ASSISTANT, "RECORD_AUDIO")
        if not re.search(r"\bRECORD_AUDIO:", mic) or "running" in mic.lower():
            raise Blocked("mic-not-idle")
        volume = self.shell("cmd", "media_session", "volume", "--stream", "3", "--get")
        return level_from(volume, self.shell("dumpsys", "audio"), self.shell_uid, self.check_saved, self.reply_uid)

    def panel(self):
        if self.require_panel_focus() != self.window:
            raise Blocked("panel-changed")
        nodes = self.panel_nodes()
        if not any(n.get("content-desc") == "Media actions ready" for n in nodes):
            raise Blocked("actions-unavailable")
        self.control(nodes, text="Start Rosie", clickable="true")
        self.ready_composer(nodes)
        return nodes

    def open_panel(self):
        # Never reopen the app if focus moves during the test.
        return self.ready_composer(self.panel())

    def tap_control(self, node):
        if node.get("text") == "Send":
            # Check after typing, just before the real dispatch. The inherited submit
            # also verifies the exact draft text and the target touch window.
            if self.idle_level() != self.expected:
                raise Blocked("level-changed")
            # Speech may have delayed the check. Never send a changed draft or
            # use a button left over from a different window layout.
            if self.require_panel_focus() != self.window:
                raise Blocked("panel-changed")
            nodes = self.panel_nodes()
            self.control(nodes, text="Start Rosie", clickable="true")
            if (self.control(nodes, **device.COMPOSER).get("text") != self.phrase or
                    not any(n.get("content-desc") == "Media actions ready" for n in nodes)):
                raise Blocked("composer-changed")
            send = self.control(nodes, text="Send", clickable="true")
            if send.get("bounds") != node.get("bounds") or self.require_panel_focus() != self.window:
                raise Blocked("panel-changed")
            super().tap_control(send)
            self.sent_at = time.monotonic()
            if self.phrase == "Volume down":
                self.sent_down = True
        else:
            super().tap_control(node)

    def ask(self, phrase, expected):
        if self.reply_uid is None:
            packages = self.shell("cmd", "package", "list", "packages", "-U", "--user", "0", device.ASSISTANT)
            matches = re.findall(r"^package:dev\.quest\.assistant uid:([1-9]\d{4})\s*$", packages, re.M)
            if len(matches) == 1 and matches[0] != self.shell_uid:
                self.reply_uid = matches[0]
        self.phrase = phrase
        self.expected = expected
        self.submit(phrase)

    def require_reply(self, expected):
        # Only known status labels count. Never scrape text from chat history.
        matches = [n for n in self.panel() if n.get("class") == "android.widget.TextView" and
                   n.get("clickable") == "true" and n.get("text") in expected]
        if len(matches) != 1:
            raise Blocked("reply-unconfirmed")

    def battery_reply(self):
        state = self.shell("dumpsys", "battery")
        level = int(one(r"^[ \t]*level:\s*(\d+)\s*$", state, "battery"))
        charging = one(r"^[ \t]*status:\s*(\d+)\s*$", state, "battery") == "2"
        if not 0 <= level <= 100:
            raise Blocked("battery")
        return f"Battery {level} percent" + (", charging." if charging else ".")

    def audio_change(self, report, stage, original, target, request, undo):
        report["stage"] = stage
        if self.idle_level() != original:
            raise Blocked("level-changed")
        self.ask(request, original)
        report["restore"] = "unconfirmed"
        measured = self.idle_level()
        if measured == original:
            report["restore"] = "already-original"
            raise Blocked("change-unconfirmed")
        if measured != target:
            raise Blocked("unexpected-audio-state")
        try:
            self.require_reply({target.reply()})
            report[stage + "_verified"] = True
        finally:
            # A bad reply still requires cleanup, but never undo a different
            # change, a different output, or a mute that predated this job.
            if self.idle_level() != target:
                raise Blocked("restore-state-changed")
            report["stage"] = stage + "-restore"
            self.ask(undo, target)
            if self.idle_level() != original:
                raise Blocked("restore-level")
            report["restore"] = "original-level"
            self.require_reply({original.reply()})
            report["restore"] = "verified"
            report[stage + "_restored"] = True
            report["stage"] = stage

    def run(self, version, digest, report):
        self.verify_candidate(version, digest)
        report["stage"] = "preflight"
        self.check_saved = report.get("job") == AUDIO_JOB
        if self.shell("am", "get-current-user").strip() != "0":
            raise Blocked("primary-user-required")
        packages = self.shell("cmd", "package", "list", "packages", "-U", "--user", "0", "com.oculus.vrshell")
        self.shell_uid = one(r"^package:com\.oculus\.vrshell uid:([1-9]\d{4})\s*$", packages, "shell-uid")
        original = self.idle_level()
        if original.muted:
            raise Blocked("media-muted")
        if original.index < 3:
            raise Blocked("low-volume")
        report["initial"] = original.index
        self.launch_panel()
        self.window = self.require_panel_focus()
        if self.check_saved:
            lower = original._replace(index=original.index - 1)
            self.audio_change(report, "absolute", original, lower, lower.set_request(), original.set_request())
            self.audio_change(report, "mute", original, original._replace(muted=True), "Mute the sound", "Unmute")
            if self.idle_level() != original:
                raise Blocked("restore-state-changed")
            report["stage"] = "complete"
            return
        self.sent_down = False
        report["stage"] = "battery"
        prior = self.battery_reply()
        self.ask("Battery level", original)
        self.require_reply({prior, self.battery_reply()})
        report["battery_verified"] = True
        report["stage"] = "volume-read"
        self.ask("How loud is it", original)
        self.require_reply({original.reply()})
        report["volume_verified"] = True
        report["stage"] = "volume-down"
        lower = original._replace(index=original.index - 1)
        try:
            self.ask("Volume down", original)
            if self.idle_level() != lower:
                raise Blocked("lower-unconfirmed")
            self.require_reply({lower.reply()})
            report["lower_verified"] = True
        finally:
            if self.sent_down:
                # No direct ADB writes, no retry and no action on a changed output or stale UI.
                report["restore"] = "unconfirmed"
                current = self.idle_level()
                if current == original:
                    report["restore"] = "already-original"
                elif current != lower:
                    raise Blocked("restore-state-changed")
                else:
                    report["restore"] = "checking"
                    self.ask("Volume up", lower)
                    if self.idle_level() != original:
                        raise Blocked("restore-level")
                    report["restore"] = "original-level"
                    self.require_reply({original.reply()})
                    report["restore"] = "verified"
        if report.get("restore") != "verified":
            raise Blocked("restore-unconfirmed")
        if self.idle_level() != original:
            raise Blocked("restore-state-changed")
        report["stage"] = "complete"


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--job", required=True, choices=[JOB, AUDIO_JOB])
    for name in ("adb", "serial", "version", "sha256"):
        parser.add_argument("--" + name, required=True)
    args = parser.parse_args()
    report = {"job": args.job, "stage": "candidate", "result": "FAIL", "restore": "not-needed"}
    try:
        if not re.fullmatch(r"[A-Za-z0-9]{6,48}", args.serial):
            raise Blocked("usb-serial")
        if not re.fullmatch(r"\d+\.\d+\.\d+", args.version) or not re.fullmatch(r"[a-fA-F0-9]{64}", args.sha256):
            raise Blocked("candidate-identity")
        Controls(args.adb, args.serial).run(args.version, args.sha256, report)
        report["result"] = "PASS"
    except Blocked as error:
        report["failure_stage"] = str(error)
    except (Exception, KeyboardInterrupt):
        report["failure_stage"] = "host-interrupted"
    print(json.dumps(report))
    return int(report["result"] != "PASS")


if __name__ == "__main__":
    raise SystemExit(main())
