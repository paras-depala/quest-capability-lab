# Local Quest Stremio acceptance

Use the signed Quest Assistant candidate built by the existing **Build Quest Assistant** workflow. An in-place update to the same app ID and signing identity preserves app data. Install only after the user approves that exact candidate. The test runner does not install anything, clear data, change Android permissions, or control Stremio directly.

## Asking for an episode

In the Assistant panel, use the series title, season and episode. “Play Overlord season one episode one” uses the local controls. “I want to watch Overlord season one episode one” also runs locally from v0.12.34. “Play episode one of season one of Overlord on Stremio 2D” uses the existing ChatGPT plan to propose an exact episode. You can omit the app name. After verified playback, “Play the next episode” uses the last verified series. “Stop” cancels pending work.

Both routes require native tools, installed apps and media navigation. For this session, Skip action confirmation covers playback while the one-off approval checkbox is clear. The ChatGPT route also needs the existing included-usage setting and follows Confirm AI requests. From v0.12.36 ChatGPT receives the episode tool with its other enabled app tools at the beginning of every regular native chat turn. The app validates the proposed title and numbers against the current request. Image questions and remote bridge calls do not gain new tools. It sends the playback result back to ChatGPT without provider URLs or screen contents.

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

The runner reads a fixed redacted report from the signed, debuggable candidate through Android's authorized `run-as`. It does not upload evidence. A playback pass needs a fresh attempt, the expected episode and rank, app confirmation of playback and independent Stremio audio playing across two consecutive samples with advancing video frames on one surface. The player check records whether Android exposes a matching active session at a positive position and speed. It understands both numeric and named Quest playback states. A session can remain marked playing while buffering, so it cannot replace the audio and video checks.

For a wording regression, append `--wording short --expect-route local` or `--wording episode-first --expect-route model` to the exact job above. Standard and short requests exercise local playback. Watch and polite use local playback from v0.12.34 and the plan on v0.12.32–33. Use split-app, episode-first, direct-first, season-first and compact with its split destination to exercise the dedicated ChatGPT tool. From v0.12.36 use `--wording informal --expect-route model` and `--wording indirect --expect-route model` to test speech-like requests outside local shortcuts. The runner uses fixed templates with the supplied fixture title and numbers. It rejects absent or mismatched route evidence when requested. Check for the panel message “ChatGPT received the local episode result” separately. A successful local player check can survive a lost follow-up connection. Close the test player after each run. Composer tests do not exercise the microphone.

For imported providers, the app must dispatch a unique ranked winner, observe the target window and use zero stream clicks or scrolls. For the scrolling path, the runner requires a complete scan, observed list movement and an accepted stream action. Use `--diagnose` if no independent rank is available. This preserves the result without marking the job passed. The JSON excludes serials, titles, screen text, stream URLs and account data.

With **Skip confirmations for media and ordinary device actions this session**, use `--observe` alone and leave the one-off approval checkbox clear. For an exact episode you can say “Play [title] season one episode one”. Verify a fresh `spoken_request=true`, `spoken_approval=false` and successful playback without a button press. A new session resets this choice.

For a voice approval test, use `--observe --require-spoken` without `--approve-named-playback` and leave per-action approval on. The host sends no input. This job fails at `spoken-request-unverified` or `spoken-approval-unverified` if the corresponding event is missing, even when playback succeeds. From v0.12.27, check `spoken_request` and `spoken_approval` separately. A button or a preauthorized session does not set the spoken approval flag. A new playback report alone cannot prove either input method. After the prompt, say “Approve” once. While the player stays in front, say “Hey Assistant”, wait for the reply, then say “Status” and “Go to sleep”. Record the reply heard, the microphone handoff and any lost focus separately. Removing the Assistant task ends the background voice session. Never force-stop the Assistant for test cleanup because the Quest may revoke its accessibility grant.

If `panel-readiness` reports `assistant-launch-not-foreground`, open Quest Assistant from the headset library and retry. For `assistant-panel-not-touchable`, Android gives the panel focus while withholding touch input. Keep the panel active in the headset during the retry. If touch remains unavailable, `--observe` lets the operator start the named request through Quest Assistant while the runner waits for the redacted result.
