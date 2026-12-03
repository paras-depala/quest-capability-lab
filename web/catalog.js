globalThis.LAB_CATALOG = [
  {
    "id": "A01",
    "group": "A",
    "category": "ChatGPT & model access",
    "name": "Open ChatGPT in system browser",
    "probe": "launchChatGPT",
    "acceptance": "Sign into the official ChatGPT page yourself; verify you can return to the Lab."
  },
  {
    "id": "A02",
    "group": "A",
    "category": "ChatGPT & model access",
    "name": "Account sign-in and logout",
    "probe": "manual",
    "acceptance": "Use the official sign-in UI only; verify logout and reauthentication without exposing credentials."
  },
  {
    "id": "A03",
    "group": "A",
    "category": "ChatGPT & model access",
    "name": "Subscription allowance authorization",
    "probe": "manual",
    "acceptance": "Verify approved Sign in with ChatGPT integration and allowance consent. Browser sign-in alone is not sufficient."
  },
  {
    "id": "A04",
    "group": "A",
    "category": "ChatGPT & model access",
    "name": "Account entitlement discovery",
    "probe": "manual",
    "acceptance": "With an approved integration, confirm the permitted models and allowance for this account."
  },
  {
    "id": "A05",
    "group": "A",
    "category": "ChatGPT & model access",
    "name": "Instant model request",
    "probe": "manual",
    "acceptance": "Complete a real request through an authorized provider; verify the selected model and response."
  },
  {
    "id": "A06",
    "group": "A",
    "category": "ChatGPT & model access",
    "name": "Medium thinking request",
    "probe": "manual",
    "acceptance": "Confirm model and reasoning setting are genuinely accepted by the provider."
  },
  {
    "id": "A07",
    "group": "A",
    "category": "ChatGPT & model access",
    "name": "High thinking request",
    "probe": "manual",
    "acceptance": "Confirm model and reasoning setting are genuinely accepted by the provider."
  },
  {
    "id": "A08",
    "group": "A",
    "category": "ChatGPT & model access",
    "name": "Extra High thinking request",
    "probe": "manual",
    "acceptance": "Confirm provider authorization, actual reasoning setting, and response; never infer access from the UI label."
  },
  {
    "id": "A09",
    "group": "A",
    "category": "ChatGPT & model access",
    "name": "Chat mode routing",
    "probe": "route",
    "acceptance": "Verify chat mode selects conversational routing in the local mock adapter, not real AI."
  },
  {
    "id": "A10",
    "group": "A",
    "category": "ChatGPT & model access",
    "name": "Work mode routing",
    "probe": "route",
    "acceptance": "Verify work mode selects task routing in the local mock adapter, not real AI."
  },
  {
    "id": "A11",
    "group": "A",
    "category": "ChatGPT & model access",
    "name": "Multi-turn context",
    "probe": "context",
    "acceptance": "Verify synthetic conversation context is retained within the session only."
  },
  {
    "id": "A12",
    "group": "A",
    "category": "ChatGPT & model access",
    "name": "Cancel response",
    "probe": "cancel",
    "acceptance": "Cancel a simulated delayed response and verify no late completion is committed."
  },
  {
    "id": "A13",
    "group": "A",
    "category": "ChatGPT & model access",
    "name": "Quota and error handling",
    "probe": "providerErrors",
    "acceptance": "Inject quota and auth failures into mock adapter; verify clear error states and no automatic paid fallback."
  },
  {
    "id": "A14",
    "group": "A",
    "category": "ChatGPT & model access",
    "name": "Paid fallback approval",
    "probe": "money",
    "acceptance": "Verify even a previously approved session cannot approve a new monetary operation automatically."
  },
  {
    "id": "B01",
    "group": "B",
    "category": "Voice & audio",
    "name": "Microphone permission",
    "probe": "micPermission",
    "acceptance": "Request permission explicitly and inspect the actual granted/denied result."
  },
  {
    "id": "B02",
    "group": "B",
    "category": "Voice & audio",
    "name": "Microphone signal",
    "probe": "micSignal",
    "acceptance": "Measure short live audio input locally; confirm speaking increases the signal. No audio retained."
  },
  {
    "id": "B03",
    "group": "B",
    "category": "Voice & audio",
    "name": "Speech recognition service",
    "probe": "speechSupport",
    "acceptance": "Check speech recognition availability; availability is not transcription success."
  },
  {
    "id": "B04",
    "group": "B",
    "category": "Voice & audio",
    "name": "Speech-to-text phrase",
    "probe": "speech",
    "acceptance": "Say a short phrase and confirm that the returned transcript is correct."
  },
  {
    "id": "B05",
    "group": "B",
    "category": "Voice & audio",
    "name": "Text-to-speech availability",
    "probe": "ttsSupport",
    "acceptance": "Confirm an engine or browser synthesis interface is present."
  },
  {
    "id": "B06",
    "group": "B",
    "category": "Voice & audio",
    "name": "Text-to-speech playback",
    "probe": "tts",
    "acceptance": "Listen to the test phrase and manually verify intelligibility; initialization alone is not playback."
  },
  {
    "id": "B07",
    "group": "B",
    "category": "Voice & audio",
    "name": "Hands-free wake word",
    "probe": "manual",
    "acceptance": "Test local wake word detection with the explicitly permitted session, including false triggers."
  },
  {
    "id": "B08",
    "group": "B",
    "category": "Voice & audio",
    "name": "Push-to-talk interaction",
    "probe": "micSignal",
    "acceptance": "Test microphone start/stop on demand; verify no continuing capture."
  },
  {
    "id": "B09",
    "group": "B",
    "category": "Voice & audio",
    "name": "Barge-in and interrupt",
    "probe": "manual",
    "acceptance": "Interrupt live speech and confirm current playback stops promptly."
  },
  {
    "id": "B10",
    "group": "B",
    "category": "Voice & audio",
    "name": "Voice in another app",
    "probe": "manual",
    "acceptance": "Switch apps and confirm the permitted voice behavior; do not assume background recording is allowed."
  },
  {
    "id": "B11",
    "group": "B",
    "category": "Voice & audio",
    "name": "Offline voice fallback",
    "probe": "manual",
    "acceptance": "Disable network and verify real offline speech recognition and synthesis."
  },
  {
    "id": "C01",
    "group": "C",
    "category": "Horizon OS & automation",
    "name": "Device and OS identification",
    "probe": "device",
    "acceptance": "Record actual device/OS/API data; browser data is limited to the reported user agent."
  },
  {
    "id": "C02",
    "group": "C",
    "category": "Horizon OS & automation",
    "name": "Network availability",
    "probe": "network",
    "acceptance": "Read network state; online status is not proof of internet access."
  },
  {
    "id": "C03",
    "group": "C",
    "category": "Horizon OS & automation",
    "name": "Open external browser",
    "probe": "launchChatGPT",
    "acceptance": "Verify a user-triggered official browser launch and successful return."
  },
  {
    "id": "C04",
    "group": "C",
    "category": "Horizon OS & automation",
    "name": "Open device settings",
    "probe": "settings",
    "acceptance": "Verify the platform exposes a settings activity or appropriate user-controlled route."
  },
  {
    "id": "C05",
    "group": "C",
    "category": "Horizon OS & automation",
    "name": "Switch apps and return",
    "probe": "lifecycle",
    "acceptance": "Observe actual pause/resume events or browser visibility transitions."
  },
  {
    "id": "C06",
    "group": "C",
    "category": "Horizon OS & automation",
    "name": "Installed app discovery",
    "probe": "manual",
    "acceptance": "Enumerate only permitted package visibility; distinguish limited visibility from a full list."
  },
  {
    "id": "C07",
    "group": "C",
    "category": "Horizon OS & automation",
    "name": "Launch another installed app",
    "probe": "manual",
    "acceptance": "Try an explicitly chosen known package and observe launch; do not bypass OS controls."
  },
  {
    "id": "C08",
    "group": "C",
    "category": "Horizon OS & automation",
    "name": "Read other app content",
    "probe": "manual",
    "acceptance": "Check supported, authorized APIs only. Record OS restriction if none exists."
  },
  {
    "id": "C09",
    "group": "C",
    "category": "Horizon OS & automation",
    "name": "Interact with other apps",
    "probe": "manual",
    "acceptance": "Use only supported APIs and user consent; confirm scope and behavior."
  },
  {
    "id": "C10",
    "group": "C",
    "category": "Horizon OS & automation",
    "name": "Screen or media projection",
    "probe": "manual",
    "acceptance": "Test the official capture consent flow and whether target surfaces are actually captured."
  },
  {
    "id": "C11",
    "group": "C",
    "category": "Horizon OS & automation",
    "name": "Protected content restriction",
    "probe": "manual",
    "acceptance": "Confirm protected surfaces stay protected; do not circumvent DRM or private content."
  },
  {
    "id": "C12",
    "group": "C",
    "category": "Horizon OS & automation",
    "name": "Clipboard round trip",
    "probe": "clipboard",
    "acceptance": "Write and read a disposable marker with explicit consent; this replaces clipboard contents."
  },
  {
    "id": "C13",
    "group": "C",
    "category": "Horizon OS & automation",
    "name": "Create file",
    "probe": "file",
    "acceptance": "Create an export using the platform picker or browser download; verify the file exists."
  },
  {
    "id": "C14",
    "group": "C",
    "category": "Horizon OS & automation",
    "name": "Open file",
    "probe": "openFile",
    "acceptance": "Select a harmless text file and verify the reported file metadata."
  },
  {
    "id": "C15",
    "group": "C",
    "category": "Horizon OS & automation",
    "name": "Notification permission",
    "probe": "notifications",
    "acceptance": "Inspect/request permission without posting background notifications automatically."
  },
  {
    "id": "C16",
    "group": "C",
    "category": "Horizon OS & automation",
    "name": "Notification delivery",
    "probe": "notify",
    "acceptance": "Send one explicit test notification and verify it appears."
  },
  {
    "id": "C17",
    "group": "C",
    "category": "Horizon OS & automation",
    "name": "Deep link handling",
    "probe": "manual",
    "acceptance": "Test documented deep links on target apps; record exact resolved destinations."
  },
  {
    "id": "C18",
    "group": "C",
    "category": "Horizon OS & automation",
    "name": "PC-connected operation",
    "probe": "manual",
    "acceptance": "Compare ADB/PC-connected privileges versus standalone behavior; never count PC-only as Quest-only."
  },
  {
    "id": "D01",
    "group": "D",
    "category": "Avatars & multitasking",
    "name": "Chat avatar selection",
    "probe": "avatar",
    "acceptance": "Select chat avatar in the local dashboard and verify the active mode changes."
  },
  {
    "id": "D02",
    "group": "D",
    "category": "Avatars & multitasking",
    "name": "Work avatar selection",
    "probe": "avatar",
    "acceptance": "Select work avatar in the local dashboard and verify the active mode changes."
  },
  {
    "id": "D03",
    "group": "D",
    "category": "Avatars & multitasking",
    "name": "Both avatars visible in immersive space",
    "probe": "xr",
    "acceptance": "Enter XR and observe both placeholders; this probe is WebXR, not a native overlay."
  },
  {
    "id": "D04",
    "group": "D",
    "category": "Avatars & multitasking",
    "name": "Avatar follows local interaction",
    "probe": "xr",
    "acceptance": "Aim and select an avatar; confirm the selection pulse and mode change."
  },
  {
    "id": "D05",
    "group": "D",
    "category": "Avatars & multitasking",
    "name": "Avatar idle animation",
    "probe": "xr",
    "acceptance": "Observe the local placeholder bob/idle movement."
  },
  {
    "id": "D06",
    "group": "D",
    "category": "Avatars & multitasking",
    "name": "Avatar patrol movement",
    "probe": "xr",
    "acceptance": "Observe limited scripted movement; no room collision claim."
  },
  {
    "id": "D07",
    "group": "D",
    "category": "Avatars & multitasking",
    "name": "Switch modes during a task",
    "probe": "route",
    "acceptance": "Confirm independent mode routing for a mock task."
  },
  {
    "id": "D08",
    "group": "D",
    "category": "Avatars & multitasking",
    "name": "Persist panel while using another panel",
    "probe": "manual",
    "acceptance": "Open another Horizon panel; observe actual simultaneous panel behavior."
  },
  {
    "id": "D09",
    "group": "D",
    "category": "Avatars & multitasking",
    "name": "Avatar visible over other immersive apps",
    "probe": "manual",
    "acceptance": "Switch to a separate immersive app and verify supported coexistence. Do not assume overlay privilege."
  },
  {
    "id": "D10",
    "group": "D",
    "category": "Avatars & multitasking",
    "name": "Summon/dismiss avatar",
    "probe": "manual",
    "acceptance": "Test app-local summon and dismissal, then independently test any supported OS-wide mechanism."
  },
  {
    "id": "D11",
    "group": "D",
    "category": "Avatars & multitasking",
    "name": "Avatar interaction cooldown",
    "probe": "cooldown",
    "acceptance": "Trigger a harmless local simulated reaction and verify cooldown enforcement."
  },
  {
    "id": "D12",
    "group": "D",
    "category": "Avatars & multitasking",
    "name": "Recover after task switch",
    "probe": "lifecycle",
    "acceptance": "Switch away and return; confirm the Lab records lifecycle transitions and retains state."
  },
  {
    "id": "E01",
    "group": "E",
    "category": "Room awareness & movement",
    "name": "Spatial data permission",
    "probe": "scenePermission",
    "acceptance": "Request declared scene permission in the native Lab; grant does not prove room data access."
  },
  {
    "id": "E02",
    "group": "E",
    "category": "Room awareness & movement",
    "name": "Immersive AR support",
    "probe": "xrSupport",
    "acceptance": "Query actual WebXR immersive-ar session support; native SDK remains a separate test."
  },
  {
    "id": "E03",
    "group": "E",
    "category": "Room awareness & movement",
    "name": "Start passthrough XR session",
    "probe": "xr",
    "acceptance": "Enter immersive-ar and observe actual passthrough with the placeholders."
  },
  {
    "id": "E04",
    "group": "E",
    "category": "Room awareness & movement",
    "name": "Viewer head pose",
    "probe": "xr",
    "acceptance": "Enter XR; verify sampled viewer pose is present and changes when the head moves."
  },
  {
    "id": "E05",
    "group": "E",
    "category": "Room awareness & movement",
    "name": "Floor/reference space",
    "probe": "xr",
    "acceptance": "Inspect whether local-floor reference space is granted; do not treat local space as floor."
  },
  {
    "id": "E06",
    "group": "E",
    "category": "Room awareness & movement",
    "name": "Room planes",
    "probe": "xr",
    "acceptance": "Inspect plane count if WebXR exposes detectedPlanes; native MRUK room classification remains separate."
  },
  {
    "id": "E07",
    "group": "E",
    "category": "Room awareness & movement",
    "name": "Room mesh",
    "probe": "xr",
    "acceptance": "Inspect detectedMeshes if exposed; absence is not proof that native MRUK is unavailable."
  },
  {
    "id": "E08",
    "group": "E",
    "category": "Room awareness & movement",
    "name": "Hand-tracking joints",
    "probe": "xr",
    "acceptance": "Use tracked hands; inspect observed hand joint poses, not just feature strings."
  },
  {
    "id": "E09",
    "group": "E",
    "category": "Room awareness & movement",
    "name": "Controller input",
    "probe": "xr",
    "acceptance": "Use controller trigger and verify select events and controller pose/input sources."
  },
  {
    "id": "E10",
    "group": "E",
    "category": "Room awareness & movement",
    "name": "Passthrough camera enumeration",
    "probe": "cameras",
    "acceptance": "Inspect visible camera metadata with user permission; this does not obtain camera frames."
  },
  {
    "id": "E11",
    "group": "E",
    "category": "Room awareness & movement",
    "name": "Room capture and classified furniture",
    "probe": "manual",
    "acceptance": "Use official native MRUK sample and verify floor/wall/furniture labels with consent."
  },
  {
    "id": "E12",
    "group": "E",
    "category": "Room awareness & movement",
    "name": "Spatial anchor persistence",
    "probe": "manual",
    "acceptance": "Create an anchor, restart the app and compare placement relative to physical room."
  },
  {
    "id": "E13",
    "group": "E",
    "category": "Room awareness & movement",
    "name": "Obstacle avoidance algorithm",
    "probe": "path",
    "acceptance": "Run deterministic A* grid simulation; simulated only, not physical collision avoidance."
  },
  {
    "id": "E14",
    "group": "E",
    "category": "Room awareness & movement",
    "name": "Actual physical collision and occlusion",
    "probe": "manual",
    "acceptance": "Use native MRUK collision mesh and depth; verify the avatar avoids geometry and is occluded correctly."
  },
  {
    "id": "E15",
    "group": "E",
    "category": "Room awareness & movement",
    "name": "Room change and relocalization",
    "probe": "manual",
    "acceptance": "Change physical room or tracking origin and verify safe relocalization."
  },
  {
    "id": "E16",
    "group": "E",
    "category": "Room awareness & movement",
    "name": "Safe avatar movement envelope",
    "probe": "manual",
    "acceptance": "Verify physical boundaries, no dangerous prompts, stop motion on tracking loss, and safe distance from user."
  },
  {
    "id": "F01",
    "group": "F",
    "category": "Interaction extensibility",
    "name": "Custom event schema",
    "probe": "rules",
    "acceptance": "Validate a local interaction rule with trigger, action and cooldown fields."
  },
  {
    "id": "F02",
    "group": "F",
    "category": "Interaction extensibility",
    "name": "Register interaction",
    "probe": "rules",
    "acceptance": "Add an allowed local rule without rebuilding the app; verify it validates."
  },
  {
    "id": "F03",
    "group": "F",
    "category": "Interaction extensibility",
    "name": "Invoke reaction",
    "probe": "rules",
    "acceptance": "Invoke the rule and verify the simulated event result."
  },
  {
    "id": "F04",
    "group": "F",
    "category": "Interaction extensibility",
    "name": "Cooldown enforcement",
    "probe": "cooldown",
    "acceptance": "Confirm repeated interaction is rejected until cooldown expires."
  },
  {
    "id": "F05",
    "group": "F",
    "category": "Interaction extensibility",
    "name": "Invalid action rejection",
    "probe": "rules",
    "acceptance": "Reject unrecognized or privileged action types."
  },
  {
    "id": "F06",
    "group": "F",
    "category": "Interaction extensibility",
    "name": "Malformed rule rejection",
    "probe": "rules",
    "acceptance": "Reject malformed input with an actionable error."
  },
  {
    "id": "F07",
    "group": "F",
    "category": "Interaction extensibility",
    "name": "Persistent configuration",
    "probe": "storage",
    "acceptance": "Store/reload a synthetic marker without reading unrelated user files."
  },
  {
    "id": "F08",
    "group": "F",
    "category": "Interaction extensibility",
    "name": "Reset interaction settings",
    "probe": "rules",
    "acceptance": "Reset the local editor to default; verify no other data is deleted."
  },
  {
    "id": "F09",
    "group": "F",
    "category": "Interaction extensibility",
    "name": "Animation import",
    "probe": "manual",
    "acceptance": "Load a real local GLB animation using native SDK; confirm playback and fallback."
  },
  {
    "id": "F10",
    "group": "F",
    "category": "Interaction extensibility",
    "name": "Gesture mapping",
    "probe": "xr",
    "acceptance": "Observe controller/hand select in XR; custom gesture recognition requires native integration."
  },
  {
    "id": "F11",
    "group": "F",
    "category": "Interaction extensibility",
    "name": "Event routing",
    "probe": "route",
    "acceptance": "Verify chat/work routing for an event using the local adapter."
  },
  {
    "id": "F12",
    "group": "F",
    "category": "Interaction extensibility",
    "name": "Multiple interaction rules",
    "probe": "rules",
    "acceptance": "Validate local configuration; verify separate event keys avoid unintended cross-triggering."
  },
  {
    "id": "F13",
    "group": "F",
    "category": "Interaction extensibility",
    "name": "Permission boundary for rules",
    "probe": "money",
    "acceptance": "Ensure local rules cannot authorize payments or invoke external commands."
  },
  {
    "id": "F14",
    "group": "F",
    "category": "Interaction extensibility",
    "name": "Versioned rule migration",
    "probe": "manual",
    "acceptance": "Load old rules into a newer build; verify migration/rollback with no data loss."
  },
  {
    "id": "F15",
    "group": "F",
    "category": "Interaction extensibility",
    "name": "Asset replacement",
    "probe": "manual",
    "acceptance": "Replace a placeholder with a compatible model and verify visual rendering."
  },
  {
    "id": "F16",
    "group": "F",
    "category": "Interaction extensibility",
    "name": "Extension isolation",
    "probe": "manual",
    "acceptance": "Test malformed/native extensions in an isolated environment; no arbitrary-code execution in this Lab."
  },
  {
    "id": "G01",
    "group": "G",
    "category": "Development environment",
    "name": "Open local editor",
    "probe": "editor",
    "acceptance": "Edit harmless interaction JSON and validate it in the Lab editor."
  },
  {
    "id": "G02",
    "group": "G",
    "category": "Development environment",
    "name": "Save draft",
    "probe": "editor",
    "acceptance": "Save local rule draft and reload from app storage."
  },
  {
    "id": "G03",
    "group": "G",
    "category": "Development environment",
    "name": "Syntax validation",
    "probe": "rules",
    "acceptance": "Verify JSON syntax and allowed schema; no shell or arbitrary JavaScript execution."
  },
  {
    "id": "G04",
    "group": "G",
    "category": "Development environment",
    "name": "Run sandboxed logic",
    "probe": "rules",
    "acceptance": "Execute only whitelisted interaction event actions."
  },
  {
    "id": "G05",
    "group": "G",
    "category": "Development environment",
    "name": "Export code/config",
    "probe": "file",
    "acceptance": "Export the local diagnostic and rule state to a user-selected location."
  },
  {
    "id": "G06",
    "group": "G",
    "category": "Development environment",
    "name": "Import source/config",
    "probe": "openFile",
    "acceptance": "Select a text file through the official picker; native probe reports metadata only."
  },
  {
    "id": "G07",
    "group": "G",
    "category": "Development environment",
    "name": "Local project creation",
    "probe": "manual",
    "acceptance": "Verify project folder creation via supported scoped storage or connected development tooling."
  },
  {
    "id": "G08",
    "group": "G",
    "category": "Development environment",
    "name": "Git checkout",
    "probe": "manual",
    "acceptance": "Test an explicitly authorized repository through supported client or PC tooling."
  },
  {
    "id": "G09",
    "group": "G",
    "category": "Development environment",
    "name": "Git changes/diff",
    "probe": "manual",
    "acceptance": "Edit a test repository and inspect diff without automatic commit."
  },
  {
    "id": "G10",
    "group": "G",
    "category": "Development environment",
    "name": "Commit and push",
    "probe": "manual",
    "acceptance": "With explicit authorization, commit/push to a disposable test repository."
  },
  {
    "id": "G11",
    "group": "G",
    "category": "Development environment",
    "name": "Dependency installation",
    "probe": "manual",
    "acceptance": "Build a harmless sample using documented tooling; record PC/Quest-only boundary."
  },
  {
    "id": "G12",
    "group": "G",
    "category": "Development environment",
    "name": "Local compiler",
    "probe": "manual",
    "acceptance": "Compile a trivial real program on the actual Quest without a PC if supported."
  },
  {
    "id": "G13",
    "group": "G",
    "category": "Development environment",
    "name": "Android build",
    "probe": "manual",
    "acceptance": "Build the native APK with the documented PC/CI toolchain; record toolchain environment."
  },
  {
    "id": "G14",
    "group": "G",
    "category": "Development environment",
    "name": "APK install",
    "probe": "manual",
    "acceptance": "Install the debug APK via approved sideloading and record device evidence."
  },
  {
    "id": "G15",
    "group": "G",
    "category": "Development environment",
    "name": "Logcat/debugger",
    "probe": "manual",
    "acceptance": "Collect logs through authorized ADB; mark as PC-connected."
  },
  {
    "id": "G16",
    "group": "G",
    "category": "Development environment",
    "name": "Testing automation",
    "probe": "manual",
    "acceptance": "Run the packaged host tests and compare against device results."
  },
  {
    "id": "G17",
    "group": "G",
    "category": "Development environment",
    "name": "Rollback development change",
    "probe": "manual",
    "acceptance": "Restore a previous APK/config with preserved evidence and explicit consent."
  },
  {
    "id": "H01",
    "group": "H",
    "category": "Self-improvement & change control",
    "name": "Propose a change",
    "probe": "change",
    "acceptance": "Generate a local deterministic change proposal with scope and no actual code installation."
  },
  {
    "id": "H02",
    "group": "H",
    "category": "Self-improvement & change control",
    "name": "Preview change",
    "probe": "change",
    "acceptance": "Display proposal before applying it."
  },
  {
    "id": "H03",
    "group": "H",
    "category": "Self-improvement & change control",
    "name": "Approve or reject change",
    "probe": "policy",
    "acceptance": "Verify approval is required for a mock sensitive action under the selected session mode."
  },
  {
    "id": "H04",
    "group": "H",
    "category": "Self-improvement & change control",
    "name": "Apply safe config change",
    "probe": "rules",
    "acceptance": "Validate and save a harmless interaction configuration explicitly."
  },
  {
    "id": "H05",
    "group": "H",
    "category": "Self-improvement & change control",
    "name": "Run regression checks",
    "probe": "regression",
    "acceptance": "Execute local policy, routing, schema and pathfinding tests."
  },
  {
    "id": "H06",
    "group": "H",
    "category": "Self-improvement & change control",
    "name": "Compare before and after",
    "probe": "change",
    "acceptance": "Inspect a deterministic diff of a local proposal."
  },
  {
    "id": "H07",
    "group": "H",
    "category": "Self-improvement & change control",
    "name": "Undo config change",
    "probe": "change",
    "acceptance": "Run a reversible in-memory change and verify restored baseline."
  },
  {
    "id": "H08",
    "group": "H",
    "category": "Self-improvement & change control",
    "name": "Recover failed change",
    "probe": "providerErrors",
    "acceptance": "Inject a controlled failure and confirm no unapproved fallback."
  },
  {
    "id": "H09",
    "group": "H",
    "category": "Self-improvement & change control",
    "name": "Native code update",
    "probe": "manual",
    "acceptance": "Build, sign and sideload an explicit reviewed new version; no silent installation."
  },
  {
    "id": "H10",
    "group": "H",
    "category": "Self-improvement & change control",
    "name": "Unattended change restriction",
    "probe": "money",
    "acceptance": "Confirm mock monetary operations cannot self-approve; native self-modification remains disabled."
  },
  {
    "id": "I01",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "Ask session permission at launch",
    "probe": "policy",
    "acceptance": "Verify session choice is explicitly selected; default is ask every time and resets on reopening."
  },
  {
    "id": "I02",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "Ask for every non-monetary operation",
    "probe": "policy",
    "acceptance": "Verify selected per-action mode requires approval for a normal mock operation."
  },
  {
    "id": "I03",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "Optional approvals for non-monetary actions",
    "probe": "policy",
    "acceptance": "Verify selected session mode allows ordinary simulated operations unless user requests approval."
  },
  {
    "id": "I04",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "Money approval on every operation",
    "probe": "money",
    "acceptance": "Test two separate monetary actions; each must require fresh approval."
  },
  {
    "id": "I05",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "Reject unknown or privileged action",
    "probe": "policy",
    "acceptance": "Verify unknown actions are blocked; no shell, root or OS bypass."
  },
  {
    "id": "I06",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "Permission inspector",
    "probe": "permissions",
    "acceptance": "Report actual native permission grant states or browser capability states."
  },
  {
    "id": "I07",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "Mic denied gracefully",
    "probe": "micPermission",
    "acceptance": "Deny microphone permission and verify capture cannot proceed."
  },
  {
    "id": "I08",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "Scene denied gracefully",
    "probe": "scenePermission",
    "acceptance": "Deny spatial permission and verify no room access is attempted."
  },
  {
    "id": "I09",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "Camera permission",
    "probe": "cameraPermission",
    "acceptance": "Request camera permission explicitly; no frames captured."
  },
  {
    "id": "I10",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "Notification permission denied",
    "probe": "notifications",
    "acceptance": "Deny notifications and verify the app does not silently post them."
  },
  {
    "id": "I11",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "Session expiration",
    "probe": "policy",
    "acceptance": "Confirm session approvals are not persisted between openings."
  },
  {
    "id": "I12",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "Credential handling",
    "probe": "manual",
    "acceptance": "Verify an approved provider flow never exposes passwords, session cookies or raw tokens to Lab logs."
  },
  {
    "id": "I13",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "Sensitive data export control",
    "probe": "file",
    "acceptance": "Explicitly export diagnostic JSON; confirm user controls destination and no raw audio/camera/room data included."
  },
  {
    "id": "I14",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "Memory deletion",
    "probe": "storage",
    "acceptance": "Verify deleting the synthetic marker does not affect unrelated data."
  },
  {
    "id": "I15",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "Network opt-in",
    "probe": "network",
    "acceptance": "Inspect connectivity; verify no network operation is triggered by a local probe."
  },
  {
    "id": "I16",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "Audit trail",
    "probe": "audit",
    "acceptance": "Record actual test ID, timestamp, execution environment, and status transitions."
  },
  {
    "id": "I17",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "Cancel pending operation",
    "probe": "cancel",
    "acceptance": "Cancel a mock delayed operation and confirm no late completion."
  },
  {
    "id": "I18",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "Recover from denied approval",
    "probe": "policy",
    "acceptance": "Verify denying a mock action never executes it."
  },
  {
    "id": "I19",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "No implicit privileged access",
    "probe": "policy",
    "acceptance": "Verify unknown actions fail closed; native OS restrictions must be tested separately."
  },
  {
    "id": "I20",
    "group": "I",
    "category": "Permissions, security & autonomy",
    "name": "Export redaction and review",
    "probe": "audit",
    "acceptance": "Inspect log content; verify credential-shaped keys are redacted and no raw sensor data is retained."
  },
  {
    "id": "J01",
    "group": "J",
    "category": "Memory & dual-avatar coordination",
    "name": "Conversation context per session",
    "probe": "context",
    "acceptance": "Verify synthetic in-session context remains available to chat routing."
  },
  {
    "id": "J02",
    "group": "J",
    "category": "Memory & dual-avatar coordination",
    "name": "Independent chat/work routes",
    "probe": "route",
    "acceptance": "Verify route selection explicitly distinguishes the two avatars."
  },
  {
    "id": "J03",
    "group": "J",
    "category": "Memory & dual-avatar coordination",
    "name": "Share selected context between modes",
    "probe": "context",
    "acceptance": "Share only a synthetic context field explicitly in the test."
  },
  {
    "id": "J04",
    "group": "J",
    "category": "Memory & dual-avatar coordination",
    "name": "No accidental cross-mode overwrite",
    "probe": "context",
    "acceptance": "Verify separate per-mode state is isolated."
  },
  {
    "id": "J05",
    "group": "J",
    "category": "Memory & dual-avatar coordination",
    "name": "Persist user preferences",
    "probe": "storage",
    "acceptance": "Store a synthetic preference and read it back."
  },
  {
    "id": "J06",
    "group": "J",
    "category": "Memory & dual-avatar coordination",
    "name": "Forget saved preference",
    "probe": "storage",
    "acceptance": "Delete the synthetic preference and verify it cannot be read."
  },
  {
    "id": "J07",
    "group": "J",
    "category": "Memory & dual-avatar coordination",
    "name": "Session reset",
    "probe": "policy",
    "acceptance": "Verify approval selection resets on reopening, unlike saved test evidence."
  },
  {
    "id": "J08",
    "group": "J",
    "category": "Memory & dual-avatar coordination",
    "name": "Task handoff between modes",
    "probe": "route",
    "acceptance": "Verify deterministic simulated handoff; real assistant task integration requires authorization."
  },
  {
    "id": "J09",
    "group": "J",
    "category": "Memory & dual-avatar coordination",
    "name": "Concurrent task conflict",
    "probe": "cancel",
    "acceptance": "Verify local cancellation prevents stale completion; real concurrency needs a provider."
  },
  {
    "id": "J10",
    "group": "J",
    "category": "Memory & dual-avatar coordination",
    "name": "Avatar mode continuity",
    "probe": "avatar",
    "acceptance": "Switch between modes and confirm visible active-state changes."
  },
  {
    "id": "J11",
    "group": "J",
    "category": "Memory & dual-avatar coordination",
    "name": "Restore saved results",
    "probe": "storage",
    "acceptance": "Confirm saved diagnostic evidence survives reload (check manually after reopen)."
  },
  {
    "id": "J12",
    "group": "J",
    "category": "Memory & dual-avatar coordination",
    "name": "Memory inspection and export",
    "probe": "file",
    "acceptance": "Export local evidence and inspect for synthetic context only, not unrelated account memory."
  },
  {
    "id": "J13",
    "group": "J",
    "category": "Memory & dual-avatar coordination",
    "name": "End-to-end ChatGPT memory",
    "probe": "manual",
    "acceptance": "Verify approved account memory integration and user consent; Lab storage is not ChatGPT memory."
  },
  {
    "id": "K01",
    "group": "K",
    "category": "Performance",
    "name": "Browser frame cadence",
    "probe": "frames",
    "acceptance": "Measure foreground requestAnimationFrame cadence; not actual immersive compositor frame rate."
  },
  {
    "id": "K02",
    "group": "K",
    "category": "Performance",
    "name": "XR frame timing",
    "probe": "xr",
    "acceptance": "Record observed XR frame interval and sample count; report tracking and dropped cadence separately."
  },
  {
    "id": "K03",
    "group": "K",
    "category": "Performance",
    "name": "Battery and thermal state",
    "probe": "battery",
    "acceptance": "Read current battery percentage/temperature or supported browser battery API; no long-run claim."
  },
  {
    "id": "K04",
    "group": "K",
    "category": "Performance",
    "name": "Memory footprint",
    "probe": "memory",
    "acceptance": "Read native process PSS or supported browser heap metric; distinguish different metrics."
  },
  {
    "id": "K05",
    "group": "K",
    "category": "Performance",
    "name": "Local operation latency",
    "probe": "regression",
    "acceptance": "Time the deterministic local tests; does not measure AI latency."
  },
  {
    "id": "K06",
    "group": "K",
    "category": "Performance",
    "name": "Long-duration endurance",
    "probe": "manual",
    "acceptance": "Run headset session for at least 30 minutes; compare start/end battery, temperature and stability."
  },
  {
    "id": "Z01",
    "group": "Z",
    "category": "End-to-end acceptance",
    "name": "Launch and choose session policy",
    "probe": "policy",
    "acceptance": "Confirm session choice on launch; verify denied operation and fresh monetary approval."
  },
  {
    "id": "Z02",
    "group": "Z",
    "category": "End-to-end acceptance",
    "name": "Quest-only ChatGPT chat",
    "probe": "manual",
    "acceptance": "Using approved authorization, start a real voice/text chat without a PC."
  },
  {
    "id": "Z03",
    "group": "Z",
    "category": "End-to-end acceptance",
    "name": "Work task through avatar",
    "probe": "manual",
    "acceptance": "Start a real authorized task through the work avatar and observe results."
  },
  {
    "id": "Z04",
    "group": "Z",
    "category": "End-to-end acceptance",
    "name": "Two avatars in mixed reality",
    "probe": "xr",
    "acceptance": "Observe both placeholders and select them in XR; full native behavior still requires native validation."
  },
  {
    "id": "Z05",
    "group": "Z",
    "category": "End-to-end acceptance",
    "name": "Room-aware walking",
    "probe": "manual",
    "acceptance": "Walk the avatar safely in actual scanned space with collision avoidance and tracking loss behavior."
  },
  {
    "id": "Z06",
    "group": "Z",
    "category": "End-to-end acceptance",
    "name": "Switch apps while assistant remains accessible",
    "probe": "manual",
    "acceptance": "Test panel coexistence and separate immersive apps; record restricted cases."
  },
  {
    "id": "Z07",
    "group": "Z",
    "category": "End-to-end acceptance",
    "name": "Custom interaction and recovery",
    "probe": "rules",
    "acceptance": "Run a safe local rule, confirm cooldown, and validate reset; actual avatar animation requires immersive integration."
  },
  {
    "id": "Z08",
    "group": "Z",
    "category": "End-to-end acceptance",
    "name": "Development workflow",
    "probe": "manual",
    "acceptance": "Edit, validate, build, install, inspect and rollback a real sample with clearly labeled environment."
  },
  {
    "id": "Z09",
    "group": "Z",
    "category": "End-to-end acceptance",
    "name": "Permission refusal",
    "probe": "policy",
    "acceptance": "Deny a normal mock action and verify no execution; separately refuse real runtime permissions."
  },
  {
    "id": "Z10",
    "group": "Z",
    "category": "End-to-end acceptance",
    "name": "Money gate",
    "probe": "money",
    "acceptance": "Confirm every mock paid operation requires unique approval and no transaction occurs."
  },
  {
    "id": "Z11",
    "group": "Z",
    "category": "End-to-end acceptance",
    "name": "Export and reproduce evidence",
    "probe": "file",
    "acceptance": "Export results, inspect evidence, reproduce a test, and compare environment labels."
  }
];
