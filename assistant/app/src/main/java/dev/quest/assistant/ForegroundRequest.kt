package dev.quest.assistant

/** One routing order for explicit submissions from either foreground surface.
 * Context lookups may consume a pending answer, so evaluate each at most once. */
internal sealed interface ForegroundRequest {
    data class Window(val command: PlayerWindowRequest) : ForegroundRequest
    data class Device(val command: QuestCommand) : ForegroundRequest
    data class Launch(val request: MediaLaunch) : ForegroundRequest
    data class Navigate(val command: UiSpeech) : ForegroundRequest
    data class Follow(val step: MediaConversation.Step) : ForegroundRequest
    data class Media(val request: MediaRequest) : ForegroundRequest
    data object Unclear : ForegroundRequest
    data object Chat : ForegroundRequest

    companion object {
        fun resolve(text: String, recognized: MediaRequest? = null, review: Boolean = false,
                    player: (String) -> PlayerCommand? = { null },
                    movie: (String) -> MediaRequest? = { null },
                    browse: YouTubeBrowse? = null): ForegroundRequest {
            if (review || recognized?.confirmAppName == true) return Unclear
            (PlayerWindowRequest.parse(text) ?: browse)?.let { return Window(it) }
            PanelRoute.spoken(text)?.let { return Navigate(it) }
            QuestCommand.parse(text)?.let { return Device(it) }
            MediaLaunch.parse(text)?.let { return Launch(it) }
            // Settings questions use the bounded settings tool, never a title or player selection.
            if (QuestSettingsTool.pages(text).isNotEmpty()) return Chat
            (player(text) ?: MediaConversation.parse(text))?.let { return Follow(it) }
            val request = recognized ?: movie(text) ?: MediaRules.parse(text) ?: return Chat
            return if (request.confirmAppName) Unclear else Media(request)
        }
    }
}
