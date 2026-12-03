# Capability Lab 0.4 — Native immersive diagnostic

This independent Gradle project installs as dev.quest.capabilitylab.immersive, preserving all earlier diagnostic installations and their evidence. It uses Meta Spatial SDK 0.15.0, Kotlin 2.1.0, AGP 8.11.1, Gradle 8.13 and JDK 17. No Spatial Editor export or external model assets are needed. API patterns were checked against Meta Spatial SDK Samples commit 822f4d1ec967d4975ae8db386502b60cda5218c0, particularly HybridSample, MixedRealitySample and MrukSample. The SDK dependencies have their own licenses.

## Build

Run the separate Build Immersive Capability Lab workflow and download quest-capability-lab-immersive-apk. Locally: use Java 17, Android SDK 35, Gradle 8.13, then gradle -p immersive :app:assembleDebug :app:lintDebug. The original panel pipeline is unaffected.

## Headset procedure

1. Install the APK via approved Quest sideloading. Open Capability Lab Immersive. Select Enter / resume mixed reality. Stay seated/stationary, clear your surroundings. Two original procedural robot meshes should appear in real passthrough (blue Chat, orange Work), with an immersive control panel on the right.
2. Gently move your head, aim at the head/torso with controller and click, then try hands/pinch. A brief raised arm is the reaction. Native event logs record generic SDK selection and a head movement threshold; input modality and visible results need operator confirmation.
3. Use Load real room data, grant spatial permission, and inspect counts/labels. No fallback/synthetic room is loaded. Open room setup if needed. No raw room geometry, identifiers, coordinates or camera images are exported.
4. Test Open diagnostic panel as overlay, then independently open other apps using system UI. The overlay is a documented hybrid panel, NOT an OS-wide 3D overlay. Record precisely what remains visible during another immersive application.
5. Return to the Home panel, record each guided observation and export JSON. Completed PASS/FAIL/RESTRICTED tests leave the active queue. The previous 164-case catalogue is not repeated.

## Scope and constraints

Real rendering, room loading, lifecycle and input are implemented but must be validated on headset. MR05 room-aware pathfinding/collision avoidance and persistent physical anchors are deferred; there is only small local idle/reaction animation. MR08 verifies logical state recovery, not durable spatial anchors. Native cross-app 3D coexistence is not asserted, and third-party account authorization/Work/voice integration are not implemented. No private evidence is committed to this repository.
