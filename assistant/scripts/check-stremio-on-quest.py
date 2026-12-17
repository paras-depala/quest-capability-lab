"""Run one named Stremio acceptance job through the Quest Assistant composer."""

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
JOBS = ("preflight", "panel-readiness", "session-media-setup", "exact",
        "earliest-unwatched", "next", "next-season", "movie")
COMPOSER = {"class": "android.widget.EditText", "content-desc": "Message"}
COMPOSER_HINTS = ("Message the selected avatar", "Message Rosie", "Message Work")
NUMBER_FIELDS = (
    "episode_season", "episode_number", "maximum_rankable_streams_seen",
    "maximum_watch_episode_rows_seen", "maximum_explicit_watch_states_seen", "watch_scrolls_attempted",
    "stream_scrolls_attempted", "stream_scrolls_accepted", "stream_page_changes",
    "stream_forward_accepted", "stream_backward_accepted", "lower_rank_changes_on_return",
    "selected_resolution", "selected_seed_count",
    "highest_reported_resolution", "candidates_at_highest_resolution",
    "missing_seed_counts_at_highest_resolution", "highest_reported_seed_count",
    "ties_at_highest_reported_seed_count", "player_reveals", "player_samples", "player_hidden_samples", "player_max_nodes",
)
FLAG_FIELDS = (
    "spoken_request", "spoken_approval", "model_episode_tool", "movie_confirmed", "model_movie_tool",
    "active_window_seen", "episode_confirmed", "stream_container_seen",
    "quality_seen", "seed_counts_seen", "unique_ranked_stream_seen",
    "stream_click_attempted", "stream_click_accepted", "player_controls_seen",
    "playback_observed", "direct_dispatched", "player_clock_seen", "player_clock_advanced", "player_reveal_accepted",
)
STAGES = {
    "catalogue", "catalogue-ambiguous", "catalogue-missing", "catalogue-unavailable",
    "catalogue-cancelled", "context-changed", "episode-not-in-catalogue",
    "media-service-unavailable", "launch-player", "launch-episode", "waiting-for-stremio-window",
    "resolve-watch-order", "confirm-episode", "choose-stream", "scan-streams",
    "scroll-streams-forward", "scroll-streams-backward", "select-stream",
    "verify-playback", "playback-observed", "movie-stream-ambiguous", "movie-stream-unavailable",
    "movie-stream-not-connected", "movie-stream-empty", "movie-stream-inconsistent", "movie-stream-invalid",
    "movie-stream-incomplete", "movie-stream-cancelled", "movie-stream-unsupported",
}
SCAN_ISSUES = {
    "rank-unresolved", "duplicate-winner", "changed-winner", "list-changed", "winner-missing",
    "resolution-unavailable", "seed-counts-unavailable", "seed-count-tie", "new-contender",
    "scan-time-budget", "scroll-count-budget", "viewport-did-not-change",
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

    def verify_candidate(self, version, digest):
        devices = self.call("devices", "-l", stage="adb-devices", use_serial=False)
        entry = next((line.split() for line in devices.splitlines()
                      if line.split()[:1] == [self.serial]), [])
        if len(entry) < 2 or entry[1] != "device":
            raise Blocked("adb-unauthorized" if "unauthorized" in entry else "adb-device-unavailable")
        if "model:Quest_3" not in entry:
            raise Blocked("adb-not-quest-3")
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

    def verify_playback(self):
        for _ in range(4):
            state = self.call("shell", "dumpsys", "media_session", stage="android-media-session")
            if stremio_session_playing(state):
                return
            time.sleep(1.0)
        raise Blocked("device-playback-unverified")

    def independent_player(self, evidence=None):
        """Observe only package-bound audio and frame timing. Never read pixels or media titles."""
        packages = self.call("shell", "cmd", "package", "list", "packages", "-U", STREMIO,
                             stage="stremio-uid")
        uid = re.search(r"^package:com\.stremio\.twod uid:(\d+)\s*$", packages, re.M)
        if not uid:
            return False
        last = {}
        audio_seen = frame_seen = video_advanced = False
        # Give buffering streams a bounded opportunity to resume. Require two
        # consecutive samples with audio and advancing frames on the same surface.
        for _ in range(12):
            audio = self.call("shell", "dumpsys", "audio", stage="stremio-audio")
            started = stremio_audio(audio, uid.group(1))
            audio_seen |= started
            layers = self.call("shell", "dumpsys", "SurfaceFlinger", "--list", stage="stremio-layers")
            current = {}
            for layer in player_layers(layers):
                latency = self.call("shell", "dumpsys", "SurfaceFlinger", "--latency", "'" + layer + "'",
                                    stage="stremio-frame-timing")
                stamp = latest_frame(latency)
                if stamp:
                    frame_seen = True
                    before = last.get(layer)
                    if before and stamp - before[0] >= 250_000_000:
                        video_advanced = True
                        if started and before[1]:
                            if evidence is not None:
                                evidence.update(audio_started=True, video_timing_seen=True, video_advanced=True)
                            return True
                    current[layer] = (stamp, started)
            if evidence is not None:
                evidence.update(audio_started=audio_seen, video_timing_seen=frame_seen, video_advanced=video_advanced)
            last = current
            time.sleep(1.2)
        return False

    def panel_focus(self):
        state = self.call("shell", "dumpsys", "window", "displays", stage="assistant-focus")
        displays = re.split(r"^\s*Display: mDisplayId=", state, flags=re.M)
        main_display = next((block for block in displays if block.startswith("0\n")), "")
        focus = re.search(r"^\s*mCurrentFocus=Window\{([0-9a-f]+) [^\n]+"
                          r"\bdev\.quest\.assistant/\S*PanelActivity\b", main_display, re.M)
        return focus.group(1) if focus is not None else None

    def require_panel_focus(self):
        window = self.panel_focus()
        if window is None:
            raise Blocked("assistant-focus")
        return window

    def require_panel_touch(self):
        window = self.require_panel_focus()
        state = self.call("shell", "dumpsys", "input", stage="assistant-input-window")
        config = re.search(r"^\s*\d+: name='" + re.escape(window) +
                           r" dev\.quest\.assistant/[^']*PanelActivity', [^\n]*?"
                           r"\bdisplayId=0, inputConfig=([^,\n]+)", state, re.M)
        if config is None:
            raise Blocked("assistant-input-window-unavailable")
        if re.search(r"\b(?:NOT_VISIBLE|NOT_TOUCHABLE|PAUSE_DISPATCHING)\b", config.group(1)):
            raise Blocked("assistant-panel-not-touchable")

    def panel_nodes(self):
        window = self.require_panel_focus()
        for attempt in range(2):
            try:
                nodes = self._read_panel_nodes()
            except Blocked as error:
                if attempt or str(error) != "assistant-hierarchy":
                    raise
                # The Quest may briefly omit the hierarchy when leaving the
                # player. Retry only this read, never an input or approval.
                time.sleep(0.5)
                if self.require_panel_focus() != window:
                    raise Blocked("assistant-focus")
                continue
            if self.require_panel_focus() != window:
                raise Blocked("assistant-focus")
            return nodes

    def _read_panel_nodes(self):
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
        self.require_panel_touch()
        self.call("shell", "input", "-d", "0", "tap", str((left + right)//2),
                  str((top + bottom)//2), stage="assistant-input")

    def launch_panel(self):
        if self.panel_focus() is not None:
            return
        launch = self.call("shell", "am", "start", "-a", "android.intent.action.MAIN",
                           "-c", "android.intent.category.LAUNCHER", "--activity-single-top",
                           "-n", PANEL, stage="assistant-launch")
        if "Error:" in launch:
            raise Blocked("assistant-launch")
        for _ in range(8):
            if self.panel_focus() is not None:
                return
            time.sleep(0.5)
        raise Blocked("assistant-launch-not-foreground")

    @staticmethod
    def permissions_visible(nodes):
        return any(node.get("resource-id") == "android:id/alertTitle"
                   and node.get("text", "").casefold() == "permissions" for node in nodes)

    def ready_composer(self, nodes):
        if self.permissions_visible(nodes):
            raise Blocked("session-permissions-required")
        field = self.control(nodes, **COMPOSER)
        text = field.get("text")
        if text != "" and (text not in COMPOSER_HINTS or field.get("showing-hint") == "false"):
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
            if self.permissions_visible(nodes):
                return nodes, False
            # New panels expose the session state directly. Starting Rosie
            # would activate the microphone, outside this media-only job.
            ready = any(node.get("content-desc") == "Media actions ready" for node in nodes)
            if not ready and any("Start Rosie" in (node.get("text"), node.get("content-desc"))
                                 for node in nodes):
                raise Blocked("session-media-actions-not-enabled")
            self.ready_composer(nodes)
            return nodes, ready

        nodes, ready = self.wait_for_panel(setup_screen)
        if ready:
            return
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
    if report.get("background_lookup") in (
        "not-started", "not-applicable", "not-connected", "ranked", "invalid", "unsupported",
        "inconsistent", "ambiguous", "empty", "unavailable", "cancelled", "incomplete", "dispatch-rejected",
    ):
        safe["background_lookup"] = report["background_lookup"]
    if report.get("stream_scan") in (
        "not-started", "background", "scanning", "complete", "visible-only", "incomplete", "scroll-actions-unavailable",
    ):
        safe["stream_scan"] = report["stream_scan"]
    if report.get("stream_selection_issue") in SCAN_ISSUES:
        safe["stream_selection_issue"] = report["stream_selection_issue"]
    return safe


def player_layers(dump):
    return [s for s in dump.splitlines() if "SurfaceView" in s
            and re.search(r"(?<![\w.])com\.stremio\.twod/", s)
            and re.fullmatch(r"[\w #\[\]()/.:_$+-]{1,256}", s)][:4]


def latest_frame(dump):
    stamps = [int(fields[1]) for line in dump.splitlines() if len(fields := line.split()) == 3
              and re.fullmatch(r"\d{1,19}", fields[1]) and 0 < int(fields[1]) < 2**63 - 1]
    return max(stamps, default=0)


def stremio_audio(dump, uid):
    return any(re.search(r"\b(?:u/pid:" + re.escape(uid) + r"/|uid:\s*" + re.escape(uid) + r"\b)", line)
               and "state:started" in line for line in dump.splitlines())


def stremio_session_playing(dump):
    # Quest prints adjacent sessions without empty lines. Bound every state
    # to its own package, including sessions whose state is missing or invalid.
    sessions = []
    for block in re.split(r"(?m)^[ \t]*package=", dump)[1:]:
        if block.splitlines()[:1] != [STREMIO]:
            continue
        if re.findall(r"^[ \t]*active=(\S+)[ \t]*$", block, re.M) == ["true"]:
            sessions.append(block)
    if len(sessions) != 1:
        return False
    states = re.findall(r"^[ \t]*state=(.*)$", sessions[0], re.M)
    if len(states) != 1:
        return False
    state = re.match(r"PlaybackState \{state=(?:3|PLAYING\(3\)), position=(\d+),"
                     r" buffered position=-?\d+, speed=(\d+(?:\.\d+)?),", states[0])
    return bool(state and int(state[1]) > 0 and float(state[2]) > 0)


WORDINGS = {
    "standard": "Play {series} season {s} episode {e} in Stremio 2D",
    "short": "Play {series} season {s} episode {e}",
    "split-app": "Play {series} Season {s} Episode {e} on Strem U2D.",
    "episode-first": "Could you play episode {e} of season {s} of {series} on Stremio 2D",
    "direct-first": "Play episode {e} of season {s} of {series} on Stremio 2D",
    "season-first": "Play season {s} episode {e} of {series} in Stremio",
    "compact": "Please put on {series} S{s:02d}E{e:02d} in Stream IO",
    "informal": "I wanna watch {series} Season {s} Episode {e}.",
    "indirect": "Would you mind getting {series} season {s} episode {e} going for me",
    "watch": "I want to watch {series} season {s} episode {e}",
    "polite": "Can you put on {series} season {s} episode {e} please",
}


def exact_phrase(wording, series, season, episode):
    return WORDINGS[wording].format(series=series, s=season, e=episode)


def check_result(report, job, version, episode, rank, require_spoken=False):
    kind = "next" if job == "next-season" else job
    if (report.get("request_kind"), report.get("assistant_version"), report.get("stremio_package")) != (
            kind, version, STREMIO):
        return "report-context-mismatch"
    if require_spoken:
        if report.get("spoken_request") is not True:
            return "spoken-request-unverified"
        if report.get("spoken_approval") is not True:
            return "spoken-approval-unverified"
    if job == "movie":
        if report.get("movie_confirmed") is not True:
            return report.get("last_stage") if report.get("last_stage") in STAGES else "confirm-movie"
        if (report.get("stream_scan") != "background" or report.get("player_clock_advanced") is not True
                or report.get("last_stage") != "playback-observed"):
            return "verify-playback"
    elif report.get("episode_confirmed") is not True:
        return report.get("last_stage") if report.get("last_stage") in STAGES else "confirm-episode"
    if (report.get("episode_season"), report.get("episode_number")) != episode:
        return "unexpected-episode"
    if report.get("stream_selection_issue") in SCAN_ISSUES:
        return report["stream_selection_issue"]
    if report.get("stream_scan") == "background":
        if (report.get("direct_dispatched") is not True or report.get("background_lookup") != "ranked"
                or report.get("unique_ranked_stream_seen") is not True
                or report.get("stream_scrolls_attempted") != 0 or report.get("stream_click_attempted") is not False
                or report.get("active_window_seen") is not True):
            return "launch-player"
    elif report.get("stream_scan") != "complete" or not (
        report.get("stream_scrolls_accepted", 0) > 0 and report.get("stream_page_changes", 0) > 0
    ):
        return "compare-all-streams"
    elif report.get("stream_click_accepted") is not True:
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
    parser.add_argument("--version", required=True)
    parser.add_argument("--apk-sha256", required=True)
    parser.add_argument("--permitted-fixture", action="store_true")
    parser.add_argument("--approve-app-session-media", action="store_true",
                        help="Apply the user's fresh consent for Quest Assistant's two local media capabilities.")
    parser.add_argument("--approve-named-playback", action="store_true",
                        help="Apply the user's explicit approval to this one matching app-owned playback prompt.")
    parser.add_argument("--observe", action="store_true", help="Wait for the operator's normal voice request.")
    parser.add_argument("--require-spoken", action="store_true",
                        help="Require a voice request and a spoken decision on this observed playback attempt.")
    parser.add_argument("--diagnose", action="store_true",
                        help="Run without an independent expected rank and preserve the failure stage.")
    parser.add_argument("--series")
    parser.add_argument("--wording", choices=WORDINGS, help="Fixed exact-episode composer wording.")
    parser.add_argument("--expect-route", choices=("local", "model"), help="Verify the playback route in a fresh report.")
    parser.add_argument("--movie-title", help="Permitted film fixture. Letters, digits and spaces only.")
    parser.add_argument("--year", type=int)
    parser.add_argument("--expect-episode", nargs=2, type=int, metavar=("SEASON", "EPISODE"))
    parser.add_argument("--previous-episode", nargs=2, type=int, metavar=("SEASON", "EPISODE"))
    parser.add_argument("--expect-rank", nargs=2, type=int, metavar=("RESOLUTION", "SEEDS"))
    args = parser.parse_args()
    playback_job = args.job not in ("preflight", "panel-readiness", "session-media-setup")
    if not (re.fullmatch(r"[A-Za-z0-9._-]+", args.serial)
            and re.fullmatch(r"\d+\.\d+\.\d+", args.version)
            and re.fullmatch(r"[0-9a-fA-F]{64}", args.apk_sha256)):
        parser.error("Use an exact USB serial, app version and CI APK SHA-256.")
    valid_rank = args.expect_rank and args.expect_rank[0] > 0 and args.expect_rank[1] >= 0
    if args.job == "movie":
        if not re.fullmatch(r"[A-Za-z0-9]+(?: [A-Za-z0-9]+)*", args.movie_title or "") or len(args.movie_title) > 120:
            parser.error("Supply the permitted --movie-title in letters, digits and spaces.")
        if args.year is not None and not 1888 <= args.year <= 2100:
            parser.error("Supply a valid movie year.")
        if args.expect_episode or args.series or args.approve_named_playback or args.observe:
            parser.error("Use the movie composer job only with a pre-authorized session.")
    if playback_job and not (args.permitted_fixture and (args.job == "movie" or args.expect_episode and min(args.expect_episode) > 0)
                             and (valid_rank or args.diagnose and args.expect_rank is None)):
        parser.error("Playback jobs require an operator-approved fixture and expected episode and rank.")
    if args.job == "session-media-setup" and not args.approve_app_session_media:
        parser.error("Session setup requires the user's explicit consent for native tools and installed-app access.")
    if args.wording and (args.job != "exact" or args.observe):
        parser.error("A fixed wording requires an exact composer job.")
    if args.expect_route and args.job not in ("exact", "movie"):
        parser.error("Route checks require an exact episode or movie job.")
    if args.require_spoken and not (playback_job and args.observe):
        parser.error("Spoken decision checks require --observe and a playback job.")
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
    evidence = {"job": args.job, "candidate_version": args.version}
    try:
        quest.verify_candidate(args.version, args.apk_sha256)
        evidence["installed_candidate_verified"] = True
        if args.job == "panel-readiness":
            quest.open_panel()
            quest.require_panel_touch()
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
            if args.job == "movie":
                if STREMIO in quest.call("shell", "ps", "-A", "-o", "NAME", stage="player-idle").split():
                    raise Blocked("player-already-running")
                prefix = "I wanna watch " if args.expect_route == "model" else "Play the movie "
                phrase = prefix + args.movie_title + (f" {args.year}" if args.year else "")
                summary = None
            elif args.job == "exact":
                season, episode = args.expect_episode
                phrase = exact_phrase(args.wording or "standard", args.series, season, episode)
                if not args.observe:
                    evidence["wording"] = args.wording or "standard"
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
                        episode = tuple(args.expect_episode or (None, None))
                        rank = tuple(args.expect_rank) if args.expect_rank else None
                        failed = check_result(report, args.job, args.version, episode, rank, args.require_spoken)
                        route = "model_movie_tool" if args.job == "movie" else "model_episode_tool"
                        if args.expect_route and report.get(route) is not (args.expect_route == "model"):
                            failed = failed or ("movie-route-unverified" if args.job == "movie" else "episode-route-unverified")
                        if (report.get("stream_click_accepted") is True or report.get("direct_dispatched") is True) and (
                                report.get("episode_season"), report.get("episode_number")) == episode:
                            try:
                                quest.verify_playback()
                                evidence["android_playing_session_verified"] = True
                            except Blocked:
                                evidence["android_playing_session_verified"] = False
                            # A PLAYING session can be stale during buffering. Always
                            # corroborate it with concurrent audio and moving frames.
                            try:
                                evidence["independent_audio_video"] = quest.independent_player(evidence)
                            finally:
                                if (args.job == "movie" and report.get("request_kind") == "movie"
                                        and report.get("assistant_version") == args.version
                                        and report.get("stremio_package") == STREMIO
                                        and report.get("spoken_request") is False and report.get("direct_dispatched") is True
                                        and quest.read_report().get("attempt") == report.get("attempt")):
                                    quest.call("shell", "am", "force-stop", STREMIO, stage="close-test-player")
                                    if STREMIO in quest.call("shell", "ps", "-A", "-o", "NAME", stage="player-exit").split():
                                        raise Blocked("close-test-player")
                                    evidence["test_player_closed"] = True
                            if not evidence["independent_audio_video"]:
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
