"""Run a named Stremio acceptance check or observe its Android playback state."""

import argparse
import json
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET


ASSISTANT = "dev.quest.assistant"
STREMIO = "com.stremio.twod"
PANEL = ASSISTANT + "/.PanelActivity"
REPORT = "files/stremio-playback-check.json"
PLAYBACK_JOBS = ("exact", "earliest-unwatched", "next", "next-season")
JOBS = ("preflight", "panel-readiness", "session-media-setup", "playback-state", *PLAYBACK_JOBS)
COMPOSER = {"class": "android.widget.EditText", "content-desc": "Message"}
NUMBER_FIELDS = (
    "episode_season", "episode_number", "maximum_rankable_streams_seen",
    "maximum_watch_episode_rows_seen", "maximum_explicit_watch_states_seen", "watch_scrolls_attempted",
    "stream_scrolls_attempted", "stream_scrolls_accepted", "stream_page_changes",
    "stream_forward_accepted", "stream_backward_accepted", "lower_rank_changes_on_return",
    "selected_resolution", "selected_seed_count",
    "highest_reported_resolution", "candidates_at_highest_resolution",
    "missing_seed_counts_at_highest_resolution", "highest_reported_seed_count",
    "ties_at_highest_reported_seed_count",
)
FLAG_FIELDS = (
    "active_window_seen", "episode_confirmed", "stream_container_seen",
    "quality_seen", "seed_counts_seen", "unique_ranked_stream_seen",
    "stream_click_attempted", "stream_click_accepted", "player_controls_seen",
    "playback_observed",
)
STAGES = {
    "catalogue", "catalogue-ambiguous", "catalogue-missing", "catalogue-unavailable",
    "catalogue-cancelled", "context-changed", "episode-not-in-catalogue",
    "media-service-unavailable", "launch-episode", "waiting-for-stremio-window",
    "resolve-watch-order", "confirm-episode", "choose-stream", "scan-streams",
    "scroll-streams-forward", "scroll-streams-backward", "select-stream",
    "verify-playback", "playback-observed",
}
SCAN_ISSUES = {
    "rank-unresolved", "duplicate-winner", "changed-winner", "list-changed", "winner-missing",
    "resolution-unavailable", "seed-counts-unavailable", "seed-count-tie", "new-contender",
    "scan-time-budget", "scroll-count-budget", "viewport-did-not-change",
}
# android.media.session.PlaybackState state codes.
PLAYBACK_STATES = {
    0: "idle", 1: "stopped", 2: "paused", 3: "playing", 4: "fast-forwarding",
    5: "rewinding", 6: "buffering", 7: "error", 8: "connecting",
    9: "skipping", 10: "skipping", 11: "skipping",
}


class Blocked(Exception):
    """A fixed failure stage safe to include in the diagnostic output."""


class Quest:
    def __init__(self, adb, serial):
        self.adb = adb
        self.serial = serial

    def call(self, *command, stage, use_serial=True, allow_failure=False):
        target = ["-s", self.serial] if use_serial else []
        try:
            result = subprocess.run(
                [self.adb, *target, *command], capture_output=True, timeout=12,
                encoding="utf-8", errors="replace", check=False,
            )
        except (OSError, subprocess.TimeoutExpired) as error:
            raise Blocked(stage) from error
        if result.returncode and not allow_failure:
            raise Blocked(stage)
        return result.stdout + result.stderr if allow_failure else result.stdout

    def verify_device(self):
        devices = self.call("devices", "-l", stage="adb-devices", use_serial=False)
        entry = next((line.split() for line in devices.splitlines()
                      if line.split()[:1] == [self.serial]), [])
        if len(entry) < 2 or entry[1] != "device":
            raise Blocked("adb-unauthorized" if "unauthorized" in entry else "adb-device-unavailable")
        if "model:Quest_3" not in entry:
            raise Blocked("adb-not-quest-3")

    def verify_candidate(self, version, digest):
        state = self.call("shell", "dumpsys", "package", ASSISTANT, stage="installed-version")
        if re.search(r"^\s+versionName=" + re.escape(version) + r"\s*$", state, re.M) is None:
            raise Blocked("installed-version-mismatch")
        paths = self.call("shell", "pm", "path", ASSISTANT, stage="installed-apk").splitlines()
        if len(paths) != 1 or not re.fullmatch(r"package:/data/app/[-\w/+=~.]+/base\.apk", paths[0]):
            raise Blocked("installed-apk-path")
        actual = self.call("shell", "sha256sum", paths[0][8:], stage="candidate-digest").split()
        if not actual or actual[0].lower() != digest.lower():
            raise Blocked("candidate-digest-mismatch")

    def read_report(self):
        raw = self.call("exec-out", "run-as", ASSISTANT, "cat", REPORT,
                        stage="report-read", allow_failure=True)
        if "No such file or directory" in raw:
            return {}
        try:
            result = json.loads(raw) if len(raw) <= 8192 else None
        except ValueError as error:
            raise Blocked("report-unavailable") from error
        if not isinstance(result, dict) or result.get("schema_version") != 3:
            raise Blocked("report-schema")
        if not re.fullmatch(r"[0-9a-f-]{36}", str(result.get("attempt"))):
            raise Blocked("report-attempt")
        return result

    def observe_playback(self):
        states = []
        confirmed = False
        for sample in range(4):
            dump = self.call("shell", "dumpsys", "media_session", stage="android-media-session")
            state, confirmed = stremio_session_state(dump)
            if not states or states[-1] != state:
                states.append(state)
            if confirmed:
                break
            if sample < 3:
                time.sleep(1.0)
        return {
            "android_stremio_session_states": states,
            "android_playing_session_verified": confirmed,
        }

    def require_panel_focus(self):
        state = self.call("shell", "dumpsys", "window", "displays", stage="assistant-focus")
        main_display = re.split(r"^\s*Display: mDisplayId=", state, flags=re.M)
        if not any(block.startswith("0\n") and re.search(
                r"^\s*mCurrentFocus=Window\{[^\n]+\bdev\.quest\.assistant/\S*PanelActivity\b", block, re.M)
                   for block in main_display):
            raise Blocked("assistant-focus")

    def panel_nodes(self):
        self.require_panel_focus()
        raw = self.call("exec-out", "uiautomator", "dump", "--compressed", "/dev/tty",
                        stage="assistant-hierarchy")
        match = re.search(r"<hierarchy\b[\s\S]+?</hierarchy>", raw)
        if match is None:
            raise Blocked("assistant-hierarchy")
        try:
            root = ET.fromstring(match.group())
        except ET.ParseError as error:
            raise Blocked("assistant-hierarchy") from error
        return [node for node in root.iter("node") if node.get("package") == ASSISTANT]

    @staticmethod
    def control(nodes, **attributes):
        matches = [node for node in nodes if node.get("enabled") == "true"
                   and all(node.get(key) == value for key, value in attributes.items())]
        if len(matches) != 1:
            raise Blocked("assistant-control-not-unique")
        return matches[0]

    def tap_control(self, node):
        match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
        if match is None:
            raise Blocked("assistant-control-bounds")
        left, top, right, bottom = map(int, match.groups())
        if right <= left or bottom <= top:
            raise Blocked("assistant-control-bounds")
        self.require_panel_focus()
        self.call("shell", "input", "-d", "0", "tap", str((left + right)//2),
                  str((top + bottom)//2), stage="assistant-input")

    def launch_panel(self):
        launch = self.call("shell", "am", "start", "-W", "--activity-single-top", "-n", PANEL,
                           stage="assistant-launch")
        if "Error:" in launch:
            raise Blocked("assistant-launch")

    @staticmethod
    def permissions_visible(nodes):
        return any(node.get("resource-id") == "android:id/alertTitle"
                   and node.get("text", "").casefold() == "permissions" for node in nodes)

    def ready_composer(self, nodes):
        if self.permissions_visible(nodes):
            raise Blocked("session-permissions-required")
        field = self.control(nodes, **COMPOSER)
        if field.get("text") not in ("", "Message the selected avatar"):
            raise Blocked("composer-has-draft")
        self.control(nodes, text="Send", clickable="true")
        return field

    def open_panel(self):
        self.launch_panel()
        return self.ready_composer(self.panel_nodes())

    def wait_for_panel(self, inspect):
        for attempt in range(3):
            try:
                return inspect(self.panel_nodes())
            except Blocked:
                if attempt == 2:
                    raise
                time.sleep(0.4)

    def configure_media_session(self):
        self.launch_panel()
        def setup_screen(nodes):
            if not self.permissions_visible(nodes):
                self.ready_composer(nodes)
            return nodes

        nodes = self.wait_for_panel(setup_screen)
        if not self.permissions_visible(nodes):
            self.tap_control(self.control(nodes, text="Permissions", clickable="true"))

        def permission_nodes(nodes):
            if not self.permissions_visible(nodes):
                raise Blocked("assistant-permissions-dialog")
            return nodes

        for label, stage in (("Native tools", "native-tools"), ("Installed apps", "installed-apps")):
            role = {"class": "android.widget.CheckBox", "content-desc": label, "clickable": "true"}
            node = self.wait_for_panel(lambda nodes: self.control(permission_nodes(nodes), **role))
            if node.get("checked") == "false":
                self.tap_control(node)

            def verify_selection(nodes):
                if self.control(permission_nodes(nodes), **role).get("checked") != "true":
                    raise Blocked(f"session-{stage}-not-selected")

            self.wait_for_panel(verify_selection)
        submit = self.control(self.wait_for_panel(permission_nodes),
                              **{"resource-id": "android:id/button1", "clickable": "true"})
        if submit.get("text", "").casefold() != "continue":
            raise Blocked("assistant-continue-control")
        self.tap_control(submit)
        self.wait_for_panel(self.ready_composer)

    def submit(self, phrase):
        field = self.open_panel()
        self.tap_control(field)
        self.control(self.panel_nodes(), **COMPOSER, focused="true")
        self.require_panel_focus()
        # ADB's input tool accepts %s for spaces. Titles are validated before reaching this call.
        self.call("shell", "input", "-d", "0", "text", phrase.replace(" ", "%s"),
                  stage="composer-text-entry")
        nodes = self.panel_nodes()
        if self.control(nodes, **COMPOSER).get("text") != phrase:
            raise Blocked("composer-text-unverified")
        self.tap_control(self.control(nodes, text="Send", clickable="true"))

    def approve_named_playback(self, summary, prior_attempt):
        message = summary + " The action is limited to the selected app and its supported media controls."
        for _ in range(4):
            report = self.read_report()
            if report.get("attempt") != prior_attempt:
                return False  # The app already accepted the request under its existing policy.
            nodes = self.panel_nodes()
            titles = [node.get("text") for node in nodes if node.get("resource-id") == "android:id/alertTitle"]
            if not titles:
                time.sleep(0.5)
                continue
            if titles != ["Approve media navigation?"] or self.control(
                    nodes, **{"resource-id": "android:id/message"}).get("text") != message:
                raise Blocked("unexpected-media-approval")
            approval = self.control(nodes, **{"resource-id": "android:id/button1", "clickable": "true"})
            if approval.get("text", "").casefold() != "approve":
                raise Blocked("media-approval-control")
            self.tap_control(approval)
            return True
        raise Blocked("expected-media-approval")


def redacted(report):
    safe = {key: report[key] for key in NUMBER_FIELDS if type(report.get(key)) is int}
    safe.update({key: report[key] for key in FLAG_FIELDS if type(report.get(key)) is bool})
    if report.get("last_stage") in STAGES:
        safe["last_stage"] = report["last_stage"]
    if report.get("stream_scan") in (
        "not-started", "scanning", "complete", "visible-only", "incomplete", "scroll-actions-unavailable",
    ):
        safe["stream_scan"] = report["stream_scan"]
    if report.get("stream_selection_issue") in SCAN_ISSUES:
        safe["stream_selection_issue"] = report["stream_selection_issue"]
    return safe


def stremio_session_state(dump):
    # AOSP separates session records with blank lines. Report only fixed labels.
    sessions = [block for block in re.split(r"\n[ \t]*\n", dump)
                if re.findall(r"^[ \t]*package=(\S+)[ \t]*$", block, re.M) == [STREMIO]]
    if not sessions:
        recognized = re.search(r"(?im)^[ \t]*(?:MEDIA SESSION SERVICE\b|Sessions Stack\b|package=\S+)", dump)
        return ("no-session" if recognized else "unavailable"), False
    active = [block for block in sessions if re.search(r"^[ \t]*active=true[ \t]*$", block, re.M)]
    if len(active) != 1:
        return ("ambiguous" if active else "inactive"), False
    state = re.search(r"^[ \t]*state=PlaybackState \{state=(\d+), position=(-?\d+),"
                      r" buffered position=-?\d+, speed=(-?\d+(?:\.\d+)?(?:[Ee][+-]?\d+)?),",
                      active[0], re.M)
    if state is None:
        return "state-unreported", False
    code, position, speed = state.groups()
    label = PLAYBACK_STATES.get(int(code), "state-unreported")
    return label, label == "playing" and int(position) > 0 and float(speed) > 0


def check_result(report, job, version, episode, rank):
    kind = "next" if job == "next-season" else job
    if (report.get("request_kind"), report.get("assistant_version"), report.get("stremio_package")) != (
            kind, version, STREMIO):
        return "report-context-mismatch"
    if report.get("episode_confirmed") is not True:
        return report.get("last_stage") if report.get("last_stage") in STAGES else "confirm-episode"
    if (report.get("episode_season"), report.get("episode_number")) != episode:
        return "unexpected-episode"
    if report.get("stream_selection_issue") in SCAN_ISSUES:
        return report["stream_selection_issue"]
    if report.get("stream_scan") != "complete" or not (
        report.get("stream_scrolls_accepted", 0) > 0 and report.get("stream_page_changes", 0) > 0
    ):
        return "compare-all-streams"
    if report.get("stream_click_accepted") is not True:
        return "select-stream"
    if report.get("playback_observed") is not True:
        return "verify-playback"
    if rank is None:
        return "ranking-expectation-unavailable"
    if (report.get("selected_resolution"), report.get("selected_seed_count")) != rank:
        return "unexpected-stream-rank"
    return None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("job", choices=JOBS)
    parser.add_argument("--adb", required=True)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--version")
    parser.add_argument("--apk-sha256")
    parser.add_argument("--permitted-fixture", action="store_true")
    parser.add_argument("--approve-app-session-media", action="store_true",
                        help="Apply the user's fresh consent for Quest Assistant's two local media capabilities.")
    parser.add_argument("--approve-named-playback", action="store_true",
                        help="Apply the user's explicit approval to this one matching app-owned playback prompt.")
    parser.add_argument("--observe", action="store_true", help="Wait for the operator's normal voice request.")
    parser.add_argument("--diagnose", action="store_true",
                        help="Run without an independent expected rank and preserve the failure stage.")
    parser.add_argument("--series")
    parser.add_argument("--expect-episode", nargs=2, type=int, metavar=("SEASON", "EPISODE"))
    parser.add_argument("--previous-episode", nargs=2, type=int, metavar=("SEASON", "EPISODE"))
    parser.add_argument("--expect-rank", nargs=2, type=int, metavar=("RESOLUTION", "SEEDS"))
    args = parser.parse_args()
    playback_job = args.job in PLAYBACK_JOBS
    if not re.fullmatch(r"[A-Za-z0-9._-]+", args.serial):
        parser.error("Use an exact USB serial.")
    check_candidate = args.job != "playback-state" or args.version is not None or args.apk_sha256 is not None
    if check_candidate and not (re.fullmatch(r"\d+\.\d+\.\d+", args.version or "")
                                and re.fullmatch(r"[0-9a-fA-F]{64}", args.apk_sha256 or "")):
        parser.error("Supply the app version and CI APK SHA-256 when checking a candidate.")
    valid_rank = args.expect_rank and args.expect_rank[0] > 0 and args.expect_rank[1] >= 0
    if playback_job and not (args.permitted_fixture and args.expect_episode and min(args.expect_episode) > 0
                             and (valid_rank or args.diagnose and args.expect_rank is None)):
        parser.error("Playback jobs require an operator-approved fixture and expected episode and rank.")
    if args.job == "session-media-setup" and not args.approve_app_session_media:
        parser.error("Session setup requires the user's explicit consent for native tools and installed-app access.")
    if args.approve_named_playback and (not playback_job or args.observe):
        parser.error("Named playback approval applies only to a composer playback job.")
    if args.job in ("exact", "earliest-unwatched") and not re.fullmatch(
            r"[A-Za-z0-9]+(?: [A-Za-z0-9]+)*", args.series or ""):
        parser.error("Supply the permitted fixture's catalogue title using letters, digits and spaces.")
    if args.job in ("next", "next-season") and not (
        args.previous_episode and min(args.previous_episode) > 0
        and (args.expect_episode == [args.previous_episode[0], args.previous_episode[1] + 1]
             if args.job == "next" else
             args.expect_episode == [args.previous_episode[0] + 1, 1])
    ):
        parser.error("Supply the previously verified episode and the expected episode in the requested season.")

    quest = Quest(args.adb, args.serial)
    evidence = {"job": args.job}
    if check_candidate:
        evidence["candidate_version"] = args.version
    try:
        quest.verify_device()
        if check_candidate:
            quest.verify_candidate(args.version, args.apk_sha256)
            evidence["installed_candidate_verified"] = True
        if args.job == "playback-state":
            print(json.dumps({**evidence, **quest.observe_playback(), "result": "OBSERVED"}))
            return 0
        if args.job == "panel-readiness":
            quest.open_panel()
        if args.job == "session-media-setup":
            quest.configure_media_session()
            evidence["native_tools_selected"] = True
            evidence["installed_apps_selected"] = True
            evidence["main_panel_ready"] = True
        if playback_job:
            prior = quest.read_report()
            if prior and prior.get("finished") is not True:
                raise Blocked("another-request-in-progress")
            if args.job in ("next", "next-season") and (
                not prior.get("finished") or not prior.get("playback_observed")
                or prior.get("stremio_package") != STREMIO or prior.get("assistant_version") != args.version
                or [prior.get("episode_season"), prior.get("episode_number")] != args.previous_episode
            ):
                raise Blocked("previous-episode-unverified")
            if args.job == "exact":
                season, episode = args.expect_episode
                phrase = f"Play {args.series} season {season} episode {episode} in Stremio 2D"
                summary = f"Play {args.series} season {season} episode {episode} in Stremio?"
            elif args.job == "earliest-unwatched":
                phrase = f"Play {args.series} in Stremio 2D"
                summary = f"Play the earliest unwatched episode of {args.series} in Stremio?"
            else:
                phrase = "Play the next episode"
                summary = "Play the next episode for the last identified Stremio series?"
            evidence["input"] = "operator-request" if args.observe else "composer"
            if args.observe:
                print("Ready. Issue the named request and approve it in Quest Assistant if prompted.", file=sys.stderr)
            else:
                quest.submit(phrase)
                if args.approve_named_playback:
                    evidence["named_approval_clicked"] = quest.approve_named_playback(summary, prior.get("attempt"))
            deadline = time.monotonic() + 225
            pending = "request-or-approval-not-observed"
            while time.monotonic() < deadline:
                report = quest.read_report()
                if report and report.get("attempt") != prior.get("attempt"):
                    evidence.update(redacted(report))
                    pending = "request-did-not-finish"
                    if report.get("finished") is True:
                        episode = tuple(args.expect_episode)
                        rank = tuple(args.expect_rank) if args.expect_rank else None
                        failed = check_result(report, args.job, args.version, episode, rank)
                        if report.get("stream_click_accepted") is True and (
                                report.get("episode_season"), report.get("episode_number")) == episode:
                            try:
                                evidence.update(quest.observe_playback())
                            except Blocked as error:
                                evidence["android_playing_session_verified"] = False
                                failed = failed or str(error)
                            if not evidence["android_playing_session_verified"]:
                                failed = failed or "device-playback-unverified"
                        if failed:
                            raise Blocked(failed)
                        break
                time.sleep(1.5)
            else:
                raise Blocked(pending)
    except Blocked as error:
        print(json.dumps({**evidence, "result": "FAIL", "failure_stage": str(error)}))
        return 1
    print(json.dumps({**evidence, "result": "PASS"}))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
