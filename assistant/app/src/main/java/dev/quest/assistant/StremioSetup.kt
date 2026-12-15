package dev.quest.assistant

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import java.util.concurrent.atomic.AtomicBoolean

/** Private setup, separate from the chat, speech and diagnostic history. */
internal class StremioSetup(private val activity: Activity, private val own: (AlertDialog) -> Unit) {
    private var dialog: AlertDialog? = null
    private var worker: Thread? = null
    private var cancellation: AtomicBoolean? = null

    fun stop() {
        cancellation?.set(true)
        worker?.interrupt()
        worker = null
        cancellation = null
        dialog?.dismiss()
        dialog = null
    }

    private fun display(d: AlertDialog) {
        dialog = d
        d.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        d.setOnDismissListener { if (dialog === d) stop() }
        own(d)
    }

    fun open() {
        if (AssistantSession.busy) return
        stop()
        val count = runCatching { StremioImport.read(activity).size }.getOrDefault(-1)
        val state = when (count) {
            0 -> "No providers connected."
            -1 -> "Saved providers could not be read."
            else -> "Saved providers on this headset: $count."
        }
        val builder = AlertDialog.Builder(activity).setTitle("Stremio add-ons")
            .setMessage("$state\n\nLink once to import installed Torrentio and ThePirateBay+ series settings. " +
                "Stremio grants account access for this read. Reachable providers are checked and saved encrypted on this headset. " +
                "Anyone using this Assistant can request them. Link again after changing add-ons.\n\n" +
                "Approved episode requests send the episode ID to these providers. If background selection fails, the visible list may scroll.")
            .setPositiveButton("Link Stremio") { _, _ -> start() }
            .setNegativeButton("Cancel", null)
        if (count != 0) builder.setNeutralButton("Disconnect") { _, _ -> save(emptyList()) }
        else builder.setNeutralButton("Paste link") { _, _ -> paste() }
        display(builder.create())
    }

    private fun paste() {
        val input = EditText(activity).apply {
            hint = "Installed add-on manifest link"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            filters = arrayOf(android.text.InputFilter.LengthFilter(4096))
        }
        display(AlertDialog.Builder(activity).setTitle("Import one provider").setView(input)
            .setPositiveButton("Import") { _, _ ->
                val link = StremioBackground.manifest(input.text.toString())
                input.text.clear()
                if (link != null) save(listOf(link)) else AssistantSession.report("Unsupported Stremio manifest link.")
            }.setNegativeButton("Cancel", null).create())
    }

    private fun save(urls: List<String>, skipped: Int = 0) {
        if (AssistantSession.busy) {
            AssistantSession.report("Finish the current request before changing providers.")
            return
        }
        val message = runCatching {
            StremioImport.save(activity, urls)
            check(StremioImport.read(activity) == urls)
            if (urls.isEmpty()) "Disconnected Stremio providers from this headset."
            else "Stremio import complete. Saved providers: ${urls.size}. " +
                (if (skipped > 0) "Unavailable providers skipped: $skipped. " else "") +
                "Ask for a season and episode in Stremio 2D."
        }.getOrDefault("Could not verify saved Stremio providers. Check Settings.")
        AssistantSession.report(message)
    }

    private fun start() {
        val cancel = AtomicBoolean()
        cancellation = cancel
        val d = AlertDialog.Builder(activity).setTitle("Link Stremio")
            .setMessage("Contacting Stremio…").setNegativeButton("Cancel", null).create()
        display(d)
        worker = kotlin.concurrent.thread(name = "stremio-link") {
            val links = runCatching {
                StremioImport.link(cancel) { code ->
                    activity.runOnUiThread {
                        if (dialog === d && !cancel.get()) d.setMessage(
                            "On your phone or PC, open\nhttps://link.stremio.com/$code\n\n" +
                                "Approve with the same Stremio account. Keep this panel open. This request stops after four minutes.")
                    }
                }
            }.getOrNull()
            activity.runOnUiThread {
                if (dialog === d && !cancel.get() && d.isShowing && !activity.isFinishing && !activity.isDestroyed) {
                    stop()
                    if (links != null) save(links.links, links.skipped)
                    else AssistantSession.report("Stremio import did not finish. Check account approval and supported add-ons, or use Paste link. No settings changed.")
                }
            }
        }
    }
}
