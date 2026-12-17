"""Read media volume through Rosie's Menu on an already open, idle Assistant panel."""
import argparse
import importlib.util
import json
from pathlib import Path
import re
import time


spec = importlib.util.spec_from_file_location("controls", Path(__file__).with_name("check-quest-controls.py"))
controls = importlib.util.module_from_spec(spec)
spec.loader.exec_module(controls)
Blocked = controls.Blocked
JOB = "menu-checks"


class Menu(controls.Controls):
    def idle_level(self):
        if self.shell("am", "get-current-user").strip() != "0":
            raise Blocked("primary-user-required")
        keyboard = self.shell("dumpsys", "input_method")
        if re.findall(r"\bmInputShown=(true|false)\b", keyboard) != ["false"]:
            raise Blocked("keyboard-not-hidden")
        return super().idle_level()

    def guard(self, key):
        if self.idle_level() != self.initial:
            raise Blocked("level-changed")
        if self.require_panel_focus() != key:
            raise Blocked("focus-changed")

    def require_panel_touch(self):
        super().require_panel_touch()
        if self.require_panel_focus() != self.window:
            raise Blocked("focus-changed")

    def choose(self, title, label, previous):
        # Horizon can send a dialog coordinate tap to the panel behind it.
        # Use Tab only inside a fresh, identified dialog and confirm focus from the UI tree.
        time.sleep(0.4)
        key = self.require_panel_focus()
        if key in (self.window, previous):
            raise Blocked("dialog-not-open")
        for tabs in range(6):
            self.guard(key)
            nodes = self.panel_nodes()
            if [n.get("text") for n in nodes if n.get("resource-id") == "android:id/alertTitle"] != [title]:
                raise Blocked("unexpected-dialog")
            target = self.control(nodes, **{"class": "android.widget.Button", "text": label, "clickable": "true"})
            if self.require_panel_focus() != key:
                raise Blocked("focus-changed")
            if target.get("focused") == "true":
                if any(n is not target and n.get("focused") == "true" for n in nodes):
                    raise Blocked("ambiguous-focus")
                self.shell("input", "-d", "0", "keyevent", "KEYCODE_ENTER")
                return key
            if tabs == 5:
                raise Blocked("button-not-focused")
            self.shell("input", "-d", "0", "keyevent", "KEYCODE_TAB")

    def run(self, version, digest, report):
        self.verify_candidate(version, digest)
        report["stage"] = "preflight"
        packages = self.shell("cmd", "package", "list", "packages", "-U", "--user", "0", "com.oculus.vrshell")
        self.shell_uid = controls.one(r"^package:com\.oculus\.vrshell uid:([1-9]\d{4})\s*$", packages, "shell-uid")
        packages = self.shell("cmd", "package", "list", "packages", "-U", "--user", "0", controls.device.ASSISTANT)
        uid = controls.one(r"^package:dev\.quest\.assistant uid:([1-9]\d{4})\s*$", packages, "assistant-uid")
        if uid == self.shell_uid:
            raise Blocked("assistant-uid")
        self.initial = self.idle_level()
        self.window = self.require_panel_focus()
        nodes = self.panel()
        if any(n.get("class") == "android.widget.TextView" and n.get("clickable") == "true"
               and n.get("text") == self.initial.reply() for n in nodes):
            raise Blocked("stale-receipt")
        menu = self.control(nodes, **{"content-desc": "Menu", "clickable": "true"})
        self.guard(self.window)
        report["stage"] = "menu"
        self.tap_control(menu)
        key = self.choose("Menu", "Headset controls", self.window)
        report["stage"] = "headset-controls"
        self.choose("Headset controls", "Volume", key)
        report["stage"] = "volume-read"
        self.sent_at = time.monotonic()
        self.reply_uid = uid
        time.sleep(0.4)
        self.require_reply({self.initial.reply()})
        report["volume_verified"] = True
        self.guard(self.window)
        report["level_unchanged"] = True
        report["stage"] = "complete"


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--job", required=True, choices=[JOB])
    for name in ("adb", "serial", "version", "sha256"):
        parser.add_argument("--" + name, required=True)
    args = parser.parse_args()
    report = {"job": JOB, "stage": "candidate", "result": "FAIL"}
    try:
        if not re.fullmatch(r"[A-Za-z0-9]{6,48}", args.serial):
            raise Blocked("usb-serial")
        if not re.fullmatch(r"\d+\.\d+\.\d+", args.version) or not re.fullmatch(r"[a-fA-F0-9]{64}", args.sha256):
            raise Blocked("candidate-identity")
        Menu(args.adb, args.serial).run(args.version, args.sha256, report)
        report["result"] = "PASS"
    except Blocked as error:
        report["failure_stage"] = str(error)
    except (Exception, KeyboardInterrupt):
        report["failure_stage"] = "host-interrupted"
    print(json.dumps(report))
    return int(report["result"] != "PASS")


if __name__ == "__main__":
    raise SystemExit(main())
