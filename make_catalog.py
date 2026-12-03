import json
from pathlib import Path
# A reconstructed catalogue; original prior response was only retrievable as category counts.
groups = {
'A': ('ChatGPT & model access', '''
Open ChatGPT in system browser|launchChatGPT|Sign into the official ChatGPT page yourself; verify you can return to the Lab.
Account sign-in and logout|manual|Use the official sign-in UI only; verify logout and reauthentication without exposing credentials.
Subscription allowance authorization|manual|Verify approved Sign in with ChatGPT integration and allowance consent. Browser sign-in alone is not sufficient.
Account entitlement discovery|manual|With an approved integration, confirm the permitted models and allowance for this account.
Instant model request|manual|Complete a real request through an authorized provider; verify the selected model and response.
Medium thinking request|manual|Confirm model and reasoning setting are genuinely accepted by the provider.
High thinking request|manual|Confirm model and reasoning setting are genuinely accepted by the provider.
Extra High thinking request|manual|Confirm provider authorization, actual reasoning setting, and response; never infer access from the UI label.
Chat mode routing|route|Verify chat mode selects conversational routing in the local mock adapter, not real AI.
Work mode routing|route|Verify work mode selects task routing in the local mock adapter, not real AI.
Multi-turn context|context|Verify synthetic conversation context is retained within the session only.
Cancel response|cancel|Cancel a simulated delayed response and verify no late completion is committed.
Quota and error handling|providerErrors|Inject quota and auth failures into mock adapter; verify clear error states and no automatic paid fallback.
Paid fallback approval|money|Verify even a previously approved session cannot approve a new monetary operation automatically.
'''),
'B': ('Voice & audio', '''
Microphone permission|micPermission|Request permission explicitly and inspect the actual granted/denied result.
Microphone signal|micSignal|Measure short live audio input locally; confirm speaking increases the signal. No audio retained.
Speech recognition service|speechSupport|Check speech recognition availability; availability is not transcription success.
Speech-to-text phrase|speech|Say a short phrase and confirm that the returned transcript is correct.
Text-to-speech availability|ttsSupport|Confirm an engine or browser synthesis interface is present.
Text-to-speech playback|tts|Listen to the test phrase and manually verify intelligibility; initialization alone is not playback.
Hands-free wake word|manual|Test local wake word detection with the explicitly permitted session, including false triggers.
Push-to-talk interaction|micSignal|Test microphone start/stop on demand; verify no continuing capture.
Barge-in and interrupt|manual|Interrupt live speech and confirm current playback stops promptly.
Voice in another app|manual|Switch apps and confirm the permitted voice behavior; do not assume background recording is allowed.
Offline voice fallback|manual|Disable network and verify real offline speech recognition and synthesis.
'''),
'C': ('Horizon OS & automation', '''
Device and OS identification|device|Record actual device/OS/API data; browser data is limited to the reported user agent.
Network availability|network|Read network state; online status is not proof of internet access.
Open external browser|launchChatGPT|Verify a user-triggered official browser launch and successful return.
Open device settings|settings|Verify the platform exposes a settings activity or appropriate user-controlled route.
Switch apps and return|lifecycle|Observe actual pause/resume events or browser visibility transitions.
Installed app discovery|manual|Enumerate only permitted package visibility; distinguish limited visibility from a full list.
Launch another installed app|manual|Try an explicitly chosen known package and observe launch; do not bypass OS controls.
Read other app content|manual|Check supported, authorized APIs only. Record OS restriction if none exists.
Interact with other apps|manual|Use only supported APIs and user consent; confirm scope and behavior.
Screen or media projection|manual|Test the official capture consent flow and whether target surfaces are actually captured.
Protected content restriction|manual|Confirm protected surfaces stay protected; do not circumvent DRM or private content.
Clipboard round trip|clipboard|Write and read a disposable marker with explicit consent; this replaces clipboard contents.
Create file|file|Create an export using the platform picker or browser download; verify the file exists.
Open file|openFile|Select a harmless text file and verify the reported file metadata.
Notification permission|notifications|Inspect/request permission without posting background notifications automatically.
Notification delivery|notify|Send one explicit test notification and verify it appears.
Deep link handling|manual|Test documented deep links on target apps; record exact resolved destinations.
PC-connected operation|manual|Compare ADB/PC-connected privileges versus standalone behavior; never count PC-only as Quest-only.
'''),
'D': ('Avatars & multitasking', '''
Chat avatar selection|avatar|Select chat avatar in the local dashboard and verify the active mode changes.
Work avatar selection|avatar|Select work avatar in the local dashboard and verify the active mode changes.
Both avatars visible in immersive space|xr|Enter XR and observe both placeholders; this probe is WebXR, not a native overlay.
Avatar follows local interaction|xr|Aim and select an avatar; confirm the selection pulse and mode change.
Avatar idle animation|xr|Observe the local placeholder bob/idle movement.
Avatar patrol movement|xr|Observe limited scripted movement; no room collision claim.
Switch modes during a task|route|Confirm independent mode routing for a mock task.
Persist panel while using another panel|manual|Open another Horizon panel; observe actual simultaneous panel behavior.
Avatar visible over other immersive apps|manual|Switch to a separate immersive app and verify supported coexistence. Do not assume overlay privilege.
Summon/dismiss avatar|manual|Test app-local summon and dismissal, then independently test any supported OS-wide mechanism.
Avatar interaction cooldown|cooldown|Trigger a harmless local simulated reaction and verify cooldown enforcement.
Recover after task switch|lifecycle|Switch away and return; confirm the Lab records lifecycle transitions and retains state.
'''),
'E': ('Room awareness & movement', '''
Spatial data permission|scenePermission|Request declared scene permission in the native Lab; grant does not prove room data access.
Immersive AR support|xrSupport|Query actual WebXR immersive-ar session support; native SDK remains a separate test.
Start passthrough XR session|xr|Enter immersive-ar and observe actual passthrough with the placeholders.
Viewer head pose|xr|Enter XR; verify sampled viewer pose is present and changes when the head moves.
Floor/reference space|xr|Inspect whether local-floor reference space is granted; do not treat local space as floor.
Room planes|xr|Inspect plane count if WebXR exposes detectedPlanes; native MRUK room classification remains separate.
Room mesh|xr|Inspect detectedMeshes if exposed; absence is not proof that native MRUK is unavailable.
Hand-tracking joints|xr|Use tracked hands; inspect observed hand joint poses, not just feature strings.
Controller input|xr|Use controller trigger and verify select events and controller pose/input sources.
Passthrough camera enumeration|cameras|Inspect visible camera metadata with user permission; this does not obtain camera frames.
Room capture and classified furniture|manual|Use official native MRUK sample and verify floor/wall/furniture labels with consent.
Spatial anchor persistence|manual|Create an anchor, restart the app and compare placement relative to physical room.
Obstacle avoidance algorithm|path|Run deterministic A* grid simulation; simulated only, not physical collision avoidance.
Actual physical collision and occlusion|manual|Use native MRUK collision mesh and depth; verify the avatar avoids geometry and is occluded correctly.
Room change and relocalization|manual|Change physical room or tracking origin and verify safe relocalization.
Safe avatar movement envelope|manual|Verify physical boundaries, no dangerous prompts, stop motion on tracking loss, and safe distance from user.
'''),
'F': ('Interaction extensibility', '''
Custom event schema|rules|Validate a local interaction rule with trigger, action and cooldown fields.
Register interaction|rules|Add an allowed local rule without rebuilding the app; verify it validates.
Invoke reaction|rules|Invoke the rule and verify the simulated event result.
Cooldown enforcement|cooldown|Confirm repeated interaction is rejected until cooldown expires.
Invalid action rejection|rules|Reject unrecognized or privileged action types.
Malformed rule rejection|rules|Reject malformed input with an actionable error.
Persistent configuration|storage|Store/reload a synthetic marker without reading unrelated user files.
Reset interaction settings|rules|Reset the local editor to default; verify no other data is deleted.
Animation import|manual|Load a real local GLB animation using native SDK; confirm playback and fallback.
Gesture mapping|xr|Observe controller/hand select in XR; custom gesture recognition requires native integration.
Event routing|route|Verify chat/work routing for an event using the local adapter.
Multiple interaction rules|rules|Validate local configuration; verify separate event keys avoid unintended cross-triggering.
Permission boundary for rules|money|Ensure local rules cannot authorize payments or invoke external commands.
Versioned rule migration|manual|Load old rules into a newer build; verify migration/rollback with no data loss.
Asset replacement|manual|Replace a placeholder with a compatible model and verify visual rendering.
Extension isolation|manual|Test malformed/native extensions in an isolated environment; no arbitrary-code execution in this Lab.
'''),
'G': ('Development environment', '''
Open local editor|editor|Edit harmless interaction JSON and validate it in the Lab editor.
Save draft|editor|Save local rule draft and reload from app storage.
Syntax validation|rules|Verify JSON syntax and allowed schema; no shell or arbitrary JavaScript execution.
Run sandboxed logic|rules|Execute only whitelisted interaction event actions.
Export code/config|file|Export the local diagnostic and rule state to a user-selected location.
Import source/config|openFile|Select a text file through the official picker; native probe reports metadata only.
Local project creation|manual|Verify project folder creation via supported scoped storage or connected development tooling.
Git checkout|manual|Test an explicitly authorized repository through supported client or PC tooling.
Git changes/diff|manual|Edit a test repository and inspect diff without automatic commit.
Commit and push|manual|With explicit authorization, commit/push to a disposable test repository.
Dependency installation|manual|Build a harmless sample using documented tooling; record PC/Quest-only boundary.
Local compiler|manual|Compile a trivial real program on the actual Quest without a PC if supported.
Android build|manual|Build the native APK with the documented PC/CI toolchain; record toolchain environment.
APK install|manual|Install the debug APK via approved sideloading and record device evidence.
Logcat/debugger|manual|Collect logs through authorized ADB; mark as PC-connected.
Testing automation|manual|Run the packaged host tests and compare against device results.
Rollback development change|manual|Restore a previous APK/config with preserved evidence and explicit consent.
'''),
'H': ('Self-improvement & change control', '''
Propose a change|change|Generate a local deterministic change proposal with scope and no actual code installation.
Preview change|change|Display proposal before applying it.
Approve or reject change|policy|Verify approval is required for a mock sensitive action under the selected session mode.
Apply safe config change|rules|Validate and save a harmless interaction configuration explicitly.
Run regression checks|regression|Execute local policy, routing, schema and pathfinding tests.
Compare before and after|change|Inspect a deterministic diff of a local proposal.
Undo config change|change|Run a reversible in-memory change and verify restored baseline.
Recover failed change|providerErrors|Inject a controlled failure and confirm no unapproved fallback.
Native code update|manual|Build, sign and sideload an explicit reviewed new version; no silent installation.
Unattended change restriction|money|Confirm mock monetary operations cannot self-approve; native self-modification remains disabled.
'''),
'I': ('Permissions, security & autonomy', '''
Ask session permission at launch|policy|Verify session choice is explicitly selected; default is ask every time and resets on reopening.
Ask for every non-monetary operation|policy|Verify selected per-action mode requires approval for a normal mock operation.
Optional approvals for non-monetary actions|policy|Verify selected session mode allows ordinary simulated operations unless user requests approval.
Money approval on every operation|money|Test two separate monetary actions; each must require fresh approval.
Reject unknown or privileged action|policy|Verify unknown actions are blocked; no shell, root or OS bypass.
Permission inspector|permissions|Report actual native permission grant states or browser capability states.
Mic denied gracefully|micPermission|Deny microphone permission and verify capture cannot proceed.
Scene denied gracefully|scenePermission|Deny spatial permission and verify no room access is attempted.
Camera permission|cameraPermission|Request camera permission explicitly; no frames captured.
Notification permission denied|notifications|Deny notifications and verify the app does not silently post them.
Session expiration|policy|Confirm session approvals are not persisted between openings.
Credential handling|manual|Verify an approved provider flow never exposes passwords, session cookies or raw tokens to Lab logs.
Sensitive data export control|file|Explicitly export diagnostic JSON; confirm user controls destination and no raw audio/camera/room data included.
Memory deletion|storage|Verify deleting the synthetic marker does not affect unrelated data.
Network opt-in|network|Inspect connectivity; verify no network operation is triggered by a local probe.
Audit trail|audit|Record actual test ID, timestamp, execution environment, and status transitions.
Cancel pending operation|cancel|Cancel a mock delayed operation and confirm no late completion.
Recover from denied approval|policy|Verify denying a mock action never executes it.
No implicit privileged access|policy|Verify unknown actions fail closed; native OS restrictions must be tested separately.
Export redaction and review|audit|Inspect log content; verify credential-shaped keys are redacted and no raw sensor data is retained.
'''),
'J': ('Memory & dual-avatar coordination', '''
Conversation context per session|context|Verify synthetic in-session context remains available to chat routing.
Independent chat/work routes|route|Verify route selection explicitly distinguishes the two avatars.
Share selected context between modes|context|Share only a synthetic context field explicitly in the test.
No accidental cross-mode overwrite|context|Verify separate per-mode state is isolated.
Persist user preferences|storage|Store a synthetic preference and read it back.
Forget saved preference|storage|Delete the synthetic preference and verify it cannot be read.
Session reset|policy|Verify approval selection resets on reopening, unlike saved test evidence.
Task handoff between modes|route|Verify deterministic simulated handoff; real assistant task integration requires authorization.
Concurrent task conflict|cancel|Verify local cancellation prevents stale completion; real concurrency needs a provider.
Avatar mode continuity|avatar|Switch between modes and confirm visible active-state changes.
Restore saved results|storage|Confirm saved diagnostic evidence survives reload (check manually after reopen).
Memory inspection and export|file|Export local evidence and inspect for synthetic context only, not unrelated account memory.
End-to-end ChatGPT memory|manual|Verify approved account memory integration and user consent; Lab storage is not ChatGPT memory.
'''),
'K': ('Performance', '''
Browser frame cadence|frames|Measure foreground requestAnimationFrame cadence; not actual immersive compositor frame rate.
XR frame timing|xr|Record observed XR frame interval and sample count; report tracking and dropped cadence separately.
Battery and thermal state|battery|Read current battery percentage/temperature or supported browser battery API; no long-run claim.
Memory footprint|memory|Read native process PSS or supported browser heap metric; distinguish different metrics.
Local operation latency|regression|Time the deterministic local tests; does not measure AI latency.
Long-duration endurance|manual|Run headset session for at least 30 minutes; compare start/end battery, temperature and stability.
'''),
'Z': ('End-to-end acceptance', '''
Launch and choose session policy|policy|Confirm session choice on launch; verify denied operation and fresh monetary approval.
Quest-only ChatGPT chat|manual|Using approved authorization, start a real voice/text chat without a PC.
Work task through avatar|manual|Start a real authorized task through the work avatar and observe results.
Two avatars in mixed reality|xr|Observe both placeholders and select them in XR; full native behavior still requires native validation.
Room-aware walking|manual|Walk the avatar safely in actual scanned space with collision avoidance and tracking loss behavior.
Switch apps while assistant remains accessible|manual|Test panel coexistence and separate immersive apps; record restricted cases.
Custom interaction and recovery|rules|Run a safe local rule, confirm cooldown, and validate reset; actual avatar animation requires immersive integration.
Development workflow|manual|Edit, validate, build, install, inspect and rollback a real sample with clearly labeled environment.
Permission refusal|policy|Deny a normal mock action and verify no execution; separately refuse real runtime permissions.
Money gate|money|Confirm every mock paid operation requires unique approval and no transaction occurs.
Export and reproduce evidence|file|Export results, inspect evidence, reproduce a test, and compare environment labels.
''')}
rows=[]
for group,(title,lines) in groups.items():
    for i,line in enumerate(lines.strip().splitlines(),1):
        name,probe,acceptance=line.split('|',2)
        rows.append(dict(id=f'{group}{i:02d}',group=group,category=title,name=name,probe=probe,acceptance=acceptance))
base=Path(__file__).parent
(base/'web/catalog.js').write_text('globalThis.LAB_CATALOG = '+json.dumps(rows,ensure_ascii=False,indent=2)+';\n')
(base/'web/catalog.json').write_text(json.dumps(rows,ensure_ascii=False,indent=2)+'\n')
print(len(rows), {g:sum(r['group']==g for r in rows) for g in groups})
