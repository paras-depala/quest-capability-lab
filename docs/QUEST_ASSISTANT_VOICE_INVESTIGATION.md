# Faster hands-free speech on Quest 3

17 December 2026 · Investigation of v0.12.79 (101), code `e7e5da8`. The app, microphone settings, 45% local control threshold and plan connection are unchanged. The tests used no paid service or API credits. The headset disconnected before a new model comparison and was left charging. All new speech tests ran locally on a Windows CPU with generated audio.

## Recommendation

Keep Rosie's voice, the verified player controls and the existing ChatGPT connection. Test a shorter second pass on difficult recordings and calibrate the microphone under actual playback. Compare a streaming recogniser in parallel with actions disabled. Judge success by how often the first command works, how long a correct response takes, and whether the show can accidentally trigger actions.

### Why retries matter

In the previous live close test, two low-confidence inputs spent 3.461 and 3.855 seconds on a generic search retry. Neither was recovered. That retry can rescue a search or Stop. It cannot rescue an ordinary subtitle change. The words were not recorded. See [ContinuousVoice](../assistant/app/src/main/java/dev/quest/assistant/ContinuousVoice.kt) and [QuietSpeechCapture](../assistant/app/src/main/java/dev/quest/assistant/QuietSpeechCapture.kt).

Short requests can also trigger a much larger second pass in [QuietDecoder](../assistant/app/src/main/java/dev/quest/assistant/QuietDecoder.kt). On eight PC clips that produced over 500 characters on the first pass, a 448-position retry and a full-context retry recovered **the same five out of eight** on three runs. The median batch time per clip fell from 987.4 ms to 193.6 ms, about 5.1 times faster for this step alone. Both processed the entire recording. The sample was deliberately selected for failures. The Android build also has a 48-token safeguard that the desktop command-line tool does not replicate. This test did not measure the Android search retry described above. The two delays have different causes. If a short retry still needs a full pass, it could make a miss slower. Measure the slowest turns as well as the typical time before adopting it.

For the next trial, distinguish an overlong result from silence. Try 448 positions on short overflows first, keeping the original unprompted fallback for unresolved cases within the existing time budget. Bound search recovery and let Stop and newer turns take priority. Preserve natural YouTube searches, recognition of negation, cancellation, speaker-echo rejection, session ownership, full dictation and verification before reporting success. Never execute a partial transcript.

## What the microphone tests establish

The existing Quest test accepted 20/21 commands in quiet and 11/21 with mixed speech across three runs of seven fixed phrases. It bypassed the microphone. These numbers measure decoder and routing behaviour on repeated clips. They do not measure the wearer's accuracy or the headset's echo cancellation.

[Voice setup](../assistant/app/src/main/java/dev/quest/assistant/VoicePractice.kt) compares two input profiles during practice. [Live capture](../assistant/app/src/main/java/dev/quest/assistant/QuietSpeechCapture.kt) first attempts a third profile, `VOICE_COMMUNICATION`, during playback. Rosie requests echo cancellation when available, but doesn't verify that it took effect. The idle device diagnostics did not establish active processing. [Android recording configurations](https://developer.android.com/reference/android/media/AudioRecordingConfiguration) can distinguish the active source, route and effects. [Meta's audio guide](https://developers.meta.com/vr/documentation/android-apps/platform-audio/) documents separate Android and Horizon mute signals. The current recorder checks only the Android silencing flag. Meta also documents a single default input channel, so there is no basis for assuming we can isolate the wearer using separate microphone channels.

Try the platform [acoustic echo canceller](https://developer.android.com/reference/android/media/audiofx/AcousticEchoCanceler) first. Check its enabled state and measure the outcome. Rosie's own synthesized audio could also serve as a known reference during interruptions. Stremio and YouTube are different. [Capturing another app's playback](https://developer.android.com/media/platform/av-capture) requires system approval and depends on the other app's capture policy. Keep normal operation independent of playback capture. Earphones offer a way to test how much sound leaks from the built-in speakers without recording the show.

[BackgroundVoiceService](../assistant/app/src/main/java/dev/quest/assistant/BackgroundVoiceService.kt) asks the player to reduce volume after at least 18 voiced frames, about 360 ms. Requests are spaced at least eight seconds apart. A short word may be over by then, and [Android audio focus](https://developer.android.com/media/optimize/audio-focus) allows cases where the player will not lower its volume.

### Next wearer test

1. With session consent, run a proposed practice test with actions disabled and a local synthetic dialogue clip. Keep playback level fixed. Compare the three input profiles in quiet and during playback. Where available, compare with already-owned earphones and record the active input route as a category.
2. Check system mute, capture silencing, active echo cancellation and noise suppression, route changes, quiet frames, actual interruptions, and the effect of earlier volume reduction. Do not assume ordinary noise suppression removes a second voice. Avoid stacking effects or changing global volume.
3. Use matched spoken commands, unseen phrasings, show names, negated instructions, Stop over Rosie, and a playback-only interval. Count correct first-try interpretations, false activations and missed commands. Report median and slowest recognition times. Keep only aggregate counts and timings. Never save raw recordings or transcripts. Separately time actions in an authorised live run after the practice comparison.
4. Keep the event observer passive. UI Automator can restart the accessibility service and break an in-progress navigation test.

## Model comparison on the PC

Each row includes 60 requested phrases per condition across two lists and two synthetic voices. A match means the normalized words were correct. This test bypasses Rosie's intent matching and confidence checks. Timing is mean batch wall time per clip on this PC, including loading and file handling. It is not the delay after speech ends on Quest.

| English model and audio context | Quiet | Competing dialogue | Dialogue 12 dB lower | Overlong outputs out of 180 | Mean time |
|---|---:|---:|---:|---:|---:|
| Base Q5, 320 (current short window) | 48 | 43 | 47 | 8 | 133 ms |
| Base Q5, 384 | 51 | 43 | 48 | 3 | 154 ms |
| Base Q5, 448 | 53 | 44 | 50 | 0 | 178 ms |
| Tiny Q5, 512 | 39 | 31 | 43 | 9 | 108 ms |

Moving the first pass from 320 to 448 corrected ten transcripts and lost one, for 147/180 versus 138/180. That trade-off favours testing a selective retry first. Lowering dialogue helped on one list and hurt on the other with the current window. Real speaker isolation remains to be measured.

On the first list only, [Vosk Small US English](https://alphacephei.com/vosk/models) with a fixed vocabulary recognized all 22 short controls in quiet and only 1/22 with competing dialogue. Unrestricted Vosk matched 25/30 and 0/30 respectively, with the longer requests included. Some speech outside the command was intentionally audible throughout the clip. A strict exact match penalizes extra words. A fixed vocabulary would also limit natural phrasing. None of the tested negative clips matched an exact command, which cannot establish the live false activation rate.

### How to repeat the desktop comparison

Use the [official whisper.cpp b5130 CPU release](https://github.com/ggml-org/whisper.cpp/releases/tag/b5130), commit `927cfce34f31707e17f2bff35c349632fb9e2c3a`, matching the project. The [English weights](https://huggingface.co/ggerganov/whisper.cpp/tree/f281eb45af861ab5e5297d23694b7d46e090c02c) were verified against their published digests. Use four CPU threads, greedy single candidate, English, no timestamps, no temperature fallback, non-speech token suppression, no GPU or flash attention, no-speech threshold 0.45 and log probability threshold −0.7. Test the indicated audio contexts. The retry comparator used context 0 for the full pass. Vosk used the [0.3.45 CPU runtime](https://pypi.org/project/vosk/0.3.45/), small-en-us-0.15 and 20 ms chunks, with either open vocabulary or the first eleven commands plus an unknown token.

Generate 16 kHz mono speech with Windows Hazel and Zira, trim quiet edges in 20 ms blocks using 3% of peak block RMS, normalize each speaker to equal RMS and add 300 ms at each end with a two-second minimum. Mix the other voice's final sentence at 1/8 or 1/32 amplitude throughout the recording, repeating the sentence if necessary. Compare lowercase words with punctuation removed and digit 1 normalized to one. The last four sentences in each list are negative examples. The desktop study used 228 unique clips and 1,482 evaluations before the separate retry comparison.

- **Set A** — Audio tracks / Subtitles / English subtitles / Japanese subtitles / Pause / Carry on / Open audio tracks / Resume / Close subtitles / Go back / Stop listening / Play Overlord season one episode one / Play the next episode / Search YouTube for Markiplier / Switch to English subtitles / The audio track sounds great / Do not open subtitles / I use English subtitles sometimes / We arrived just before the rain began.
- **Set B** — Pause the video / Could you pause that / Resume playback / Open subtitles / Close the menu / English audio / Select the first video / Show the controls / Go back ten seconds / Turn subtitles off / Stop everything / Play Invincible season one episode two / I want to watch Overlord season one episode one / Search YouTube for Chinese dragons / Play the second one / He said pause / Please do not change the subtitles / The show has Japanese audio / There was a loud noise and we stopped to listen.

## Streaming recognition and direct speech-to-speech

**Streaming speech recognition** processes sound while the wearer talks. My next candidate for a benchmark is [NVIDIA FastConformer Medium Streaming](https://huggingface.co/nvidia/stt_en_fastconformer_hybrid_medium_streaming_80ms_pc) with 32 million parameters. Its 80 ms figure measures how much future speech it needs. Full response time includes processing and detecting the end of the request. It needs an audited streaming export, feature extraction, [Android inference](https://onnxruntime.ai/docs/get-started/with-mobile.html), model attribution and calibrated confidence. Test on identical clips without dispatching commands. No Quest performance was measured.

[Android's built-in recogniser](https://developer.android.com/reference/android/speech/SpeechRecognizer) offers an availability check for on-device recognition. The default service may send audio to a server and Android discourages continuous use. Only consider an explicitly on-device service for a one-off comparison if the Quest provides it.

[Moonshine Small Streaming](https://moonshine-voice.readthedocs.io/en/stable/moonshine-vs-whisper/) also merits investigation at the weights level. The stock runtime has [a word-confidence issue](https://github.com/moonshine-ai/moonshine/issues/230) and [includes feature extraction code](https://github.com/moonshine-ai/moonshine/blob/v0.1.6/core/third-party/kaldi-native-fbank/csrc/feature-fbank.cc) that conflicts with the project's provenance policy. Do not feed placeholder scores into the existing voice gate.

**Direct speech-to-speech** can help conversational turn-taking. It still needs to separate the wearer from playback, understand the intended action and verify the result. The app already handles common media commands locally. For a silent control like Pause, there is no spoken reply to speed up. Streaming recognition could instead overlap the work of understanding the command with the time spent saying it.

- [GPT-Live and Realtime](https://developers.openai.com/api/docs/guides/voice-agents) support conversational audio and tool workflows. The documented [Sign in with ChatGPT integration](https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference) used here supports Responses. The plan documentation does not establish access to realtime audio through that connection. A hosted speech-to-speech system would also send microphone audio off the headset. [Separate API benefits](https://help.openai.com/en/articles/20001626-api-credits-benefit-for-eligible-chatgpt-subscriptions) exist for certain plans, but require a separate metered integration that is outside this project's rules.
- [Liquid LFM2.5-Audio-1.5B](https://huggingface.co/LiquidAI/LFM2.5-Audio-1.5B) supports local speech-to-speech under the [LFM license](https://www.liquid.ai/lfm-license). Its four [Q4 components](https://huggingface.co/LiquidAI/LFM2.5-Audio-1.5B-GGUF/tree/main) total about 1.08 GB of files. That says nothing about peak memory, battery drain or sustained speed during playback. The model has its own voices. Preserving Rosie and verifying actions would require separate integration tests. Keep this as an optional research path.

## Matched streaming comparison, 17 December

The same 180 generated positive clips and 48 negative clips were run through Vosk Small US English with 20 ms chunks and the two Whisper Base windows. Open-vocabulary Vosk matched 54/180 exactly, including 49/60 quiet, 0/60 with competing speech and 5/60 with quieter competing speech. Whisper matched 138/180 at 320 and 147/180 at 448. Four negative samples briefly produced known command words with the limited vocabulary. Never dispatch a partial result.

For a separate real-time check, 24 synthetic versions of the four microphone prompts were streamed at wall-clock intervals of 20 ms. Open Vosk matched 6/24 with 36 ms median delay after the final sample. Whisper at 320 matched 14/24 with 116 ms and 448 matched 16/24 with 171 ms. The clips contain trailing silence. These desktop results do not predict latency after a wearer stops speaking. Keep the current model. The NVIDIA model remains a separate unmeasured candidate.

## Decision before a build

The next useful hardware comparison is the short retry against full context with the real Android limits, followed by the action-disabled microphone comparison. Keep the existing app and voice until the replacement shows better first-try accuracy, lower long delays and no safety regressions.
