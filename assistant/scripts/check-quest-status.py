"""Check the fixed set of local reads and guidance without using the microphone."""
import argparse
import importlib.util
import json
from pathlib import Path
import re


spec = importlib.util.spec_from_file_location("controls", Path(__file__).with_name("check-quest-controls.py"))
controls = importlib.util.module_from_spec(spec)
spec.loader.exec_module(controls)
Blocked = controls.Blocked
one = controls.one
JOB = "status-checks"


def network_reply(state):
    active = one(r"Active default network:\s*(\d+)", state, "network-id")
    lines = [line for line in state.splitlines() if "network{" + active + "}" in line and "Transports:" in line]
    if len(lines) != 1 or "WIFI" not in lines[0] or "VPN" in lines[0].split("Capabilities:")[0]:
        raise Blocked("wifi-reference-unavailable")
    if all(re.search(r"\b" + flag + r"\b", lines[0]) for flag in ("INTERNET", "VALIDATED")):
        return "Online over Wi-Fi."
    if "CAPTIVE_PORTAL" in lines[0]:
        return "Network sign-in required."
    return "Connected to Wi-Fi. Internet access unconfirmed."


def storage_replies(kib):
    # Small allocations can straddle a rounding boundary during the test.
    size = kib * 1024
    if size < 1_000_000_000:
        return {f"{size // 1_000_000} MB free."}
    return {f"{(size + delta) / 1e9:.1f} GB free." for delta in (-1_000_000, 0, 1_000_000)}


class Status(controls.Controls):
    def brightness(self):
        mode = self.shell("settings", "get", "system", "screen_brightness_mode").strip()
        if mode == "1":
            return {"Automatic brightness is on."}
        raw = int(self.shell("settings", "get", "system", "screen_brightness").strip())
        if mode != "0" or not 1 <= raw <= 255:
            raise Blocked("brightness-reference")
        return {f"Brightness is {((raw - 1) * 100 + 127) // 254} percent."}

    def space(self):
        free = int(self.shell("df", "-k", "/data").strip().splitlines()[-1].split()[3])
        return storage_replies(free)

    def online(self):
        return {network_reply(self.shell("dumpsys", "connectivity"))}

    def charging(self):
        status = one(r"^[ \t]*status:\s*(\d+)\s*$", self.shell("dumpsys", "battery"), "battery")
        label = {"2": "charging", "3": "not charging", "4": "not charging", "5": "fully charged"}.get(status)
        if not label:
            raise Blocked("charging-reference")
        return {f"The headset is {label}."}

    def summary(self):
        return {f"{self.battery_reply()} {space} {network}" for space in self.space() for network in self.online()}

    def check_status(self, version, digest, results):
        self.verify_candidate(version, digest)
        if self.shell("am", "get-current-user").strip() != "0":
            raise Blocked("primary-user-required")
        packages = self.shell("cmd", "package", "list", "packages", "-U", "--user", "0", "com.oculus.vrshell")
        self.shell_uid = one(r"^package:com\.oculus\.vrshell uid:([1-9]\d{4})\s*$", packages, "shell-uid")
        original = self.idle_level()
        self.launch_panel()
        self.window = self.require_panel_focus()
        jobs = (
            ("charging", "Is it charging", self.charging),
            ("brightness", "What is my brightness", self.brightness),
            ("output", "Where is my audio going", lambda: {"Media is set to headset speakers."}),
            ("wifi", "Is WiFi on", self.online),
            ("storage", "How much space is left", self.space),
            ("internet", "Am I online", self.online),
            ("summary", "Quest status", self.summary),
            ("recenter-help", "Recenter my view", lambda: {"Open Quick Controls in Navigator and choose Reset view."}),
            ("passthrough-help", "Turn on passthrough",
             lambda: {"In Navigator, open Quick Controls and choose See your surroundings."}),
            ("power-help", "Restart the Quest", lambda: {"Use the headset’s power button for the power menu."}),
        )
        for name, phrase, reference in jobs:
            results[name] = "checking"
            self.ask(phrase, original)
            try:
                self.require_reply(reference())
                results[name] = "PASS"
            except Blocked as error:
                if str(error) not in ("reply-unconfirmed", "wifi-reference-unavailable", "network-id",
                                      "charging-reference", "brightness-reference"):
                    raise
                results[name] = str(error)
            if self.idle_level() != original:
                raise Blocked("level-changed")


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--job", required=True, choices=[JOB])
    for name in ("adb", "serial", "version", "sha256"):
        parser.add_argument("--" + name, required=True)
    args = parser.parse_args()
    report = {"job": JOB, "result": "FAIL", "checks": {}}
    try:
        if not re.fullmatch(r"[A-Za-z0-9]{6,48}", args.serial):
            raise Blocked("usb-serial")
        if not re.fullmatch(r"\d+\.\d+\.\d+", args.version) or not re.fullmatch(r"[a-fA-F0-9]{64}", args.sha256):
            raise Blocked("candidate-identity")
        Status(args.adb, args.serial).check_status(args.version, args.sha256, report["checks"])
        if all(value == "PASS" for value in report["checks"].values()):
            report["result"] = "PASS"
    except Blocked as error:
        report["failure_stage"] = str(error)
    except (Exception, KeyboardInterrupt):
        report["failure_stage"] = "host-interrupted"
    print(json.dumps(report))
    return int(report["result"] != "PASS")


if __name__ == "__main__":
    raise SystemExit(main())
