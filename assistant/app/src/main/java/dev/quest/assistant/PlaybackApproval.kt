package dev.quest.assistant

internal class PlaybackApproval(
    val control: PlaybackControl?,
    val target: PlaybackTarget,
    val permissionEpoch: Long,
    private val operation: Long,
    now: Long
) {
    private val deadline = now + 25_000L
    private var acceptAfter = Long.MAX_VALUE

    fun waitForPrompt() { acceptAfter = Long.MAX_VALUE }
    fun promptSpoken(now: Long) { acceptAfter = now + 650L }
    fun ready(now: Long) = now >= acceptAfter && now < deadline

    fun valid(now: Long, active: PlaybackTarget?, epoch: Long, currentOperation: Long) =
        now < deadline && target == active && permissionEpoch == epoch && operation == currentOperation
}
