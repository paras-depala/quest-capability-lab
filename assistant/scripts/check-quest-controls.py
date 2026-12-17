"""Fixed read-only status and reversible one-step volume checks through Rosie's composer."""
import argparse
import importlib.util
import json
from pathlib import Path
import re
from typing import NamedTuple


spec = importlib.util.spec_from_file_location("device", Path(__file__).with_name("check-stremio-on-quest.py"))
device = importlib.util.module_from_spec(spec)
spec.loader.exec_module(device)
Blocked = device.Blocked
JOB = "control-checks"


class Level(NamedTuple):
    index: int
    maximum: int
    route: str

    def reply(self):
        # Positive Kotlin roundToInt rounds halves upwards.
        percent = (200 * self.index + self.maximum) // (2 * self.maximum)
        return f"Media volume is {percent} percent."


def one(pattern, source, stage):
    matches = re.findall(pattern, source, re.M | re.I)
    if len(matches) != 1:
        raise Blocked(stage)
    return matches[0]


def level_from(volume, audio, shell_uid):
    index, low, maximum = map(int, one(
        r"^\s*(?:\[V\] )?volume is (\d+) in range \[(\d+)\.\.(\d+)\]\s*$",
        volume, "volume-unavailable"))
    if low != 0 or not 1 <= index <= maximum <= 100:
        raise Blocked("volume-range")
    music = one(r"^[ \t]*- STREAM_MUSIC:[ \t]*\r?\n((?:(?![ \t]*- STREAM_)[ \t]+[^\n]*\n?)+)",
                audio, "media-stream")
    if one(r"^[ \t]*Muted: (\w+)[ \t]*$", music, "mute-state") != "false":
        raise Blocked("media-muted")
    if (one(r"^[ \t]*Min: (\d+)[ \t]*$", music, "stream-min") != "0" or
            one(r"^[ \t]*Max: (\d+)[ \t]*$", music, "stream-max") != str(maximum)):
        raise Blocked("stream-range")
    route = one(r"^[ \t]*Devices:[ \t]*([^\n]+)$", music, "output-route").strip()
    # A speaker-only test avoids making any level changes on headphones or external devices.
    if not re.fullmatch(r"speaker(?:\(2\))?", route):
        raise Blocked("speaker-required")
    monitor = audio.partition("PlaybackActivityMonitor dump time:")[2]
    if not re.search(r"^[ \t]*players:[ \t]*$", monitor, re.M):
        raise Blocked("playback-unavailable")
    for line in monitor.splitlines():
        if re.search(r"\bstate:\s*started\b", line, re.I):
            # Only the verified Horizon shell's persistent ambient game player is exempt.
            if not ("AudioPlaybackConfiguration" in line and
                    re.search(r"\bu/pid:" + re.escape(shell_uid) + r"/\d+\b", line) and
                    re.search(r"\busage=USAGE_GAME\b", line)):
                raise Blocked("audio-active")
    return Level(index, maximum, route)


class Controls(device.Quest):
    sent_down = False

    def shell(self, *args):
        return self.call("shell", *args, stage="device-state")

    def idle_level(self):
        mic = self.shell("cmd", "appops", "get", device.ASSISTANT, "RECORD_AUDIO")
        if not re.search(r"\bRECORD_AUDIO:", mic) or "running" in mic.lower():
            raise Blocked("mic-not-idle")
        volume = self.shell("cmd", "media_session", "volume", "--stream", "3", "--get")
        return level_from(volume, self.shell("dumpsys", "audio"), self.shell_uid)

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
            if self.require_panel_focus() != self.window:
                raise Blocked("panel-changed")
            super().tap_control(node)
            if self.phrase == "Volume down":
                self.sent_down = True
        else:
            super().tap_control(node)

    def ask(self, phrase, expected):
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

    def run(self, version, digest, report):
        self.verify_candidate(version, digest)
        report["stage"] = "preflight"
        if self.shell("am", "get-current-user").strip() != "0":
            raise Blocked("primary-user-required")
        packages = self.shell("cmd", "package", "list", "packages", "-U", "--user", "0", "com.oculus.vrshell")
        self.shell_uid = one(r"^package:com\.oculus\.vrshell uid:([1-9]\d{4})\s*$", packages, "shell-uid")
        original = self.idle_level()
        if original.index < 3:
            raise Blocked("low-volume")
        report["initial"] = original.index
        self.launch_panel()
        self.window = self.require_panel_focus()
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
        report["stage"] = "complete"


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--job", required=True, choices=[JOB])
    for name in ("adb", "serial", "version", "sha256"):
        parser.add_argument("--" + name, required=True)
    args = parser.parse_args()
    report = {"job": JOB, "stage": "candidate", "result": "FAIL", "restore": "not-needed"}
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
