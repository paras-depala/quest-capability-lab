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

The case filter matches a substring. Failures show the scenario, virtual time, dispatched actions and last anonymous stage. A nonzero exit means the replay failed or the requested scenario was missing. Source changes invalidate the local cache in assistant/build/replay. A cached run on the original PC took about 0.8 seconds for 62 cases. Compiling changed Kotlin took about six seconds.

## How to use this during development

1. Identify the first missing event. If a decoded turn was rejected before routing, reproduce the decision with synthetic confidence and silence scores. If a dispatched action lacked proof, reproduce the window, clickable owner, state change and timing in FakeStremio.kt. For regressions, keep the preceding successful commands in the same test.
2. Add a named scenario in Replay.kt. Assert the exact action sequence, terminal evidence, expected state, and absence of unwanted effects. Run it before fixing the production code. Use the existing "repeat transport then" cases as examples of retaining one voice session across multiple commands and passing the actual simulated decoder scores through to the voice gate. Keep fixtures minimal and synthetic. Never copy personal text, recordings, provider data, raw device dumps, serial numbers or screenshots.
3. Run the focused case after each edit. Run the entire local suite, observer tests and diff checks before spending a build. Batch related changes. Confirm signing and the full Android suite once, then run the affected fixed jobs and one short wearer check.
4. Keep a redacted checkpoint with build, first-attempt result, verified effects, missing evidence and cleanup. A green simulation cannot close a physical acceptance criterion.

## Reproduce the v0.12.77 subtitle failure

Run `python assistant/scripts/replay-stremio.py --diagnose-pgs`. This diagnostic applies identical success criteria with and without a visible drag handle, across same-window and child-window menus. It opens a menu with a nested PGS format label and six adjustment buttons. The Delay, Size and Vertical offset fields are visible either immediately or after opening. It then changes language twice, closes Subtitles, switches unmarked audio and asks to resume. The numbers and source qualifier are synthetic. No test reads the headset.

The .77 reference passed the four cases with a handle. All four cases without a handle failed. Both sets now run in the default suite. Use the `PGS` filter to also exercise delayed rows, switching between menus, manual dismissal, a changed playback position, short replies and cancellation. A verified menu pause may support an explicit Resume on the same player. The menu must never trigger automatic playback.

## Replay the .78 language and speech failures

Run `python assistant/scripts/replay-stremio.py "Signs and Songs"` to vary the source name independently of the left language in both menu layouts. A partial English source can appear after choosing Japanese. A plain English request must click the unique English language once. If the source stays partial and the selection cannot be proved, the expected outcome is UNVERIFIED.

Run `python assistant/scripts/replay-stremio.py "latency "` to exercise cancelled previews, an invalid high-scoring decode, a clipped action prefix, Stop and long dictation. The mock supplies decoder outcomes. The Quest-only `check-voice-latency.py --stremio-flow` also checks the installed native preview interface using a retired ticket and a fresh one in a separate synthetic process. It measures fixed clips without microphone access.

## Test boundary

The script compiles the production QuietDecoder (with synthetic native returns), StremioRunner, PlayerPlan, PlayerView, PlayerWords, StremioPlayer, MediaConversation, voice gates, retry policy and endpoint directly. The host supplies synthetic Android nodes, an advancing playback clock, virtual Handler, controlled audio state, fixture title and a minimal command adapter. Stubs for unrelated integrations stop on unexpected use. No replay classes enter the APK.

The fixtures cover the observed paired episode controls, single movie action, compact and expanded menus, unmarked sources, alternate disabled state, navigation anchors and nested season tabs. Marked tracks, long pages, delayed owners and injected failures also exercise supported or adverse conditions. The test clock skips real delays. CPU replay time does not predict headset latency.

Use `python assistant/scripts/replay-stremio.py "live "` for the .76 menu regressions. Exercise both a child window and a menu that stays in the player window. Check the effect sequence as well as the final screen. A single selection can change the simulated language or do nothing, and either can dismiss the menu. Without a selected marker the runner must report an unverified request in both cases. The `"latency "` filter checks inference calls and cancellation with simulated native results. Run the unfiltered suite before a signed build.

For a signed candidate, the separate `check-voice-latency.py --stremio` job runs synthetic speech in the actual Quest recognizer. Supply the verified APK, SHA-256, ADB and authorized USB serial using the same flags as the existing latency job, omitting the baseline. It compares fast and full recognition on Audio tracks, Subtitles, English subtitles, Japanese subtitles, Pause and Carry on (IDs 0–5) in quiet and mixed with a second artificial voice. It also checks the independent beam pass for IDs 0–3. The report counts exact typed commands and the subset meeting control thresholds. It does not use the microphone or dispatch actions.

Use `--stremio-flow` with the same candidate arguments to measure the combined recognition and scoring policy. This covers the same six phrases plus "Open audio tracks" (6), descriptive sentences (7–8), a negated request (9) and unrelated speech (10), each clean and with interference. Inspect both the accepted matches and false positives. These synthetic clips bypass real microphone capture, speaker feedback, action dispatch and UI verification.

For an approved hands-free session, start `assistant/scripts/observe-media-check.py --job stremio-voice` with the existing ADB, serial, installed version and SHA-256 flags before speaking. It verifies the candidate, then reads only new allowlisted stages, timings and outcomes for up to three minutes or until Voice Mode stops. It issues no commands to apps. Exit code zero means observation ended. Check the actual effects separately with the wearer.

**Keep the service connected during a live run.** On the tested Quest 3, even a read-only `uiautomator dump --windows` restarted Assistant's accessibility service and cleared its player-to-menu binding. Use just the event observer until the final navigation check completes. Defer hierarchy inspection, including Assistant panel inspection, until no more player commands are expected. If inspection interrupted the test, reopen the player and menu in a fresh run before interpreting a failed Back.

Android service lifecycle, AssistantSession, microphone capture, native transcription accuracy, speaker bleed, TTS, ChatGPT tool calls, actual Stremio accessibility trees and rendered media still require separate verification. Distinguish a recognized phrase, a routed command, an accepted action, confirmed UI state and what the wearer heard or saw.
