package dev.quest.assistant

import android.content.Context
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView

/** A small conversation surface inside the same scene as the two robots. */
internal class RoomConversation(
    root: View,
    private val available: () -> Boolean,
    pick: (String) -> Unit,
    stop: () -> Unit
) {
    private val session = AssistantSession
    private val chat = root.findViewById<Button>(R.id.room_chat)
    private val work = root.findViewById<Button>(R.id.room_work)
    private val toggle = root.findViewById<Button>(R.id.room_toggle)
    private val options = root.findViewById<View>(R.id.room_options)
    private val conversation = root.findViewById<View>(R.id.room_conversation)
    private val messages = root.findViewById<TextView>(R.id.room_messages)
    private val scroll = root.findViewById<ScrollView>(R.id.room_scroll)
    private val prompt = root.findViewById<EditText>(R.id.room_prompt)
    private val send = root.findViewById<Button>(R.id.room_send)
    private val feedback = root.findViewById<TextView>(R.id.room_feedback)
    private var thread = session.activeThreadId()
    private var owner = session.account?.id
    private var displayedMode = session.mode
    private var rendered = ""
    private var pending: String? = null
    private var beforeReply = session.replySerial
    private var notice = ""

    init {
        chat.setOnClickListener { pick("Chat") }
        work.setOnClickListener { pick("Work") }
        toggle.setOnClickListener { showControls(options.visibility != View.VISIBLE) }
        send.setOnClickListener { submit() }
        prompt.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEND) { submit(); true } else false
        }
        root.findViewById<Button>(R.id.room_stop).setOnClickListener { stop() }
        // Keep history out of view until the wearer opens a conversation.
        showControls(true)
    }

    private fun dismissKeyboard() {
        if (!prompt.hasFocus()) return
        val ime = prompt.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        ime?.hideSoftInputFromWindow(prompt.windowToken, 0)
        prompt.clearFocus()
    }

    fun showControls(show: Boolean) {
        dismissKeyboard()
        options.visibility = if (show) View.VISIBLE else View.GONE
        conversation.visibility = if (show) View.GONE else View.VISIBLE
        toggle.text = if (show) "Conversation" else "Room controls"
        if (!show) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun submit() {
        val text = prompt.text.toString().trim()
        if (text.isEmpty() || pending != null || session.busy || !available()) return
        if (SubmissionPolicy.requiresApproval(session.policy, session.requireReview) || !session.canChat()) {
            feedback.text = "Open the full window to review this request or finish setup."
            return
        }
        // A typed room message is a chat turn. Device actions remain with the
        // existing voice service and the full window's normal approval flow.
        beforeReply = session.replySerial
        notice = ""
        pending = text
        if (!session.send(text)) {
            pending = null
            feedback.text = session.status
        } else dismissKeyboard()
    }

    fun render(voice: String) {
        // Completing the first turn can create the initial thread.
        if (thread.isBlank() && owner == session.account?.id && pending != null) thread = session.activeThreadId()
        if (owner != session.account?.id || thread != session.activeThreadId()) {
            thread = session.activeThreadId()
            owner = session.account?.id
            pending = null
            notice = ""
            prompt.setText("")
            showControls(true)
        }
        if (displayedMode != session.mode) {
            displayedMode = session.mode
            showControls(false)
        }
        chat.isSelected = session.mode == "Chat"
        work.isSelected = session.mode == "Work"
        prompt.hint = if (work.isSelected) "Message Work" else "Message Rosie"
        if (!session.busy && pending != null) {
            if (session.replySerial != beforeReply) {
                if (prompt.text.toString().trim() == pending) prompt.setText("")
            } else notice = session.status
            pending = null
        }
        send.isEnabled = !session.busy
        prompt.isEnabled = !session.busy
        feedback.text = when {
            session.busy -> session.status
            notice.isNotEmpty() -> notice
            !session.canChat() -> "Open the full window to check your connection."
            session.voiceModeActive -> voice
            else -> "Type to chat. Open the full window for tools."
        }
        val lines = session.messages().takeLast(6).joinToString("\n\n") {
            val speaker = if (it.name == "Chat") "Rosie" else it.name
            "$speaker\n${it.content.take(8000)}"
        }.ifBlank { "Pick the blue Chat avatar or orange Work avatar to switch at any time." }
        if (rendered == lines) return
        val follow = !scroll.canScrollVertically(1) || pending != null
        messages.text = lines
        rendered = lines
        if (follow) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }
}
