# Fast Stremio tests

Run from the repository root. No headset, Gradle, APK, network, keys, GPU, downloads or app installation required. The script uses the locally installed JDK (17+) and Kotlin 2.1 compiler. On Windows it also finds IntelliJ IDEA's bundled tools. Elsewhere set JAVA_HOME and KOTLIN_HOME if necessary.

```text
python assistant/scripts/replay-stremio.py
python assistant/scripts/replay-stremio.py "Japanese then English"
python assistant/scripts/replay-stremio.py "transport repeated"
python assistant/scripts/replay-stremio.py "repeat transport then"
python -m unittest discover -s assistant/tests
git diff --check
```

The case filter matches a substring. Failures show the scenario, virtual time, dispatched actions and last anonymous stage. A nonzero exit means the replay failed or the requested scenario was missing. Source changes invalidate the local cache in assistant/build/replay. A cached run on the original PC took 0.76 seconds for 52 cases. Compiling changed Kotlin took about six seconds.

## How to use this during development

1. Identify the first missing event. If a decoded turn was rejected before routing, reproduce the decision with synthetic confidence and silence scores. If a dispatched action lacked proof, reproduce the window, clickable owner, state change and timing in FakeStremio.kt. For regressions, keep the preceding successful commands in the same test.
2. Add a named scenario in Replay.kt. Assert the exact action sequence, terminal evidence, expected state, and absence of unwanted effects. Run it before fixing the production code. Use the existing "repeat transport then" cases as examples of retaining one voice session across multiple commands and passing the actual simulated decoder scores through to the voice gate. Keep fixtures minimal and synthetic. Never copy personal text, recordings, provider data, raw device dumps, serial numbers or screenshots.
3. Run the focused case after each edit. Run the entire local suite, observer tests and diff checks before spending a build. Batch related changes. Confirm signing and the full Android suite once, then run the affected fixed jobs and one short wearer check.
4. Keep a redacted checkpoint with build, first-attempt result, verified effects, missing evidence and cleanup. A green simulation cannot close a physical acceptance criterion.

## Test boundary

The script compiles the production StremioRunner, PlayerPlan, PlayerView, PlayerWords, StremioPlayer, MediaConversation, voice gates, retry policy and endpoint directly. The host supplies synthetic Android nodes, an advancing playback clock, virtual Handler, controlled audio state, fixture title and a minimal command adapter. Stubs for unrelated integrations stop on unexpected use. No replay classes enter the APK.

The fixtures cover the observed paired episode controls, single movie action, compact and expanded menus, unmarked sources, alternate disabled state, navigation anchors and nested season tabs. Marked tracks, long pages, delayed owners and injected failures also exercise supported or adverse conditions. The test clock skips real delays. CPU replay time does not predict headset latency.

Android service lifecycle, AssistantSession, microphone capture, native transcription accuracy, speaker bleed, TTS, ChatGPT tool calls, actual Stremio accessibility trees and rendered media still require separate verification. Distinguish a recognized phrase, a routed command, an accepted action, confirmed UI state and what the wearer heard or saw.
