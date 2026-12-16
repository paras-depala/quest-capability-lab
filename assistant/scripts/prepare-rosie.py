"""Fetch only immutable, checked Rosie assets. No remote code or pickle loads."""
from hashlib import sha256
from pathlib import Path
import subprocess
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1] / "build/offline-speech"
ASSETS = ROOT / "assets/rosie"
REV = "c02725660cea441db4c383af69f1f26f5cd00947"
MODEL = "https://huggingface.co/KittenML/kitten-tts-mini-0.8/resolve/" + REV + "/"
ORT = "https://raw.githubusercontent.com/microsoft/onnxruntime/v1.23.2/"


def verify(data, digest):
    if sha256(data).hexdigest() != digest:
        raise ValueError("Rosie asset digest mismatch")


def fetch(url, dest, digest):
    if dest.is_file() and sha256(dest.read_bytes()).hexdigest() == digest:
        return
    temp = dest.with_suffix(".part")
    try:
        subprocess.run(["curl", "--fail", "--location", "--retry", "3", "--max-time", "300",
                        "--proto", "=https", "--proto-redir", "=https", "-o", str(temp), url], check=True)
        verify(temp.read_bytes(), digest)
        temp.replace(dest)
    finally:
        temp.unlink(missing_ok=True)


def main():
    ASSETS.mkdir(parents=True, exist_ok=True)
    fetch(MODEL + "kitten_tts_mini_v0_8.onnx", ASSETS / "mini.onnx",
          "0f5bbae4fc4800c98dbc544a87ecfa79510de2fb8222db30d12e5bfe9177df91")
    profiles = ROOT / "kitten-profiles.npz"
    fetch(MODEL + "voices.npz", profiles,
          "40ad2638952b77b7b2f30127e2608e169fc69dd256b53bd8aaa3409a33193c42")
    # Rosie is expr-voice-4-f in the pinned config. Only package that style.
    with ZipFile(profiles) as z:
        profile = z.read("expr-voice-4-f.npy")
    data = profile[128:]
    if not profile.startswith(b"\x93NUMPY\x01\x00v\x00") or len(data) != 400 * 256 * 4:
        raise ValueError("Unexpected voice profile layout")
    verify(data, "05cbcece857d3c2e0b188977933b67ebecbc589d45e3c63c31e27fc71e381b88")
    (ASSETS / "rosie.f32").write_bytes(data)
    fetch("https://www.apache.org/licenses/LICENSE-2.0.txt", ASSETS / "Apache-2.0.txt",
          "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30")
    fetch(ORT + "LICENSE", ASSETS / "ONNX-Runtime-LICENSE.txt",
          "2f07c72751aed99790b8a4869cf2311df85a860b22ded05fa22803587a48922c")
    fetch(ORT + "ThirdPartyNotices.txt", ASSETS / "ONNX-Runtime-ThirdPartyNotices.txt",
          "e9e90971a8e75a9a8ac0c6412e29c1202d079998389915aa485f46c816c3b4cc")
    (ASSETS / "NOTICE.txt").write_text(
        "KittenML Kitten TTS Mini 0.8, Apache License 2.0, StyleTTS 2 architecture.\n"
        "https://huggingface.co/KittenML/kitten-tts-mini-0.8/tree/" + REV + "\n"
        "Unmodified ONNX model. Rosie style extracted from voices.npz to raw little-endian floats.\n"
        "Microsoft ONNX Runtime Android 1.23.2 (MIT), https://github.com/microsoft/onnxruntime\n"
        "English pronunciation via the bundled CMU Flite engine. See quiet-speech/FLITE-LICENSE.txt.\n",
        encoding="utf-8")


if __name__ == "__main__":
    main()
