"""Request fixed shortcuts through Rosie. Never send input to a destination UI."""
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
PLAN_ALERTS = "Could you bring me to the bit where I manage my alerts"
PLAN_RESULT = "Native agent finished using the selected ChatGPT plan connection."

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
SYSTEM_PANELS = {
    "settings": ("com.oculus.panelapp.settings", ".SettingsActivity"),
    "files": ("com.oculus.systemutilities", ".FileManagerActivity"),
    "app-list": ("com.android.settings", ".spa.SpaActivity"),
    "sound": ("com.android.settings", ".Settings$SoundSettingsActivity"),
    "accessibility": ("com.android.settings", ".Settings$AccessibilitySettingsActivity"),
    "battery": ("com.android.settings", ".Settings$BatterySaverSettingsActivity"),
    "apps": ("com.android.settings", ".Settings$ManageApplicationsActivity"),
    "notifications": ("com.android.settings", ".Settings$ConfigureNotificationSettingsActivity"),
}
GROUPS = {
    "core": ("assistant", "settings"),
    "direct": ("sound", "accessibility", "battery", "apps", "notifications"),
    # Leave other pages above the original task root, then return to it. Keep
    # requests distinct from the previous reply so a stale label cannot pass.
    "revisit": ("notifications", "sound", "accessibility", "battery", "apps", "sound", "notifications"),
    "settings": tuple(r for r in ROUTES if r != "assistant" and r not in FILES),
    "files": FILES,
    "all": tuple(ROUTES),
}


# Optional additional evidence. Only these fixed navigation labels and structural
# fields can pass the device-side pipeline. No UI dump, network name, file list or
# application inventory is transferred. Nothing from request text enters the pipeline.
HEADINGS = {
    "wi-fi": "wifi", "bluetooth": "bluetooth", "display &amp; brightness": "display",
    "storage": "storage", "accessibility": "accessibility", "battery saver": "battery",
    "sound": "sound", "notifications": "notifications", "apps": "apps",
    "applications": "apps", "hand tracking": "hands", "hand and body tracking": "hands",
}
TABS = {"downloads": "downloads", "media": "media", "recents": "recents"}
BOUNDS = re.compile(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')


def label_filter(role):
    package = SYSTEM_PANELS[role][0]
    labels = "all apps" if role == "app-list" else "|".join(TABS if role == "files" else HEADINGS)
    selected = """ | grep -F 'selected="true"'""" if role == "files" else ""
    return (r"""uiautomator dump --windows --compressed /proc/self/fd/1 2>/dev/null | tr '<' '\n'"""
            f""" | grep -F 'package="{package}"'""" + selected +
            r""" | grep -iEo 'node index="[0-9]+|(text|content-desc)="(""" + labels +
            r""")"|(selected|clickable)="true"|bounds="\[[0-9,-]+\]\[[0-9,-]+\]"'""")


def observed_page(role, filtered):
    if len(filtered) > 128_000 or "<" in filtered:
        return None
    rows = []
    for node in filtered.split('node index="')[1:]:
        bounds = BOUNDS.findall(node)
        if len(bounds) != 1:
            continue
        labels = set(re.findall(r'(?:text|content-desc)="([^"]+)"', node.lower()))
        label = next(iter(labels)) if len(labels) == 1 else None
        rows.append((tuple(map(int, bounds[0])), label, 'clickable="true"' in node, 'selected="true"' in node))
    if role == "app-list":
        # Android's generic SpaActivity also hosts unrelated panels. Its "All apps"
        # header appears above the scrollable list on the left of the toolbar.
        matches = ["apps" for (x, y, r, b), text, click, _ in rows
                   if text == "all apps" and not click and 0 <= x < 80 and 0 <= y < b < 225 and r > x]
    elif role == "files":
        # Require the selected tab and its selected child label, not a filename.
        matches = []
        for (x, y, r, b), name, clickable, selected in rows:
            if name not in TABS or not clickable or not selected:
                continue
            if any(text == name and sel and not click and x < a < c < r and y < t < d < b
                   for (a, t, c, d), text, click, sel in rows):
                matches.append(TABS[name])
    else:
        # The Quest's left navigation also lists pages that are not active.
        # Only the wide, non-clickable heading above the content pane is evidence.
        sizes = [(r, b) for (x, y, r, b), *_ in rows if x == y == 0 and r > 0 and b > 0]
        if not sizes:
            return None
        width, height = max(sizes, key=lambda size: size[0] * size[1])
        matches = [HEADINGS[name] for (x, y, r, b), name, click, _ in rows
                   if name in HEADINGS and not click and .2 * width < x < .48 * width
                   and .86 * width < r <= width and 0 < y < b < .12 * height]
        if not matches:
            # The hands deep link puts the tracking control first, with no page title.
            matches = ["hands" for (x, y, r, b), name, click, _ in rows
                       if name == "hand and body tracking" and not click and
                       .2 * width < x < .48 * width and .10 * height <= y < b < .20 * height]
    return matches[0] if len(matches) == 1 else None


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
    for role, owner in SYSTEM_PANELS.items():
        if (package, component) == owner:
            return role, key
    return "other", None


class Routes(controls.Controls):
    restoring = None
    window = None

    def focus(self):
        role, key = focus_kind(self.shell("dumpsys", "window", "displays"))
        if role in SYSTEM_PANELS:
            package = SYSTEM_PANELS[role][0]
            system = self.shell("cmd", "package", "list", "packages", "-s", "--user", "0", package)
            if "package:" + package not in system.splitlines():
                raise Blocked("unverified-system-owner")
        return role, key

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
                    self.focus() != self.restoring):
                raise Blocked("return-focus-changed")
        return super().call(*command, **kwargs)

    def idle_level(self):
        if self.shell("am", "get-current-user").strip() != "0":
            raise Blocked("primary-user-required")
        return super().idle_level()

    def bind_panel(self, returning, destination=None):
        role, key = self.focus()
        # System pages are return targets only after our matching Send. A shared
        # settings or file manager activity does not prove which tab is selected.
        if destination is not None and (role, key) != destination:
            raise Blocked("destination-focus")
        if role == "shell" or (returning and role in SYSTEM_PANELS and (role, key) == destination):
            self.restoring = (role, key)
            try:
                self.launch_panel()
            finally:
                self.restoring = None
            self.window = self.require_panel_focus()
        elif role == "assistant" and (not self.window or self.window == key):
            self.window = key
        else:
            raise Blocked("destination-focus" if returning else "unsafe-start-focus")
        return role != "assistant"

    def open_panel(self):
        nodes = self.panel()
        if any(n.get("class") == "android.widget.TextView" and n.get("clickable") == "true"
               and n.get("text") == self.reply for n in nodes):
            raise Blocked("stale-receipt")
        return self.ready_composer(nodes)

    def check_page(self, destination):
        role, _ = destination
        if role in GROUPS["direct"]:
            return role
        # Read only the allowlisted labels. A missing or unsupported tree leaves
        # the deeper page unverified. Do not expose the dump or issue a second request.
        filtered = self.call("shell", label_filter(role), stage="page-metadata", allow_failure=True)
        if self.focus() != destination:
            raise Blocked("destination-changed")
        return observed_page(role, filtered)

    def wifi_to_sound(self, version, digest, original, report, result):
        report["stage"] = "wifi-page"
        wifi = self.focus()
        if wifi[0] != "settings":
            raise Blocked("wifi-focus")
        # Require a stable Wi-Fi content heading twice, not a visible sidebar
        # item. Recheck the installed build before signalling the armed job.
        if self.check_page(wifi) != "wifi":
            raise Blocked("wifi-unconfirmed")
        self.verify_candidate(version, digest)
        if self.focus() != wifi or self.check_page(wifi) != "wifi":
            raise Blocked("wifi-changed")
        result["wifi_verified"] = True
        report["stage"] = "wifi-marker"
        if self.idle_level() != original:
            raise Blocked("level-changed")
        if self.focus() != wifi:
            raise Blocked("wifi-changed")
        # The app expires after 25 s. Leave a margin and never retry a write.
        if self.sent_at is None or time.monotonic() - self.sent_at >= 23:
            raise Blocked("wifi-expired")
        self.call("shell", "run-as", controls.device.ASSISTANT, "touch", "cache/quest-wifi-sound.ready",
                  stage="wifi-marker")
        result["marker_sent"] = True
        self.sent_at = time.monotonic()
        report["stage"] = "sound-activity"
        for _ in range(12):
            time.sleep(0.4)
            sound = self.focus()
            if sound[0] == "sound":
                break
            if sound != wifi:
                raise Blocked("sound-focus")
        else:
            raise Blocked("sound-unconfirmed")
        time.sleep(0.4)
        if self.idle_level() != original:
            raise Blocked("level-changed")
        if self.focus() != sound:
            raise Blocked("sound-changed")
        result["sound_verified"] = True
        report["stage"] = "sound-receipt"
        result["returned_from_shell"] = self.bind_panel(True, sound)
        self.require_reply({self.reply})
        result["accepted"] = True
        result["verified"] = True

    def plan_alerts(self, original, report, result):
        # Opt-in only. Match fixed labels, never log chat or retry on lost focus.
        self.reply = ROUTES["notifications"][1]
        labels = {PLAN_ALERTS, self.reply, PLAN_RESULT}

        def observed():
            return {node.get("text") for node in self.panel() if node.get("text") in labels}

        if observed():
            raise Blocked("stale-plan-evidence")
        self.ask(PLAN_ALERTS, original)
        result["sent"] = True
        report["stage"] = "notifications-page"
        for _ in range(50):
            time.sleep(0.5)
            page = self.focus()
            if page[0] == "notifications":
                break
            if page != ("assistant", self.window):
                raise Blocked("plan-focus-changed")
            if time.monotonic() - self.sent_at >= 45:
                raise Blocked("plan-timeout")
        else:
            raise Blocked("notifications-unconfirmed")
        time.sleep(0.5)
        if self.idle_level() != original or self.focus() != page:
            raise Blocked("notifications-changed")
        result["page_verified"] = True
        report["stage"] = "plan-receipt"
        result["returned_from_shell"] = self.bind_panel(True, page)
        found = observed()
        result.update(request_visible=PLAN_ALERTS in found, plan_completed=PLAN_RESULT in found,
                      accepted=self.reply in found)
        if found != labels:
            raise Blocked("plan-receipt-unconfirmed")
        result["verified"] = True

    def run_routes(self, version, digest, report, route=None, group=None, include_files=False,
                   reserve=0, verify_pages=False, wifi_sound=False, plan_alerts=False):
        if sum([route is not None, group is not None, wifi_sound, plan_alerts]) > 1:
            raise Blocked("multiple-selections")
        if plan_alerts and tuple(map(int, version.split("."))) < (0, 12, 89):
            raise Blocked("settings-tool-build-required")
        names = (("plan-alerts",) if plan_alerts else ("wifi-sound",) if wifi_sound
                 else selection(route, group, include_files))
        report["routes"] = {}
        visits = {}
        for name in names:
            visits[name] = visits.get(name, 0) + 1
            key = name if visits[name] == 1 else f"{name}#{visits[name]}"
            result = report["routes"][key] = {"sent": False, "accepted": False, "verified": False}
            report.update(stage="candidate", route=key)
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
            if plan_alerts:
                self.plan_alerts(original, report, result)
                continue
            phrase, self.reply = ("/check-wifi-sound", ROUTES["sound"][1]) if wifi_sound else ROUTES[name]
            self.ask(phrase, original)
            result["sent"] = True
            report["stage"] = "observe"
            # Allow the OS to hand off focus. No global Back, system taps or second dispatch.
            time.sleep(0.8)
            if wifi_sound:
                self.wifi_to_sound(version, digest, original, report, result)
                continue
            first = self.focus()
            if self.idle_level() != original:
                raise Blocked("level-changed")
            allowed = {"files"} if name in FILES else {"settings"} if name in GROUPS["settings"] else set()
            if name in GROUPS["direct"]:
                allowed.add(name)
            if name == "apps":
                allowed.add("app-list")
            second = self.focus()
            destination = second if second[0] in allowed and first == second else None
            page = None
            if destination:
                role = destination[0]
                result["system_app"] = role if role in ("settings", "files") else "android-settings"
                if role == name:
                    page = name
                elif verify_pages:
                    page = self.check_page(destination)
                    result["observed_page"] = page or "unconfirmed"
            result["returned_from_shell"] = self.bind_panel(True, destination)
            self.require_reply({self.reply})
            result["accepted"] = True
            result["verified"] = ((name == "assistant" and first == second == ("assistant", self.window)
                                   and not result["returned_from_shell"]) or
                                  (destination is not None and page == name and result["returned_from_shell"]))
            if reserve:
                print(key, "verified" if result["verified"] else "accepted", file=sys.stderr, flush=True)
        report["stage"] = "complete"
        report["result"] = "VERIFIED" if all(row["verified"] for row in report["routes"].values()) else "ACCEPTED"
        if any(row.get("observed_page") not in (None, "unconfirmed", key.partition("#")[0])
               for key, row in report["routes"].items()):
            report.update(result="FAIL", failure_stage="wrong-page")


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--job", required=True, choices=[JOB])
    for name in ("adb", "serial", "version", "sha256"):
        parser.add_argument("--" + name, required=True)
    pick = parser.add_mutually_exclusive_group()
    pick.add_argument("--route", choices=tuple(ROUTES))
    pick.add_argument("--plan-alerts", action="store_true",
                      help="Send one fixed indirect navigation request through the existing ChatGPT plan.")
    pick.add_argument("--group", choices=tuple(GROUPS))
    pick.add_argument("--wifi-sound", action="store_true",
                      help="Verify the fixed Wi-Fi to Sound handoff on a supported debug build.")
    parser.add_argument("--include-files", action="store_true", help="Allow opening Files, Downloads or Media.")
    parser.add_argument("--reserve", type=int, default=0, help="Stop before the next route at this battery percentage.")
    parser.add_argument("--verify-pages", action="store_true",
                        help="Check fixed navigation labels filtered on the device.")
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
                                                 args.route, args.group, args.include_files, args.reserve, args.verify_pages,
                                                 args.wifi_sound, args.plan_alerts)
    except Blocked as error:
        report["failure_stage"] = str(error)
    except (Exception, KeyboardInterrupt):
        report["failure_stage"] = "host-interrupted"
    print(json.dumps(report))
    return int(report["result"] == "FAIL")


if __name__ == "__main__":
    raise SystemExit(main())
