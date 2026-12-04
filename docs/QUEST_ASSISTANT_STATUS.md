# Quest Assistant development checkpoint

Updated 2026-12-04. Last application release: v0.11.0, code commit `6491515a77b77a898d1e59531e81e37aa9571a30`. [CI run 47297570622](https://github.com/paras-depala/quest-capability-lab/actions/runs/47297570622) completed successfully. This is compile/unit-test/lint/package evidence, not proof of runtime media navigation. The completion contract in this directory is the source of acceptance IDs. Update this checkpoint each coherent implementation cycle.

## v0.12.1 acceptance entry point

The user supplied an on-device result showing that an Acceptance Checks request reached installed-app discovery. The new candidate opens the checklist directly from the panel's **Checks** button, local Voice Mode, or an exact “Open Acceptance Checks” message in the composer. The composer handles the command before any AI or device-tool request. The installed-app tool also gives the in-app location if it receives the checklist name from another request. The installed version and the input path that produced the user's result are unconfirmed.

Code commit `aa7db4793610d6d199574369b6a85b39005e3172` is **CI_PASS**. Unit tests cover command recognition without account access and reject uncertain or busy voice turns. Android lint, APK assembly and signing passed, with the same signing certificate as v0.11.0 and v0.12.0. On Quest, install v0.12.1 and open **Checks** next to **Media** to start the checklist. Physical verification is pending. [Workflow 47305668563](https://github.com/paras-depala/quest-capability-lab/actions/runs/47305668563) · [Signed APK artifact](https://github.com/paras-depala/quest-capability-lab/actions/runs/47305668563/artifacts/15826687518)

## v0.12.0 voice candidate

Working branch `codex/quest-voice-runtime`, based on `d7b8055`. Candidate code commit `cf3c5c6743e2f9ed8cf657717e180c0a4cb1a4a5` is **CI_PASS**. GitHub Actions ran JVM unit tests, Android lint, APK assembly, native SPAKE2 verification and Android ARM64 preflight. The signed APK was uploaded with the same SHA-256 signing certificate fingerprint as v0.11.0 (`4a52c898855fdad9c74c3aaaf143962027f6ff2a107374f19ca5f569c988169e`). [Workflow 47303219573](https://github.com/paras-depala/quest-capability-lab/actions/runs/47303219573) · [Signed APK artifact](https://github.com/paras-depala/quest-capability-lab/actions/runs/47303219573/artifacts/15823989436)

The first candidate, `a8350ff`, failed lint on the status notification permission check. Commit `d585d7d` requests notification access when background voice is enabled and gates notifications on the grant. Its workflow passed before the task-bound playback approval change. [First workflow run](https://github.com/paras-depala/quest-capability-lab/actions/runs/47301948321) · [Permission fix workflow](https://github.com/paras-depala/quest-capability-lab/actions/runs/47302647444)

Physical acceptance is pending. The user reported the headset was connected. The private connector status read requested reauthentication, so this session obtained no authenticated device status. Install the signed candidate through the usual user-approved update and say “Open acceptance checks.” Export the observations through the system picker when ready.

| Criterion | Status | Scope and outstanding evidence |
|---|---|---|
| VOICE-02 | IMPLEMENTED | Background voice is a separate in-process opt-in. The panel starts Android's typed microphone foreground service after the OS grant while focused. The service yields to the panel and immersive assistant room, uses the existing serialized offline recorder, and ends on revocation, screen-off, task removal or the 30-minute deadline. Wake activates local status and avatar selection for 45 seconds. Sleep returns to wake-only detection, and Stop listening releases the background microphone. Verify microphone delivery, wake and spoken results separately in adjacent apps and in a separate immersive app. Record firmware, mic indicator, release, and any audio silencing. [Android microphone foreground service rules](https://developer.android.com/develop/background-work/services/fgs/service-types#microphone) |
| UX-02, DEV-03 | IMPLEMENTED (partial) | Exact foreground commands select Chat or Work and launch or search supported native media apps with the existing permission and confirmation settings. Literal media requests work before account setup. Launcher acceptance and navigation results use separate evidence. Foreground setup, richer settings and background launches remain open. |
| VOICE-01, SAFE-01 | IMPLEMENTED (partial) | Stop everything routes during local speech, model work and app navigation. Pending media approvals read the specific request before arming a decision. Media cancellation records the effects observed or dispatched before stopping. Verify echo, simultaneous media audio, latency, loss of target and cancellation during both the spoken prompt and actual task on the headset. |
| MEDIA-04, NAV-01 | IMPLEMENTED (partial) | Pause and Resume are exact local commands in an awake background voice session with the optional media service connected and an active supported player. Ask mode reads the specific app and operation and accepts a short-lived decision for that package, window and permission context. Stop or a target or permission change clears the decision. Unique safe controls and player indicators must agree before dispatch. The same package and window must expose the opposite control for the assistant to report the new player state. Verify with actual YouTube, Stremio and Netflix builds, including ambiguous or missing nodes and target loss. Next episode, subtitles and browser media controls remain open. |
| QA-02 | IMPLEMENTED (initial) | Say “Open acceptance checks” or use the navigation menu. The checklist speaks each step, records local app events separately from explicit pass/fail/skip observations, and exports redacted text through the system picker on request. Grouped checks cover approval, wake and sleep, adjacent and immersive apps, media, cancellation and the existing Vision consent flow. Complete the device checklist on this candidate. |

### Next actionable implementation

Run the headset checklist on the signed candidate. Record Horizon OS and app versions. Verify whether the supported apps expose a unique playback control and a state change, and collect the four separate immersive observations in the checklist. Use the results to extend Stremio title and season/episode selection in the existing bounded navigator, with an exact episode match and no automatic stream choice.

### Account and Work route review

- `ACCT-02` remains blocked for in-app ChatGPT history, Projects and memory through the current plan token-sharing route. OpenAI documents client-supplied context, disabled response storage and unsupported hosted connectors for this preview. The official ChatGPT browser handoff and private MCP route remain available. [OpenAI plan token-sharing limitations](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations)
- `WORK-01` remains partial. The Android app can open official Codex, and this checkout demonstrates the repository-to-CI portion of the development workflow. OpenAI documents Codex Cloud as a signed-in workflow and the separate app-server as a local stdio integration with local thread history. The Android candidate has no authenticated cloud-task submission or status integration. [Codex Cloud](https://developers.openai.com/codex/cloud) · [Codex app-server with plan access](https://developers.openai.com/siwc/token-sharing-open-source/codex-app-server)

## Baseline evidence and next checks

| Area | Status | Evidence / outstanding work |
|---|---|---|
| COST-01, ACCT-01 | IMPLEMENTED / partial device evidence | Existing plan text and image requests have worked; no API-key or paid fallback in code. User attestation of disabled credit use is not a live billing check. Verify model tiers and quota failure behavior. |
| ACCT-02, WORK-01 | NOT_STARTED / partial infrastructure | Official site links and private MCP bridge; local Chat/Work personas are not official history/Work. Review official supported integration. |
| UX-01, DEV-01, DEV-02 | IMPLEMENTED / partial device evidence | Allow all, targeted installed app tools; on-device wireless ADB pairing/connection automated except required OS consent/code. User reported setup worked; independently confirm exact close operation and fresh-session/revocation. |
| UX-02, VOICE-01 | IMPLEMENTED / partial device evidence | Local speech mode, interruption/approval/voice navigation exist; assess complete hands-free flow, latency, false activation and recovery. |
| VOICE-02, VOICE-03 | NOT_STARTED / partial | Activity-lifecycle voice implementation; design one consented foreground mic owner and test actual cross-app behavior. No unverified promise of in-game voice. |
| AVATAR-01, AVATAR-02 | IMPLEMENTED / partial device evidence | Native lab avatars, MR geometry/interaction and 2D coexistence observed; real persistent anchors, robust movement, voice switch require verification. |
| AVATAR-03 | BLOCKED_PLATFORM (simultaneous independent immersive apps) | User reported YouTube became a 2D window; a separate immersive game did not coexist with the avatars. Do not claim overlay support. Validate supported fallback. |
| VISION-01 | DEVICE_PASS for captured YouTube panel only | User reported actual description of YouTube Home, tabs and thumbnails after v0.10.0. Retain behavior. Full immersive capture not established. |
| VISION-02 | BLOCKED_EXTERNAL / unverified | User asked to move on without modifying existing capture. Revisit only with new permission and supported evidence. |
| MEDIA-01, MEDIA-02, MEDIA-03 | CI_PASS for initial native pilot only | v0.11.0 green. Accessibility setup/native packages and literal search/play implemented. Test actual controls on headset. Stremio episode/stream and Netflix web still missing. |
| MEDIA-04, NAV-01 | NOT_STARTED / pilot partial | General scoped navigation, safe scroll and playback controls needed; avoid guessed coordinates and broad shell. |
| WORK-02 | IMPLEMENTED / partial | GitHub connector and Actions workflow are working; persistent agent handoff now established via AGENTS.md. No self-updating app or on-device IDE yet. |
| MEMORY-01 | IMPLEMENTED / partial | Encrypted history/account preferences and shared local persona chats; verify data handling, useful memory, official account boundaries. |
| MCP-01 | CI_PASS / partial | The bridge and its workflow match the last passing bridge run. The live status read required reauthentication on this candidate session. Validate authenticated status, approvals, expiry, and disconnect with the headset connected. [Bridge workflow 47252273186](https://github.com/paras-depala/quest-capability-lab/actions/runs/47252273186) |
| SAFE-01, QA-01 | CI_PASS / partial | Unit coverage and green signed build path; more lifecycle, privacy and real-device negative tests. |
| QA-02 | NOT_STARTED | Create voice-guided in-app acceptance suite with local evidence and grouped device checks. |

## First autonomous implementation slice
1. Inspect v0.11.0 test reports and current voice/permission lifecycles. Audit whether media navigation can run and report after the main panel loses focus, and ensure Stop is actually reachable.
2. Implement the unified voice command/session architecture incrementally, with a consented foreground microphone service feasibility check and a clear single-owner lifecycle. Preserve the existing usable voice mode if firmware rejects the new path.
3. Add a small voice-guided headset acceptance panel covering media service availability, YouTube search/play, Stremio search, spoken stop, app switching, and current working regressions. Collect local result flags and sanitized diagnostic stages; export only by user action. Batch hardware questions.
4. Continue next feasible acceptance slices without asking for routine architecture approval. Use actual CI results, not estimates. Stop/notify on required user-only grant, inability to access repo, spending risk or when only platform-blocked work remains.

## Billing and external dependencies
No separately billed AI or audio calls. Existing authorized plan only, paid credits disabled by user. No new Chinese third-party packages. No paid GitHub/Cloudflare resources, additional billing settings or new secrets without explicit approval. Stable signed APK updates retain identity. User must install and grant Android permissions manually; no unattended headset access is available.
