#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
dir="$root/build/offline-speech"
src="$dir/whisper.cpp"
assets="$dir/assets/quiet-speech"
revision=927cfce34f31707e17f2bff35c349632fb9e2c3a
model_revision=f281eb45af861ab5e5297d23694b7d46e090c02c
model_sha=c77c5766f1cef09b6b7d47f21b546cbddd4157886b3b5d6d4f709e91e66c7c2b
mkdir -p "$dir" "$assets"
if [ ! -d "$src/.git" ]; then
    mkdir -p "$src"
    git -C "$src" init -q
fi
git -C "$src" -c protocol.file.allow=never fetch --no-tags --depth=1 https://github.com/ggml-org/whisper.cpp.git "$revision"
git -C "$src" checkout --detach --force "$revision"
test "$(git -C "$src" rev-parse HEAD)" = "$revision"
git -C "$src" clean -fdx
if ! printf '%s  %s\n' "$model_sha" "$assets/model.bin" | sha256sum --check --status; then
    tmp="$assets/model.bin.tmp"
    trap 'rm -f "$tmp"' EXIT
    curl --fail --location --retry 3 --connect-timeout 20 --max-time 300 --proto '=https' --proto-redir '=https' \
      "https://huggingface.co/ggerganov/whisper.cpp/resolve/$model_revision/ggml-tiny.en-q5_1.bin" -o "$tmp"
    printf '%s  %s\n' "$model_sha" "$tmp" | sha256sum --check
    mv "$tmp" "$assets/model.bin"
fi
test "$(wc -c < "$assets/model.bin")" -eq 32166155
cp "$src/LICENSE" "$assets/WHISPER-CPP-LICENSE.txt"
if [ -f "$src/ggml/LICENSE" ]; then cp "$src/ggml/LICENSE" "$assets/GGML-LICENSE.txt";fi
cat > "$assets/MODEL-NOTICE.txt" <<'NOTICE'
OpenAI Whisper tiny.en, MIT License, converted to GGML and quantized by the
official whisper.cpp model repository. Copyright (c) 2022 OpenAI.
https://github.com/openai/whisper
https://huggingface.co/ggerganov/whisper.cpp
Model SHA256: c77c5766f1cef09b6b7d47f21b546cbddd4157886b3b5d6d4f709e91e66c7c2b
The MIT license text in WHISPER-CPP-LICENSE.txt also describes the model's
license terms, with the OpenAI copyright attribution above.
NOTICE
# CMU Flite v2.2, including its English SLT voice. Build only from this revision.
flite="$dir/flite"
flite_revision=e9e2e37c329dbe98bfeb27a1828ef9a71fa84f88
mkdir -p "$flite"
if [ ! -d "$flite/.git" ]; then git -C "$flite" init -q; fi
git -C "$flite" -c protocol.file.allow=never fetch --no-tags --depth=1 https://github.com/festvox/flite.git "$flite_revision"
git -C "$flite" checkout --detach "$flite_revision"
test "$(git -C "$flite" rev-parse HEAD)" = "$flite_revision"
test -z "$(git -C "$flite" status --porcelain --untracked-files=all)"
cp "$flite/COPYING" "$assets/FLITE-LICENSE.txt"
echo "Pinned offline recognition and synthesis sources and English models verified."
