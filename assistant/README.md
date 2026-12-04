# Quest Assistant v0.3

A native, standalone Quest 3 / Quest 3S assistant. This is the actual application, not another diagnostic lab. Separate package ID: dev.quest.assistant. Earlier labs and evidence are untouched.

## Use

1. Download the quest-assistant-apk artifact from the Build Quest Assistant workflow and extract app-debug.apk. Sideload it using the same developer-mode procedure as the earlier labs.
2. Open **Quest Assistant**. Choose session approvals and optional microphone, room geometry, offline speech and local history permissions.
3. Choose **Account / models → Continue with ChatGPT**, sign in directly with OpenAI in the browser, and grant plan usage if offered. Return to the app and read the connection status. The browser callback only confirms the redirect, not verification. Model discovery runs automatically after successful plan authorization. In Account / models, open **Manage plan usage and credits**, disable credit use for this app in ChatGPT Settings → Usage → App limits, then return and confirm it is disabled. Choose a model if desired or use the first account-catalogue model. If discovery fails, retry discovery rather than repeating sign-in. No API key, card, or paid fallback is available. If OpenAI does not grant plan use or the quota runs out, the app stops requests.
4. Type a message or press **Speak** and review the transcript before Send. Blue Chat and orange Work specialist share the selected account and local conversation history. The Work specialist produces text deliverables, plans and code; Save last answer writes a user-approved text document. The actual ChatGPT Work product can be opened through **Open ChatGPT** and selected in the official UI; this app does not impersonate Work, access the account's existing conversations/memory/projects, or execute arbitrary shell commands.
5. Press **Enter room**. Select either 3D avatar using controller or pinch to open the corresponding conversation window. The spatial controls allow repositioning, real room data loading, and returning to windowed mode. Use Settings for Stationary / Follow / Patrol and adjustable Wave / Pulse / None reactions and cooldown. Stationary is default. Experimental short-step motion requires real current-room geometry, is stopped on missing room/permission/tracking, checks floor support and raycast clearance, and is not certified collision avoidance. Do not follow avatars physically.
6. During a separate fully immersive game, use Quest's system interface to reopen the 2D Quest Assistant panel, subject to OS focus/overlay support. Do not expect freestanding avatars to render in another exclusive immersive app.

## Privacy and authorization

Based on OpenAI's documented open-source Sign in with ChatGPT flow:
https://developers.openai.com/siwc/token-sharing-open-source/sign-in
https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference
https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations

A loopback-only browser callback uses fresh OAuth state, nonce, PKCE S256 and per-install host ID. ID token signature, issuer, audience, expiry and nonce are validated before saving identity. Android Keystore encrypts separate account records and local history. Tokens never go into the repo, logs, or WebViews. Network destinations are restricted to official OpenAI HTTPS endpoints. Inference uses only consented ChatGPT-plan OAuth access tokens, the account model catalogue, streaming Responses with store:false, explicit input history, and no retry or alternate paid API path. The app cannot independently verify provider-side paid-credit settings; user confirmation is mandatory each app session, account switch or reconnection. Provider eligibility and limits still apply. The actual loopback sign-in and model inference have not been tested on the Quest.

The microphone is push-to-talk via native Android SpeechRecognizer, using on-device recognition where available; the optional OS speech provider may process audio online only after separate consent. No paid audio API. The app's offline TTS uses an installed voice, if available. Full duplex, wake word, background voice, proactive autonomy, persistent physical anchors, and system-wide 3D overlays are not implemented. No camera access or room geometry is transmitted by the app. Local history can be cleared or not persisted. No autonomous external or financial actions are implemented.

## Build

Java 17, Android SDK 35, Gradle 8.13, AGP 8.11.1, Kotlin 2.1.0, Meta Spatial SDK 0.15.0. Run gradle -p assistant :app:testDebugUnitTest :app:assembleDebug :app:lintDebug. Build uses CI debug signing; replacing future APKs may require stable signing or uninstalling, which deletes local data. Earlier native renderer has been exercised on Quest; new application runtime, account connection and speech need actual first-use verification. No paid API usage is required for compilation.

## v0.2 changes

The callback no longer claims that sign-in is complete before token exchange, identity verification and encrypted storage. Setup distinguishes identity, plan permission, credit confirmation and model discovery. A failed send retains the composer draft. The windowed interface has a responsive sidebar/menu, separate message bubbles, searchable local recents, rename/delete, and official ChatGPT browser links. The old single local conversation migrates into a thread. Local chats cannot retrieve official account conversations, projects, GPTs, Sites or Images. Browser permissions and billing controls apply independently. Real Quest sign-in and rendering still require headset testing.

## v0.3 — private MCP pilot

See ../quest-mcp/README.md for Cloudflare and OAuth setup. The panel has a Quest bridge button. Enter the DEVICE_KEY and explicitly enable a 10-minute visible-panel session. It polls every five seconds with TLS and does not persist the key. Each command needs a separate local approval and one-time server claim. Allowed commands display a message, select the local Chat or Work mode, or start the Android browser intent for one of three fixed sites. No background service, capture, camera, microphone, accessibility, input injection, arbitrary links, shell or purchase operations. Leaving the visible panel or disconnecting stops the local session. Actual device operation and Cloudflare/OAuth interoperability require live testing.
