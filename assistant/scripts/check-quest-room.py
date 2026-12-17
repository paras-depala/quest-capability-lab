"""Check room tabs from an empty panel or synthetic speech from the idle shell."""

import argparse
import importlib.util
import json
from pathlib import Path
import re
import subprocess
import time

spec = importlib.util.spec_from_file_location("routes", Path(__file__).with_name("check-quest-routes.py"))
routes = importlib.util.module_from_spec(spec)
spec.loader.exec_module(routes)
Blocked = routes.Blocked
APP = routes.controls.device.ASSISTANT
JOB = "room-avatars"


PLAN = "synthetic-room-plan"
SYNTHETIC = ("synthetic-voice", "synthetic-room-voice", PLAN)
MEDIA_FLAGS = {kind + "_" + when for kind in ("media", "unknown", "raw", "mixer")
               for when in ("initial", "before", "at_reply", "after")}
PROOF = {"exact", "prompt", "rosie", "signal", "advanced", "completed", "speech_track", "continuous"}
FLAGS = MEDIA_FLAGS | PROOF | {"room", "xr_ready", "hold", "resume", "automatic", "chat_ready", "plan_match", "fallback"}
TIMINGS = {"decode_ms", "first_frame_ms", "duration_ms", "elapsed_ms", "position_ms"}
STAGES = {"setup", "idle", "room_launch", "room_focus", "scope", "media_before",
          "model", "decode", "plan_access", "plan_response", "plan_match", "output_disabled", "media_at_reply", "playback",
          "settle", "playback_evidence", "prompt_evidence", "verified", "engine_unavailable"}


def synthetic_evidence(raw, immersive, report, *, legacy=False):
    # Instrumentation failures can include arbitrary crash messages. Only copy fixed fields.
    result = {}
    for name, value in re.findall(r"^INSTRUMENTATION_RESULT: (\w+)=(.*)$", raw, re.M):
        if name in result:
            raise Blocked("duplicate-voice-result")
        if name in FLAGS and value in ("true", "false"):
            result[name] = value == "true"
        elif name in TIMINGS | {"plan_ms", "workers", "scope_ms"} and re.fullmatch(r"\d{1,6}", value):
            result[name] = int(value)
        elif name == "voice_probe" and value in STAGES:
            result[name] = value
    report["evidence"] = result
    if not legacy and not MEDIA_FLAGS.issubset(result):
        raise Blocked("synthetic-evidence-incomplete")
    # Never accept an initial unknown stream. Later raw media is expected only
    # with a matched single scene player in a focused room, never standalone.
    for when in ("initial", "before", "at_reply", "after"):
        matched = result.get("mixer_" + when, False)
        if (result.get("media_" + when) is not False
                or result.get("unknown_" + when) is not matched
                or matched and (not immersive or when == "initial" or "raw_" + when not in result)
                or result.get("raw_" + when, False) and not matched):
            raise Blocked("synthetic-evidence-incomplete")
    if report.get("job") == PLAN and (not result.get("plan_match") or not result.get("plan_ms")
                                      or not result.get("chat_ready")):
        raise Blocked("synthetic-evidence-incomplete")
    if (re.findall(r"^INSTRUMENTATION_CODE: (.*)$", raw, re.M) != ["-1"]
            or result.get("voice_probe") != "verified" or result.get("room") is not immersive
            or result.get("xr_ready", False) is not immersive
            or immersive and not legacy and not (
                result.get("hold") and result.get("resume") and "automatic" in result)
            or not all(result.get(name) is True for name in PROOF)
            or not TIMINGS.issubset(result)
            or not 0 < result["position_ms"] <= result["duration_ms"]
            or result["first_frame_ms"] >= result["elapsed_ms"]):
        raise Blocked("synthetic-evidence-incomplete")


def decoder_evidence(metrics):
    if (metrics.get("workers") not in (1, 2, 4) or "fallback" not in metrics
            or not 0 <= metrics.get("scope_ms", -1) <= metrics["decode_ms"]):
        raise Blocked("missing-decoder-evidence")


def media_connection(enabled, services):
    expected = r"dev\.quest\.assistant/(?:dev\.quest\.assistant)?\.MediaNavigationService"
    if not any(re.fullmatch(expected, entry) for entry in enabled.strip().split(":")):
        return "not-enabled"
    for section in services.split("ServiceRecord{")[1:]:
        if (re.search(expected + r"\b", section.split("}", 1)[0])
                and "app=ProcessRecord{" in section and "hasBound=true" in section):
            return "bound"
    return "enabled-unconfirmed"


class SyntheticVoice(routes.controls.Controls):
    """Named, idle-only USB job. Instrumentation restarts the target process."""

    def idle_shell(self):
        if self.shell("am", "get-current-user").strip() != "0":
            raise Blocked("primary-user-required")
        power = self.shell("dumpsys", "power")
        ages = re.findall(r"^\s+lastUserActivityTime=\d+ \((\d+) ms ago\)", power, re.M)
        if len(ages) != 1 or int(ages[0]) < 120_000:
            raise Blocked("recent-or-unknown-user-activity")
        if "mInputShown=true" in self.shell("dumpsys", "input_method"):
            raise Blocked("keyboard")
        services = self.shell("dumpsys", "activity", "services", APP)
        if "BackgroundVoiceService" in services or "VisionCaptureService" in services:
            raise Blocked("active-service")
        activities = self.shell("dumpsys", "activity", "activities")
        if re.search(r"ActivityRecord\{[^\n}]*dev\.quest\.assistant/", activities):
            raise Blocked("assistant-activity")
        resumed = [line for line in activities.splitlines() if "resumedactivity" in line.lower()]
        prefix = r"\bu0 com\.oculus\.vrshell/(?:com\.oculus\.vrshell)?\."
        owner = prefix + r"MainActivity\b"
        # After an in-place update Horizon can resume Home on a separate display
        # while the shell's placeholder owns display zero. Require the pair.
        home = prefix + r"HomeActivity\b"
        placeholder = prefix + r"FocusPlaceholderActivity\b"
        paired = all(any(re.search(kind, line) for line in resumed) for kind in (home, placeholder))
        if paired:
            owner = prefix + r"(?:Home|FocusPlaceholder)Activity\b"
        # Horizon reports separate system bars as resumed on private displays.
        # Require the shell itself and accept only the exact companion activities
        # observed alongside it. A Library, app or dialog still blocks the run.
        companion = (r"\bu0 (?:com\.oculus\.vrshell/com\.oculus\.panelapp\."
                     r"(?:controlbar\.ControlBarActivity|displaybar\.DisplayBarActivity|"
                     r"toasts\.ToastsActivity|bloom\.BloomActivity)|"
                     r"com\.oculus\.systemux/com\.oculus\.panelapp\.activetaskbar\.ActiveTaskBarActivity)\b")
        if (not any(re.search(owner, line) for line in resumed)
                or any(not re.search(owner, line) and not re.search(companion, line) for line in resumed)):
            raise Blocked("non-shell-activity")
        if re.search(r"\bactive\? true\b", self.shell("dumpsys", "audio")):
            raise Blocked("recording-active")
        windows = self.shell("dumpsys", "window", "displays")
        primary = [d for d in re.split(r"^\s*Display: mDisplayId=", windows, flags=re.M) if d.startswith("0\n")]
        if len(primary) != 1:
            raise Blocked("non-shell-focus")
        lines = [s.strip() for s in primary[0].splitlines() if s.strip().startswith("mCurrentFocus=")]
        target = placeholder if paired else owner
        match = re.fullmatch(r"mCurrentFocus=Window\{([0-9a-f]+) " + target + r"\}", lines[0]) if len(lines) == 1 else None
        if not match:
            raise Blocked("non-shell-focus")
        return match[1]

    def check_connection(self):
        try:
            return media_connection(
                self.shell("settings", "get", "secure", "enabled_accessibility_services"),
                self.shell("dumpsys", "activity", "services", APP))
        except Blocked:
            return "unknown"

    def instrument(self, job):
        if job not in SYNTHETIC:
            raise Blocked("unknown-job")
        try:
            result = subprocess.run(
                [self.adb, "-s", self.serial, "shell", "am", "instrument", "-w", "-r", "-e",
                 "job", job, APP + "/.SyntheticVoiceCheck"],
                capture_output=True, timeout=85, encoding="utf-8", errors="replace",
            )
        except (OSError, subprocess.TimeoutExpired) as error:
            raise Blocked("instrumentation-unavailable") from error
        if result.returncode:
            raise Blocked("instrumentation-failed")
        return result.stdout

    def run(self, version, digest, report):
        build = tuple(map(int, version.split(".")))
        if build < (0, 12, 91):
            raise Blocked("synthetic-voice-build-required")
        plan = report["job"] == PLAN
        if plan and build < (0, 12, 92):
            raise Blocked("plan-check-build-required")
        self.verify_candidate(version, digest)
        report.update(stage="preflight", microphone="untested", chat="fixed-plan" if plan else "stub",
                      audibility="untested")
        packages = self.shell("cmd", "package", "list", "packages", "-U", "-s", "--user", "0", "com.oculus.vrshell")
        self.shell_uid = routes.controls.one(
            r"^package:com\.oculus\.vrshell uid:([1-9]\d{4})\s*$", packages, "shell-uid")
        if int(routes.controls.one(r"^[ \t]*level:\s*(\d+)\s*$", self.shell("dumpsys", "battery"), "battery")) <= 5:
            raise Blocked("battery-reserve")
        token = self.idle_shell()
        original = self.idle_level()
        if token != self.idle_shell() or original != self.idle_level():
            raise Blocked("session-changed")
        report["media_access_before"] = self.check_connection()
        report["stage"] = "instrumentation"
        try:
            synthetic_evidence(self.instrument(report["job"]), report["job"] != "synthetic-voice", report,
                               legacy=build == (0, 12, 91))
        finally:
            # Finishing instrumentation may kill the app's accessibility service.
            # A successful speech check alone cannot verify media navigation.
            report["media_access_after"] = self.check_connection()
            if report["media_access_after"] == "enabled-unconfirmed":
                report["follow_up"] = "verify-media-service-connection"
        if build >= (0, 12, 93):
            decoder_evidence(report["evidence"])
        report["stage"] = "postflight"
        if self.idle_level() != original:
            raise Blocked("audio-changed")
        report.update(stage="complete", result="SYNTHETIC_VERIFIED")


def evidence(lines):
    # Only data after the new arm marker can prove this test. Keep avatar names local.
    events = [line.strip() for line in lines.splitlines()]
    if events.count("check=armed") != 1:
        raise Blocked("missing-or-reused-attempt")
    events = events[events.index("check=armed") + 1 :]
    focus = [item for item in events if item in ("xr_focus=true", "xr_focus=false")]
    picks = [item for item in events if item in ("selection=Chat", "selection=Work")]
    result = dict(
        scene_panel="panel_ready" in events,
        listeners="avatar_listeners_ready" in events,
        focused=bool(focus and focus[-1] == "xr_focus=true"),
        tabs=False,
        restored=False,
    )
    if "check=tabs_verified" in events:
        sequence = events[: events.index("check=tabs_verified")]
        if len(picks) == 3 and picks[0] != picks[1] and picks[0] == picks[2]:
            first = sequence.index(picks[0]) if picks[0] in sequence else -1
            at_pick = [e for e in sequence[:first] if e in ("xr_focus=true", "xr_focus=false")]
            result["tabs"] = (
                first >= 0
                and "panel_ready" in sequence[:first]
                and at_pick[-1:] == ["xr_focus=true"]
                and "xr_focus=false" not in sequence[first:]
                and sequence.count(picks[0]) == 2
                and sequence.count(picks[1]) == 1
            )
            result["restored"] = result["tabs"]
    return result


class Room(routes.Routes):
    def events(self, pid):
        return self.shell("logcat", "-d", "--pid=" + pid, "-v", "raw", "QuestRoom:I", "*:S")

    def pid(self):
        return routes.controls.one(r"^([1-9]\d*)\s*$", self.shell("pidof", APP), "assistant-process")

    def run(self, version, digest, report):
        if tuple(map(int, version.split("."))) < (0, 12, 90):
            raise Blocked("room-check-build-required")
        self.verify_candidate(version, digest)
        report["stage"] = "preflight"
        packages = self.shell("cmd", "package", "list", "packages", "-U", "--user", "0", "com.oculus.vrshell")
        self.shell_uid = routes.controls.one(
            r"^package:com\.oculus\.vrshell uid:([1-9]\d{4})\s*$", packages, "shell-uid"
        )
        if (
            int(
                routes.controls.one(r"^[ \t]*level:\s*(\d+)\s*$", self.shell("dumpsys", "battery"), "battery")
            )
            <= 5
        ):
            raise Blocked("battery-reserve")
        level = self.idle_level()
        self.window = self.require_panel_focus()
        pid = self.pid()
        if "check=armed" in self.events(pid):
            raise Blocked("stale-attempt")
        self.reply = "Room check needs an idle session with stationary avatars."
        report["stage"] = "composer"
        self.ask("/check-room-avatars", level)
        report["stage"] = "scene"
        # No further input, no scene capture, no permission or microphone changes.
        for _ in range(25):
            time.sleep(1)
            if self.pid() != pid:
                raise Blocked("process-changed")
            lines = self.events(pid)
            if "check=armed" in lines:
                state = evidence(lines)
                report.update(state)
                if all(state.values()):
                    report.update(stage="complete", result="TABS_VERIFIED")
                    return
                if "check=tabs_unconfirmed" in lines or "check=scope_changed" in lines:
                    raise Blocked("tab-check-rejected")
            if time.monotonic() - self.sent_at > 26:
                break
        raise Blocked("room-evidence-incomplete")


META = r"""uiautomator dump --windows --compressed /proc/self/fd/1 2>/dev/null | tr '<' '\n' | grep -E '^display id=|resource-id="dev.quest.assistant:id/room_(chat|work|toggle|options|send)"' | grep -Eo '^display id="[0-9]+"|resource-id="dev.quest.assistant:id/room_[a-z]+"|package="dev.quest.assistant"|bounds="\[[0-9,-]+\]\[[0-9,-]+\]"|selected="[a-z]+"| clickable="[a-z]+"| enabled="[a-z]+"'"""


def scene_controls(filtered):
    regions = re.split(r'(?m)^display id="(\d+)"', filtered)
    hits = [
        (int(regions[i]), regions[i + 1]) for i in range(1, len(regions), 2) if 'room_chat"' in regions[i + 1]
    ]
    if len(hits) != 1 or hits[0][0] < 1:
        raise Blocked("scene-display")
    display, body = hits[0]
    rows = body.split('resource-id="dev.quest.assistant:id/room_')[1:]
    buttons = {}
    selected = []
    options = False
    chat = False
    for row in rows:
        tag = row.split('"')[0]
        if 'package="dev.quest.assistant"' not in row:
            raise Blocked("unknown-package")
        if tag in ("options", "send"):
            options = options or tag == "options"
            chat = chat or tag == "send"
            continue
        if tag not in ("chat", "work", "toggle") or tag in buttons:
            raise Blocked("unexpected-control")
        if ' clickable="true"' not in row or ' enabled="true"' not in row:
            raise Blocked("unavailable-control")
        bounds = re.findall(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', row)
        if len(bounds) != 1:
            raise Blocked("invalid-geometry")
        buttons[tag] = tuple(map(int, bounds[0]))
        if 'selected="true"' in row:
            selected.append(tag)
    if len(buttons) != 3 or len(selected) != 1 or selected[0] == "toggle" or chat == options:
        raise Blocked("unverified-selection")
    return display, buttons, selected[0], options


class SceneTabs(routes.controls.Controls):
    """Only the three in-room header controls on the same verified private display."""

    def scope(self, display, buttons):
        shell = self.shell
        mic = shell("cmd", "appops", "get", APP, "RECORD_AUDIO")
        if (
            "RECORD_AUDIO:" not in mic
            or "running" in mic.lower()
            or shell("am", "get-current-user").strip() != "0"
        ):
            raise Blocked("mic-or-user")
        if shell("pidof", APP).strip() != self.app_pid:
            raise Blocked("changed-process")
        if "mInputShown=true" in shell("dumpsys", "input_method"):
            raise Blocked("keyboard")
        win = shell("dumpsys", "window", "displays")
        room_focus = bool(
            re.search(
                r"mCurrentFocus=Window\{[0-9a-f]+ u0 dev\.quest\.assistant/(?:dev\.quest\.assistant)?\.RoomActivity\}",
                win,
            )
        )
        if not any(
            "resumedactivity" in row.lower() and APP in row and "RoomActivity" in row
            for row in shell("dumpsys", "activity", "activities").splitlines()
        ):
            raise Blocked("room-inactive")
        focused = re.findall(r"mCurrentFocus=Window\{([0-9a-f]+) u0 [^}]*dev\.quest\.assistant[^}]*\}", win)
        if len(focused) != 1:
            raise Blocked("room-focus")
        windows = [
            l
            for l in shell("dumpsys", "input").splitlines()
            if "ownerUid=" in l and f"displayId={display}," in l
        ]
        if len(windows) != 1:
            raise Blocked("scene-window-count")
        win = windows[0]
        if any(
            s not in win
            for s in (
                APP,
                "inputConfig=NOT_FOCUSABLE," if room_focus else "inputConfig=0x0,",
                "alpha=1.00,",
                f"ownerPid={self.app_pid},",
                f"ownerUid={self.app_uid},",
                "globalScale=1.000000",
            )
        ):
            raise Blocked("scene-owner")
        frame = re.search(r"frame=\[0,0\]\[(\d+),(\d+)\]", win)
        token = re.search(r"name='([0-9a-f]+) ", win)
        if not frame or not token:
            raise Blocked("scene-identity")
        if not room_focus and focused != [token[1]]:
            raise Blocked("unrelated-focus")
        width, height = map(int, frame.groups())
        last = 0
        for label in ("chat", "work", "toggle"):
            x, y, r, b = buttons[label]
            if not (last < x < r < width and 0 < y < b < height * 0.2):
                raise Blocked("out-of-bounds")
            last = r
        return token[1]

    def run(self, version, digest, report):
        self.verify_candidate(version, digest)
        if tuple(map(int, version.split("."))) < (0, 12, 90):
            raise Blocked("room-check-build-required")
        report["stage"] = "private-display"
        if (
            int(
                routes.controls.one(r"^[ \t]*level:\s*(\d+)\s*$", self.shell("dumpsys", "battery"), "battery")
            )
            <= 5
        ):
            raise Blocked("battery-reserve")
        self.app_pid = routes.controls.one(r"^([1-9]\d*)\s*$", self.shell("pidof", APP), "process")
        packages = self.shell("cmd", "package", "list", "packages", "-U", "--user", "0", APP)
        self.app_uid = routes.controls.one(
            r"^package:dev\.quest\.assistant uid:([1-9]\d{4})\s*$", packages, "owner"
        )
        display, buttons, initial, options = scene_controls(self.shell(META))
        token = self.scope(display, buttons)

        def tap(before, target, want, prior_options, next_options):
            section, geometry, selected, menu = scene_controls(self.shell(META))
            if (section, geometry, selected, menu) != (display, buttons, before, prior_options):
                raise Blocked("state-changed")
            if token != self.scope(display, buttons):
                raise Blocked("window-changed")
            x, y, r, b = buttons[target]
            self.shell("input", "-d", str(display), "tap", str((x + r) // 2), str((y + b) // 2))
            time.sleep(0.35)
            actual = scene_controls(self.shell(META))
            if actual != (display, buttons, want, next_options):
                raise Blocked("result-unconfirmed")
            if token != self.scope(display, buttons):
                raise Blocked("verification-window-changed")

        other = "work" if initial == "chat" else "chat"
        if not options:
            raise Blocked("not-untouched-room")
        report.update(stage="other-avatar", restored=False)
        tap(initial, other, other, True, False)
        report.update(stage="switch-with-chat-open", conversation=True)
        tap(other, initial, initial, False, False)
        report.update(stage="restore-room-controls", tabs=True)
        tap(initial, "toggle", initial, False, True)
        report.update(stage="complete", restored=True, result="TABS_VERIFIED")


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--job", choices=[JOB, *SYNTHETIC], required=True)
    parser.add_argument(
        "--scene-tabs",
        action="store_true",
        help="Check Chat and Work on an already focused private scene panel. Begin on Room controls.",
    )
    for name in ("adb", "serial", "version", "sha256"):
        parser.add_argument("--" + name, required=True)
    args = parser.parse_args()
    report = {"job": args.job, "stage": "candidate", "result": "FAIL", "physical_pick": "untested"}
    try:
        if not re.fullmatch(r"[A-Za-z0-9]{6,48}", args.serial):
            raise Blocked("usb-serial")
        if not re.fullmatch(r"\d+\.\d+\.\d+", args.version) or not re.fullmatch(
            r"[a-fA-F0-9]{64}", args.sha256
        ):
            raise Blocked("candidate-identity")
        if args.job in SYNTHETIC:
            if args.scene_tabs:
                raise Blocked("incompatible-checks")
            job = SyntheticVoice
        else:
            job = SceneTabs if args.scene_tabs else Room
        job(args.adb, args.serial).run(args.version, args.sha256, report)
    except Blocked as error:
        report["failure_stage"] = str(error)
    except (Exception, KeyboardInterrupt):
        report["failure_stage"] = "host-interrupted"
    print(json.dumps(report))
    return int(report["result"] == "FAIL")


if __name__ == "__main__":
    raise SystemExit(main())
