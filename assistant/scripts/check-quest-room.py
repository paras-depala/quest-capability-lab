"""Enter Rosie's room from an empty panel. Only the debug app operates its own tabs."""

import argparse
import importlib.util
import json
from pathlib import Path
import re
import time

spec = importlib.util.spec_from_file_location("routes", Path(__file__).with_name("check-quest-routes.py"))
routes = importlib.util.module_from_spec(spec)
spec.loader.exec_module(routes)
Blocked = routes.Blocked
APP = routes.controls.device.ASSISTANT
JOB = "room-avatars"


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
    parser.add_argument("--job", choices=[JOB], required=True)
    parser.add_argument(
        "--scene-tabs",
        action="store_true",
        help="Check Chat and Work on an already focused private scene panel. Begin on Room controls.",
    )
    for name in ("adb", "serial", "version", "sha256"):
        parser.add_argument("--" + name, required=True)
    args = parser.parse_args()
    report = {"job": JOB, "stage": "candidate", "result": "FAIL", "physical_pick": "untested"}
    try:
        if not re.fullmatch(r"[A-Za-z0-9]{6,48}", args.serial):
            raise Blocked("usb-serial")
        if not re.fullmatch(r"\d+\.\d+\.\d+", args.version) or not re.fullmatch(
            r"[a-fA-F0-9]{64}", args.sha256
        ):
            raise Blocked("candidate-identity")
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
