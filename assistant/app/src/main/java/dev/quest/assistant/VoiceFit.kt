package dev.quest.assistant

/** Practice never dispatches commands. These scores contain no audio or free-form text. */
internal object VoiceFit {
    val phrases = listOf("How much battery do I have left", "I approve this action", "Deny")
    const val total = 6
    fun matches(index: Int, speech: QuietTranscript?): Boolean {
        if (speech == null || index !in 0 until total) return false
        val phrase = index % phrases.size
        if (VoiceUiWords.key(speech.text) != VoiceUiWords.key(phrases[phrase])) return false
        return when (phrase) {
            1 -> ApprovalWords.local(speech) == VoiceDecision.APPROVE
            2 -> ApprovalWords.local(speech) == VoiceDecision.DENY
            else -> speech.usableForPrompt()
        }
    }

    // Null preserves the user's existing setting, including on a tie.
    fun choose(scores: List<Boolean>): Boolean? {
        if (scores.size != total) return null
        val first = scores.take(3).count { it }
        val second = scores.drop(3).count { it }
        return when {
            first > second && scores[1] && scores[2] && (scores[0] || !scores[3]) -> false
            second > first && scores[4] && scores[5] && (scores[3] || !scores[0]) -> true
            else -> null
        }
    }
}
