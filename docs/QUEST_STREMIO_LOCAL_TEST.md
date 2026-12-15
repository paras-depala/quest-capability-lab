# Local Quest Stremio acceptance

Use the signed Quest Assistant candidate built by the existing **Build Quest Assistant** workflow. An in-place update to the same app ID and signing identity preserves app data. Install only after the user approves that exact candidate. The test runner does not install anything, clear data, change Android permissions, or control Stremio directly.

## Prepare the run

1. Connect the authorized Quest 3 to the PC. Use `adb devices -l` to identify its USB serial. Download and extract the signed APK artifact for the build being tested, then calculate the SHA-256 of `app-debug.apk`.
2. Confirm Quest Assistant's media accessibility service is connected. Start a normal session with native and installed-app permissions. Approve each media request normally or explicitly preauthorize eligible actions for this session. If Android asks for an OS grant, the user makes that decision in the headset.
3. Use a series in Stremio's catalogue with streams approved for testing. Make sure every candidate the configured fixture can expose is permitted. For a ranking check, use sources with known resolution and seed counts, including a stronger candidate below the initial viewport and a lower resolution candidate with more seeds. Record the expected winner without exporting a stream URL or private provider data. For earliest unwatched, establish the expected watch order manually on the test fixture.

With Python 3 on the PC, set the following variables in PowerShell. Replace the fixture values with the expected results for the approved test streams.

```powershell
$questAdb = 'C:\path\to\platform-tools\adb.exe'
$questSerial = '<authorized USB serial>'
$candidateApk = 'C:\path\to\app-debug.apk'
$candidateVersion = '0.12.13'
$questArgs = @('--adb', $questAdb, '--serial', $questSerial,
    '--version', $candidateVersion, '--apk-sha256', (Get-FileHash $candidateApk).Hash)
$questCheck = 'assistant/scripts/check-stremio-on-quest.py'
$fixtureSeries = '<permitted series title>'

python $questCheck preflight @questArgs
# Only with the user's fresh consent for these two app-owned session choices.
python $questCheck session-media-setup @questArgs --approve-app-session-media
python $questCheck panel-readiness @questArgs
python $questCheck exact @questArgs --permitted-fixture --series $fixtureSeries --expect-episode 1 1 --expect-rank 2160 48
python $questCheck earliest-unwatched @questArgs --permitted-fixture --series $fixtureSeries --expect-episode 1 2 --expect-rank 2160 35
python $questCheck next @questArgs --permitted-fixture --previous-episode 1 2 --expect-episode 1 3 --expect-rank 1080 60
# Establish that season 1 episode 3 is the season finale in this example.
python $questCheck next-season @questArgs --permitted-fixture --previous-episode 1 3 --expect-episode 2 1 --expect-rank 2160 51
```

The preflight checks the connected device, installed version and SHA-256 of its installed APK. The optional session setup job selects only **Native tools** and **Installed apps** in Quest Assistant's own Permissions dialog, confirms the two selections, and opens the composer. It requires fresh user consent and leaves Android prompts for the user. Panel readiness opens Quest Assistant and verifies its Message and Send controls. Each playback job submits one request via the ordinary Quest Assistant composer with no special assistant command or model call. It targets only the assistant's active panel and its labelled Message and Send controls. If the user has approved that exact job, `--approve-named-playback` can press Approve only after matching the app-owned dialog and full request description. Close an existing private draft manually if needed. The default mode tests the typed entry path. Use `--observe` to wait for the user's normal spoken request instead. Next jobs require a prior local playback report and the in-memory cursor from the same assistant session.

The runner reads only the fixed, redacted report from the debuggable candidate with Android's authorized `run-as`. Nothing is uploaded. For playback jobs, `PASS` requires fresh evidence of the expected episode, a completed stream scan with observed viewport movement, the expected rank, an accepted stream action, the app's player observation and an active Stremio Android media session reporting playing at a positive position. If the fixture's independent expected rank is unavailable, `--diagnose` runs the named request and preserves observed results without turning it into an acceptance pass. If Stremio does not publish a playing session, record `device-playback-unverified` and actual headset observation separately. A one-screen result or a Play click without playback evidence does not meet this fixture's acceptance criteria. The JSON reports the relevant booleans, counts and failure stage without including the device serial, title, screen text, stream URL or account information. [Android MediaSession diagnostics](https://android.googlesource.com/platform/frameworks/base/+/4f868ed/services/core/java/com/android/server/media/MediaSessionRecord.java)

## Compare with playback started directly in Stremio

While Stremio 2D is opening or playing a known working, permitted test stream, run the read-only check on the authorised PC.

```powershell
python $questCheck playback-state --adb $questAdb --serial $questSerial
```

The probe samples Android's media session up to four times and reports only fixed state names. It can show connecting, buffering, error, playing, or the absence of a Stremio session. The `OBSERVED` result records the probe, while the `android_playing_session_verified` flag records a playing session with a positive position and playback speed. If the video visibly plays and the flag stays false, record that limitation of the Android signal. The probe works with the installed app and needs no candidate APK. Compare its output with `android_stremio_session_states` recorded by a normal assistant request after stream selection.
