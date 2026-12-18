package dev.quest.assistant

import android.os.SystemClock
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.EditText

/** The player inventory deliberately rejects any keyboard. Close only our own
 * editor, then resolve the player once against fresh windows after IME removal. */
internal class TypedPlayerSend {
    companion object {
        fun needsWindow(text: String) = PlayerWindowRequest.parse(text) != null ||
            YouTubeBrowse.parse(text, focused = true) != null || MediaConversation.control(text) != null
    }

    internal class Ticket(val context: String, val draft: String, val started: Long) {
        fun valid(context: String, draft: String, now: Long) =
            this.context == context && this.draft == draft && now - started in 0L..1200L
    }

    private var pending: Ticket? = null

    fun cancel() { pending = null }

    internal fun begin(ticket: Ticket): Boolean {
        if (pending != null) return false
        pending = ticket
        return true
    }

    internal fun take(ticket: Ticket): Boolean {
        if (pending !== ticket) return false
        pending = null
        return true
    }

    fun defer(editor: EditText, context: () -> String, submit: () -> Unit): Boolean {
        if (pending != null) return true
        if (!editor.hasFocus()) return false
        val raw = editor.text.toString()
        if (!needsWindow(raw.trim())) return false
        val token = editor.windowToken ?: return false
        val ime = editor.context.getSystemService(InputMethodManager::class.java) ?: return false
        val ticket = Ticket(context(), raw, SystemClock.elapsedRealtime())
        if (!begin(ticket)) return true
        ime.hideSoftInputFromWindow(token, 0)
        editor.clearFocus()

        fun deliver() {
            if (!take(ticket)) return
            if (!editor.isShown || editor.windowToken != token || editor.hasFocus() ||
                !editor.isEnabled || !ticket.valid(context(), editor.text.toString(), SystemClock.elapsedRealtime())) return
            if (editor.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true) {
                if (SystemClock.elapsedRealtime() - ticket.started < 950L) {
                    if (begin(ticket)) editor.postDelayed(::deliver, 80L)
                } else AssistantSession.report("The keyboard is still open. Dismiss it and press Send again.")
                return
            }
            // Re-enter the normal submission checks. No fallback tap or permission change.
            submit()
        }
        editor.postDelayed(::deliver, 260L)
        return true
    }
}
