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
    private val sendTyped: (String) -> Boolean,
    private val sendContext: () -> String,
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
    private var previousBusy = false
    private val draft = RoomDraft()
    private val playerSend = TypedPlayerSend()
    // Stay local to this room and account. Opening History must not discard
    // unsent text or load a previous thread's draft into the selected one.
    private val unsent = mutableMapOf<String, String>()
    var revision = 0L
        private set

    init {
        chat.setOnClickListener { pick("Chat") }
        work.setOnClickListener { pick("Work") }
        toggle.setOnClickListener { showControls(options.visibility != View.VISIBLE) }
        send.setOnClickListener { submit() }
        prompt.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { revision++ }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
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
        playerSend.cancel()
        dismissKeyboard()
        options.visibility = if (show) View.VISIBLE else View.GONE
        conversation.visibility = if (show) View.GONE else View.VISIBLE
        toggle.text = if (show) "Conversation" else "Room controls"
        if (!show) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun editable() = available() && !draft.pending && !session.busy &&
        owner == session.account?.id && thread == session.activeThreadId()

    fun hasDraft() = prompt.text.isNotBlank()
    fun visible() = conversation.visibility == View.VISIBLE
    fun edit(text: String) {
        if (!editable()) return
        showControls(false)
        if (text.isEmpty()) prompt.setText("")
        else {
            if (hasDraft()) prompt.append(" ")
            prompt.append(text)
            prompt.setSelection(prompt.text.length)
        }
    }

    fun submit() {
        val text = prompt.text.toString().trim()
        if (text.isEmpty() || !editable()) return
        if (playerSend.defer(prompt, sendContext) { if (visible()) submit() }) return
        val serial = session.replySerial
        if (sendTyped(text)) {
            dismissKeyboard()
            if (PanelRoute.spoken(text) != null) {
                if (prompt.text.toString().trim() == text) prompt.setText("")
                return
            }
            draft.typed(text, serial)
            // A local result can be published synchronously, before sendTyped returns.
            if (!session.busy && draft.completed(prompt.text.toString().trim(), session.replySerial)) prompt.setText("")
        }
    }

    fun render(voice: String) {
        // Completing the first turn can create the initial thread.
        if (thread.isBlank() && owner == session.account?.id) thread = session.activeThreadId()
        if (owner != session.account?.id || thread != session.activeThreadId()) {
            if (owner != session.account?.id) unsent.clear()
            else {
                if (hasDraft() && !draft.pending) unsent[thread] = prompt.text.toString()
                unsent.keys.retainAll(session.recentThreads().map { it.id }.toSet())
            }
            thread = session.activeThreadId()
            owner = session.account?.id
            draft.reset()
            prompt.setText(unsent.remove(thread).orEmpty())
            prompt.setSelection(prompt.text.length)
            showControls(true)
        }
        if (displayedMode != session.mode) {
            displayedMode = session.mode
            showControls(false)
        }
        chat.isSelected = session.mode == "Chat"
        work.isSelected = session.mode == "Work"
        prompt.hint = if (work.isSelected) "Message Work" else "Message Rosie"
        val sending = draft.pending
        if (!session.busy && sending && draft.completed(prompt.text.toString().trim(), session.replySerial)) {
            prompt.setText("")
        }
        val finished = previousBusy && !session.busy
        previousBusy = session.busy
        send.isEnabled = !session.busy
        feedback.text = voice
        val lines = session.messages(6).joinToString("\n\n") {
            val speaker = if (it.name == "Chat") "Rosie" else it.name
            "$speaker\n${it.content.take(8000)}"
        }.ifBlank { "Pick the blue Chat avatar or orange Work avatar to switch at any time." }
        if (rendered == lines) return
        val follow = !scroll.canScrollVertically(1) || sending || finished
        messages.text = lines
        rendered = lines
        if (follow) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }
}
