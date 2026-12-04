# Quest 3 Capability Lab · v0.3 Focus 

An engineering diagnostic for the proposed Quest assistant, **not a finished AI assistant**. The 164-test catalogue separates real native/browser observations, local simulations, and manually recorded tests. Do not equate a simulation PASS with device feasibility.

## Build and install

1. Open **Actions → Build Capability Lab**. A push to `main` triggers the workflow. You can also choose Run workflow.
2. After a successful run, download the `quest-capability-lab-apk` artifact and extract `app-debug.apk`.
3. Enable Quest Developer Mode and connect with Meta Quest Developer Hub or ADB. Install with `adb install -r app-debug.apk`.
4. On Quest, launch the Lab under Unknown Sources (the UI label may vary with Horizon OS). Choose a session approval policy. Run individual probes and record actual observations.
5. Export evidence as JSON using the in-app document picker. Inspect before sharing; free-text notes must not contain personal or sensitive information.

The APK is a signed debug Android **2D panel**, not a native OpenXR immersive application. Standard public GitHub-hosted runners do not require a locally installed SDK. The GitHub Actions run is the authority for compilation; a passing build does not certify device behaviour.

## WebXR diagnostic

Download `quest-capability-lab-web`, extract and serve the contents from an HTTPS origin you control (e.g. GitHub Pages if enabled). Open `index.html` in Quest Browser. Use immersive AR/VR, observe the two placeholder avatars and exit through the system UI. The Lab displays XR timing and observed features. Stay stationary during scripted animation; no real room collision avoidance is implemented. The Android WebView does not provide the WebXR path.

To run on a development machine: `python3 make_catalog.py`, `python3 -m http.server 8080 --directory web` (localhost is suitable for local panel testing; headset WebXR requires HTTPS). `node tests/regression.cjs` checks local logic and catalogue integrity. Native build: Java 17, Gradle 8.11.1, SDK 35 / Build Tools 35.0.0; `gradle :app:assembleDebug`.

## Evidence and limits

- `PASS`, `FAIL`, `RESTRICTED`, `UNTESTED` are test outcomes, always interpreted together with source and acceptance criteria. Some tests require manual observations even after an automated probe runs.
- Native panel probes: device/network state, runtime permission grants, mic RMS (foreground only), speech recognition service and explicit test phrase, TTS, camera enumeration, notifications, external browser/settings launch, local persistence, clipboard, file picker, battery and process memory. Speech recognition may contact the OS provider after user approval. No raw audio, camera frames, spatial coordinates or credentials are retained by the Lab.
- Browser XR: feature/session probing, pose presence/movement, hand joints, controller selection, plane/mesh metadata when exposed, limited avatar animation. Full room-aware navigation, spatial anchors and cross-app immersive overlay need a separate Meta/OpenXR/MRUK implementation and headset test.
- Simulated: chat/work routing, independent context, approval policy (every monetary operation individually gated), safe declarative interactions, cooldown, A* on synthetic obstacles. No real purchase, AI requests, agent execution, arbitrary code execution, or provider credentials.
- ChatGPT opens its official site. This is not authorization to use a subscription programmatically, nor proof that ChatGPT reasoning tiers or Work are accessible through third-party APIs. A legitimate integration must be evaluated separately.
- A public repo is not a place for evidence exports or API secrets. Keep those private.

## First run priorities

Device/OS; microphone permission and signal; official ChatGPT launch and return; app switching; scene/camera permission; WebXR immersive AR, controller and hand tracking; two-avatar selection; approval sandbox and evidence export. Record actual OS limitations rather than bypassing them. Native immersive, account integration and background operation are go/no-go questions for the full assistant.

## v0.2 automatic runner

Install the **Quest Capability Lab Auto** APK beside v0.1 (distinct package ID `dev.quest.capabilitylab.autorun`). This avoids replacing the existing diagnostic data when GitHub's ephemeral debug signing keys differ. v0.1 results remain in the original app; export both evidence files separately. Existing A01 observations are not presumed to pass or automatically copied.

Choose a session policy, then tap **Run automatic tests**. The native queue contains 50 eligible local diagnostics, the secure browser queue 51. The allowlist excludes consent-dependent sensor capture, external launches, XR sessions, paid actions and real account operations. Results are saved after every attempt; Stop pauses after the current test, and reopening or restarting a batch skips completed or previously attempted rows. Partial probes are retained as UNTESTED rather than incorrectly claiming success. **Next guided test** cycles through supported interactive checks; unsupported native immersive and provider integration tasks remain in the catalogue. The operator must confirm observed playback, permissions and other physical behavior; the assistant cannot remotely operate the headset. New builds still use CI debug signing: preserve evidence before replacing packages.

## v0.3 Focus follow-up

The separate package `dev.quest.capabilitylab.focus` leaves v0.1/v0.2 and their results intact despite changing CI debug signing keys. Only three actionable native-panel tests are displayed: Z06 (accessibility during another immersive app), I02 and I03 (actual interaction with both simulated approval policy UIs). The HTTPS browser build offers E02/E03/E08/E09, grouped around one XR session. A recorded PASS, FAIL or RESTRICTED disappears from the active queue; UNTESTED stays visible. XR prerequisites can defer dependent checks without marking them failed. The 164-case source catalogue is retained. This build deliberately does not repeat earlier completed tests or pretend to run native SDK/provider features that have not been implemented. Earlier evidence remains in the previous app/export; the new export is separate. No prior personal diagnostic evidence is included in the repository or bundled APK.

The native panel does not prove cross-app 3D overlay coexistence, actual room geometry/camera capture or subscription/Work API integration. Browser XR requires an HTTPS origin (serve the web artifact on an HTTPS host; GitHub Pages must be configured before use). Real native immersive SDK and provider integration remain separate engineering gates.
