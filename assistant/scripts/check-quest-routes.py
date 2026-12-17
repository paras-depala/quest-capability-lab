"""Request fixed Quest shortcuts through Rosie. Never tap or inspect the destination UI."""
import argparse
import importlib.util
import json
from pathlib import Path
import re
import time
import sys


spec = importlib.util.spec_from_file_location("controls", Path(__file__).with_name("check-quest-controls.py"))
controls = importlib.util.module_from_spec(spec)
spec.loader.exec_module(controls)
Blocked = controls.Blocked
JOB = "route-checks"

# Closed vocabulary. A relay accepting an intent is not evidence of the destination.
ROUTES = {
    "assistant": ("Bring Rosie back", "Rosie is already in front."),
    "settings": ("Open Quest settings", "Requested Quest settings."),
    "wifi": ("Open Wi-Fi settings", "Requested Wi-Fi settings."),
    "bluetooth": ("Open Bluetooth settings", "Requested Bluetooth settings."),
    "display": ("Open display settings", "Requested display settings."),
    "sound": ("Open sound settings", "Requested sound settings."),
    "storage": ("Open storage settings", "Requested storage settings."),
    "accessibility": ("Open accessibility settings", "Requested accessibility settings."),
    "battery": ("Open battery settings", "Requested battery saver settings."),
    "apps": ("Open app settings", "Requested app settings."),
    "notifications": ("Open notification settings", "Requested notification settings."),
    "hands": ("Open hand tracking settings", "Requested hand tracking settings."),
    "files": ("Open Files", "Requested Files."),
    "downloads": ("Open Downloads", "Requested Downloads."),
    "media": ("Open media files", "Requested media files."),
}
FILES = ("files", "downloads", "media")
GROUPS = {
    "core": ("assistant", "settings"),
    "settings": tuple(r for r in ROUTES if r != "assistant" and r not in FILES),
    "files": FILES,
    "all": tuple(ROUTES),
}


def selection(route, group, include_files):
    if route is not None and group is not None:
        raise Blocked("multiple-selections")
    if route is not None:
        if route not in ROUTES:
            raise Blocked("unknown-route")
        names = (route,)
    else:
        names = GROUPS.get(group or "core")
        if not names:
            raise Blocked("unknown-group")
    if not include_files:
        names = tuple(name for name in names if name not in FILES)
    if not names:
        raise Blocked("files-opt-in-required")
    return names


def focus_kind(state):
    """Reduce display-zero component metadata to a role and ephemeral window key."""
    displays = re.split(r"^\s*Display: mDisplayId=", state, flags=re.M)
    main = [s for s in displays if s.startswith("0\n")]
    if len(main) != 1:
        return "other", None
    lines = [s.strip() for s in main[0].splitlines() if s.strip().startswith("mCurrentFocus=")]
    if len(lines) != 1:
        return "other", None
    match = re.fullmatch(r"mCurrentFocus=Window\{([0-9a-f]+) u0 ([\w.]+)/(\S+)\}", lines[0])
    if not match:
        return "other", None
    key, package, component = match.groups()
    if component.startswith(package + "."):
        component = component[len(package):]
    if package == controls.device.ASSISTANT and component == ".PanelActivity":
        return "assistant", key
    if package == "com.oculus.vrshell" and component in (".MainActivity", ".intents.AndroidIntentsRelayActivity"):
        return "shell", key
    return "other", None


class Routes(controls.Controls):
    restoring = None
    window = None

    def focus(self):
        return focus_kind(self.shell("dumpsys", "window", "displays"))

    def panel_focus(self):
        role, key = self.focus()
        return key if role == "assistant" else None

    def call(self, *command, **kwargs):
        # Pin both the handle and the component again immediately before input.
        if command[:2] == ("shell", "input"):
            if not self.window or self.focus() != ("assistant", self.window):
                raise Blocked("focus-changed")
        if command[:3] == ("shell", "am", "start"):
            if (command[-2:] != ("-n", controls.device.PANEL) or not self.restoring or
                    self.focus() != ("shell", self.restoring)):
                raise Blocked("return-focus-changed")
        return super().call(*command, **kwargs)

    def idle_level(self):
        if self.shell("am", "get-current-user").strip() != "0":
            raise Blocked("primary-user-required")
        return super().idle_level()

    def bind_panel(self, returning):
        role, key = self.focus()
        if role == "shell":
            self.restoring = key
            try:
                self.launch_panel()
            finally:
                self.restoring = None
            self.window = self.require_panel_focus()
        elif role == "assistant" and (not self.window or self.window == key):
            self.window = key
        else:
            raise Blocked("destination-focus" if returning else "unsafe-start-focus")
        return role == "shell"

    def open_panel(self):
        nodes = self.panel()
        if any(n.get("class") == "android.widget.TextView" and n.get("clickable") == "true"
               and n.get("text") == self.reply for n in nodes):
            raise Blocked("stale-receipt")
        return self.ready_composer(nodes)

    def run_routes(self, version, digest, report, route=None, group=None, include_files=False, reserve=0):
        names = selection(route, group, include_files)
        report["routes"] = {}
        for name in names:
            result = report["routes"][name] = {"sent": False, "accepted": False, "verified": False}
            report.update(stage="candidate", route=name)
            self.verify_candidate(version, digest)
            report["stage"] = "preflight"
            if reserve:
                battery = self.shell("dumpsys", "battery")
                level = int(controls.one(r"^[ \t]*level:\s*(\d+)\s*$", battery, "battery"))
                if level <= reserve or level > 100:
                    raise Blocked("battery-reserve")
            packages = self.shell("cmd", "package", "list", "packages", "-U", "--user", "0", "com.oculus.vrshell")
            self.shell_uid = controls.one(r"^package:com\.oculus\.vrshell uid:([1-9]\d{4})\s*$", packages, "shell-uid")
            original = self.idle_level()
            self.bind_panel(False)
            report["stage"] = "composer"
            phrase, self.reply = ROUTES[name]
            self.ask(phrase, original)
            result["sent"] = True
            report["stage"] = "observe"
            # Allow the OS to hand off focus. No global Back, system taps or second dispatch.
            time.sleep(0.8)
            if self.idle_level() != original:
                raise Blocked("level-changed")
            result["returned_from_shell"] = self.bind_panel(True)
            self.require_reply({self.reply})
            result["accepted"] = True
            result["verified"] = name == "assistant" and not result["returned_from_shell"]
            if reserve:
                print(name, "verified" if result["verified"] else "accepted", file=sys.stderr, flush=True)
        report["stage"] = "complete"
        report["result"] = "VERIFIED" if all(row["verified"] for row in report["routes"].values()) else "ACCEPTED"


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--job", required=True, choices=[JOB])
    for name in ("adb", "serial", "version", "sha256"):
        parser.add_argument("--" + name, required=True)
    pick = parser.add_mutually_exclusive_group()
    pick.add_argument("--route", choices=tuple(ROUTES))
    pick.add_argument("--group", choices=tuple(GROUPS))
    parser.add_argument("--include-files", action="store_true", help="Allow opening Files, Downloads or Media.")
    parser.add_argument("--reserve", type=int, default=0, help="Stop before the next route at this battery percentage.")
    args = parser.parse_args()
    if not 0 <= args.reserve <= 100:
        parser.error("reserve must be between 0 and 100")
    report = {"job": JOB, "stage": "candidate", "result": "FAIL"}
    try:
        if not re.fullmatch(r"[A-Za-z0-9]{6,48}", args.serial):
            raise Blocked("usb-serial")
        if not re.fullmatch(r"\d+\.\d+\.\d+", args.version) or not re.fullmatch(r"[a-fA-F0-9]{64}", args.sha256):
            raise Blocked("candidate-identity")
        Routes(args.adb, args.serial).run_routes(args.version, args.sha256, report,
                                                 args.route, args.group, args.include_files, args.reserve)
    except Blocked as error:
        report["failure_stage"] = str(error)
    except (Exception, KeyboardInterrupt):
        report["failure_stage"] = "host-interrupted"
    print(json.dumps(report))
    return int(report["result"] == "FAIL")


if __name__ == "__main__":
    raise SystemExit(main())
