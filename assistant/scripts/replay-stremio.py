"""Compile the Android-free replay target locally, then reuse it until inputs change."""
from pathlib import Path
import hashlib
import os
import shutil
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app/src/main/java/dev/quest/assistant"
SOURCES = """StremioRunner PlayerPlan PlayerView PlayerWords StremioPlayer StremioEpisodes
QuestCommand QuestControl QuestSettingsTool QuestVolume QuestBrightness RoomSelection RoomVoiceState ReplySpeech SpeechFrame
MediaRules MediaLaunch YouTubeSidebar YouTubeSidebarSeek YouTubeBrowse YouTubeUi YouTubeAdGate MediaConversation PanelResizeRequest StreamRecovery QuietTranscript ContinuousVoice BackgroundVoiceWindow
ForegroundRequest PanelRoute VoiceTurnRouter VoiceUiWords ApprovalWords AbortWords QuietEndpoint QuietDecoder SpeechMuteGate SpeechMediaMute""".split()


def tools():
    # IntelliJ ships a matching Java runtime and an offline Kotlin compiler.
    ideas = sorted((Path(os.getenv("ProgramFiles", "C:/Program Files")) / "JetBrains").glob("IntelliJ IDEA*"), reverse=True)
    homes = [Path(os.environ["KOTLIN_HOME"])] if os.getenv("KOTLIN_HOME") else []
    if shutil.which("kotlinc"):
        homes.append(Path(shutil.which("kotlinc")).resolve().parents[1])
    homes.extend(idea / "plugins/Kotlin/kotlinc" for idea in ideas)
    home = next((h for h in homes if (h / "lib/kotlin-compiler.jar").is_file()), None)
    java = [Path(os.environ["JAVA_HOME"]) / "bin/java"] if os.getenv("JAVA_HOME") else []
    java.extend(idea / "jbr/bin/java" for idea in ideas)
    exe = next((shutil.which(str(p)) for p in java if shutil.which(str(p))), None) or shutil.which("java")
    if not exe or not home:
        raise SystemExit("Use an installed JDK 17+ and Kotlin 2.1 compiler, or set JAVA_HOME and KOTLIN_HOME.")
    return exe, home


def main():
    started = time.monotonic()
    java, home = tools()
    files = [MAIN / (name + ".kt") for name in SOURCES] + sorted((ROOT / "replay").glob("*.kt"))
    out = ROOT / "build/replay"
    out.mkdir(exist_ok=True, parents=True)
    jar = out / "player.jar"
    stamp = out / "inputs.sha256"
    digest = hashlib.sha256(str((java, home, (home/"lib/kotlin-compiler.jar").stat().st_mtime_ns)).encode())
    for file in files + [Path(__file__)]:
        digest.update(file.name.encode())
        digest.update(file.read_bytes())
    key = digest.hexdigest()
    if not jar.exists() or not stamp.exists() or stamp.read_text() != key:
        print("Compiling production Stremio and voice logic locally", flush=True)
        subprocess.run([java, "-Xmx1g", "-cp", str(home / "lib/*"),
                        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-kotlin-home", str(home),
                        "-jvm-target", "17", "-language-version", "2.1", "-no-reflect",
                        *map(str, files), "-d", str(jar)], check=True)
        stamp.write_text(key)
        print(f"Compile took {time.monotonic()-started:.2f}s", flush=True)
    before = time.monotonic()
    cp = os.pathsep.join([str(jar), str(home / "lib/kotlin-stdlib.jar")])
    result = subprocess.run([java, "-cp", cp, "dev.quest.assistant.ReplayKt", *sys.argv[1:]])
    print(f"Replay process took {time.monotonic()-before:.2f}s")
    return result.returncode


if __name__ == "__main__":
    try:
        sys.exit(main())
    except subprocess.CalledProcessError as exc:
        sys.exit(exc.returncode)
