package dev.quest.assistant

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager

/** Device, player and model dispatch. Activities supply only focus and presentation. */
internal class ForegroundRequests(
    private val activity: Activity,
    private val tools: LocalActionController,
    private val shell: PrivilegedAppControl,
    private val focused: () -> Boolean,
    private val blocked: () -> Boolean,
    private val quiet: () -> Unit,
    private val navigate: (UiSpeech) -> Boolean,
    private val prepareOpening: (String) -> Unit
) {
    private val session = AssistantSession
    enum class Result { DECLINED, HANDLED, PENDING }

    private fun decline(message: String): Result {
        session.reportLocalReply(message)
        return Result.DECLINED
    }

    private fun available() = focused() && !activity.isFinishing && !activity.isDestroyed &&
        !blocked() && !session.busy && session.policy != null

    private fun listening() = session.voiceModeActive && session.microphoneAllowed &&
        activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun launch(request: MediaLaunch): Result {
        if (!available()) return Result.DECLINED
        quiet()
        if (!session.appsPreauthorized) return decline("App access is off in Permissions.")
        val result = InstalledApps(activity).openMedia(request)
        session.reportActionReply(result.detail,routine=result.successful)
        return if (result.successful) Result.HANDLED else Result.DECLINED
    }

    fun device(command: QuestCommand, spoken: Boolean = false): Result {
        if (!available() || spoken && !listening()) return Result.DECLINED
        quiet()
        session.runQuestCommand(command, activity) { focused() && (!spoken || listening()) }
        return Result.HANDLED
    }

    fun submit(text: String, spoken: Boolean, media: MediaRequest? = null, review: Boolean = false): Result {
        if (text.isBlank() || !available() || spoken && !listening()) return Result.DECLINED
        if (!review && media == null) SpeechMode.command(text)?.let { command ->
            if (command.verb == "read") return if (navigate(command)) Result.HANDLED else Result.DECLINED
            session.setSpeechMode(SpeechMode.valueOf(command.target))
            return Result.HANDLED
        }
        val target = if (session.mediaPreauthorized && YouTubeBrowse.parse(text, focused = true) != null)
            MediaNavigation.voiceTarget() else null
        val route = ForegroundRequest.resolve(text, media, review, session::playerAnswer, session::movieChoice,
            session.browseChoice(text, target))
        val epoch = session.nativePermissionEpoch
        val thread = session.activeThreadId()
        // A media app is expected to take focus. The original grants and
        // conversation must still be valid throughout the handoff.
        val valid = { session.nativePermissionEpoch == epoch && thread == session.activeThreadId() &&
            (!spoken || listening()) }
        when (route) {
            is ForegroundRequest.Window -> {
                quiet()
                session.runPlayerWindow(route.command, target, text, valid)
                return Result.HANDLED
            }
            is ForegroundRequest.Device -> return device(route.command, spoken)
            is ForegroundRequest.Launch -> return launch(route.request)
            is ForegroundRequest.Navigate -> {
                quiet()
                return if (navigate(route.command)) Result.HANDLED else Result.DECLINED
            }
            ForegroundRequest.Unclear -> return decline("Please repeat the app name and what to play.")
            is ForegroundRequest.Follow -> {
                if (!session.canFollow(route.step)) return decline("Check app and media access in Permissions.")
                quiet()
                session.followMedia(text, route.step, spoken) {
                    valid() && (route.step !is MediaConversation.Resize || focused())
                }
                return Result.HANDLED
            }
            is ForegroundRequest.Media -> {
                if (!session.mediaPreauthorized) return decline("Check app and media access in Permissions.")
                val request = route.request
                if (request.episode == EpisodeSelection.Incomplete)
                    return decline("Please say both the season and episode.")
                val apps = InstalledApps(activity)
                val launcher = apps.mediaLauncher(request.app, request.stremio2DOnly)
                val target = launcher.target ?: return decline(launcher.detail)
                quiet()
                if (!MediaNavigation.available()) {
                    session.report("Enable media accessibility to control playback.")
                    navigate(UiSpeech("click", "media setup"))
                    return Result.DECLINED
                }
                val started = session.startMedia(text, request, target, spokenRequest = spoken,
                    scope = { valid() && session.mediaPreauthorized }) { apps.launch(target) }
                return if (started) Result.PENDING else Result.DECLINED
            }
            ForegroundRequest.Chat -> {
                if (!session.canChat()) {
                    session.report("Open Account and model to finish setup. " + session.connectionStep())
                    return Result.DECLINED
                }
                quiet()
                val elevated = session.closeAppsAllowed && session.shellToolsAllowed && shell.ready()
                // LocalActionController checks the foreground generation through dispatch.
                val executor = if (session.nativeToolsAllowed) tools.bind(false,
                    session.installedAppsAllowed, elevated, session.allActionsPreauthorized) {
                    valid() && session.nativeToolsAllowed && session.creditsVerified
                } ?: return decline("Rosie lost focus. Please try again.") else null
                val started = session.send(text, executor, elevated, spokenRequest = spoken, onOpening = { part ->
                    if (valid() && focused() && !blocked() && session.shouldSpeakReplies) prepareOpening(part)
                })
                return if (started) Result.PENDING else Result.DECLINED
            }
        }
    }
}
