"""Check the exact signed APKs for upload, without printing signing material."""

from pathlib import Path
import re
import subprocess
import sys
import zipfile


APK_DIR = Path(__file__).resolve().parents[1] / "app/build/outputs/apk"
REQUIRED = (
    "assets/quiet-speech/model.bin",
    "assets/rosie/mini.onnx",
    "assets/rosie/rosie.f32",
    "lib/arm64-v8a/libquestquiet.so",
    "lib/arm64-v8a/libquestvoice.so",
    "lib/arm64-v8a/libspake2.so",
)
DEBUG_MARKERS = (
    b"Ldev/quest/assistant/SyntheticVoiceCheck;",
    b"Ldev/quest/assistant/SpeechMuteCheck;",
    b"Ldev/quest/assistant/PanelLayoutCheck;",
    b"Ldev/quest/assistant/SpeechTiming;",
    b"/check-room-avatars",
    b"/check-wifi-sound",
    b"quest-wifi-sound.ready",
)


def inspect_apk(tools, apk, debug):
    def run(tool, *args):
        result = subprocess.run([tools / tool, *args], capture_output=True, text=True)
        if result.returncode:
            raise SystemExit(f"{apk.name}: {tool} failed")
        return result.stdout

    signature = run("apksigner", "verify", "--verbose", "--print-certs", apk)
    signers = re.findall(r"certificate SHA-256 digest: ([0-9a-fA-F]{64})", signature)
    if len(signers) != 1 or "Verified using v3 scheme (APK Signature Scheme v3): true" not in signature:
        raise SystemExit(f"{apk.name}: expected a single valid v3 signer")

    info = run("aapt", "dump", "badging", apk)
    version = re.search(r"package: name='dev\.quest\.assistant' versionCode='(\d+)' versionName='([^']+)'", info)
    if not version or ("application-debuggable" in info) != debug:
        raise SystemExit(f"{apk.name}: unexpected app ID, version or debug flag")
    manifest = run("aapt", "dump", "xmltree", apk, "AndroidManifest.xml")
    if ("E: instrumentation " in manifest) != debug or "shizuku" in manifest.lower():
        raise SystemExit(f"{apk.name}: unexpected instrumentation or provider")

    with zipfile.ZipFile(apk) as archive:
        for entry in REQUIRED:
            if not archive.getinfo(entry).file_size:
                raise SystemExit(f"{apk.name}: empty {entry}")
        found = set()
        for name in archive.namelist():
            if re.fullmatch(r"classes\d*\.dex", name):
                dex = archive.read(name)
                if b"Lrikka/shizuku/" in dex:
                    raise SystemExit(f"{apk.name}: obsolete device control dependency")
                found.update(marker for marker in DEBUG_MARKERS if marker in dex)
        if found != (set(DEBUG_MARKERS) if debug else set()):
            raise SystemExit(f"{apk.name}: diagnostic code isolation failed")

    return version.groups(), signers[0]


if __name__ == "__main__":
    tools = Path(sys.argv[1])
    diagnostic = inspect_apk(tools, APK_DIR / "debug/app-debug.apk", True)
    daily = inspect_apk(tools, APK_DIR / "release/app-release.apk", False)
    if diagnostic != daily:
        raise SystemExit("The diagnostic and daily APKs differ in version or signer")
    print("Both APKs passed signature, version, asset and diagnostic isolation checks.")
