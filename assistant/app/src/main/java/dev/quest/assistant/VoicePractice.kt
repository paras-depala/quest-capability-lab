package dev.quest.assistant

import android.app.Activity
import android.app.AlertDialog
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean

internal interface PracticeSession {
    fun show()
    fun close()
}

/** Foreground-only practice. No route to the composer, approvals, or media tools. */
internal class VoicePractice(
    private val activity: Activity,
    private val allowed: () -> Boolean,
    private val register: (AlertDialog) -> Unit,
    private val stopped: (Boolean) -> Unit,
    private val finished: (String) -> Unit
) : PracticeSession {
    private val ui = Handler(Looper.getMainLooper())
    private val output = OfflineSpeech(activity)
    private var capture: QuietSpeechCapture? = null
    private var tone: ToneGenerator? = null
    private val scores = mutableListOf<Boolean>()
    private var generation = 0
    private var status = ""
    private val display = TextView(activity).apply {
        textSize = 18f
        val gap = (22 * resources.displayMetrics.density).toInt()
        setPadding(gap,gap,gap,gap)
    }
    private val dialog: AlertDialog = AlertDialog.Builder(activity).setTitle("Voice setup")
        .setView(display).setNegativeButton("Cancel", null)
        .setNeutralButton("Reset microphone") { _, _ ->
            if (active()) {
                QuietSpeechCapture.saveAlternate(activity,false)
                status = "Default microphone restored."
            }
        }.create()
    private var closed = false

    override fun show() {
        dialog.setOnDismissListener { close() }
        display.text = "Practice only. No actions will run. Only the chosen microphone setting is saved."
        dialog.show()
        register(dialog)
        fun checkFocus() {
            if (closed) return
            if (!active()) { close(); return }
            ui.postDelayed({ checkFocus() }, 150)
        }
        ui.postDelayed({
            if (active()) { checkFocus(); next() } else close()
        }, 500)
    }

    private fun active(): Boolean = !closed && dialog.isShowing && allowed() &&
        dialog.window?.decorView?.hasWindowFocus() == true

    override fun close() {
        if (closed) return
        closed = true
        generation++
        ui.removeCallbacksAndMessages(null)
        capture?.stop()
        tone?.release()
        output.shutdown()
        dialog.dismiss()
        finished(status.ifEmpty { "Voice setup cancelled. Microphone setting unchanged." })
    }

    private fun abort(command: UiSpeech) {
        close()
        stopped(command.verb == "mute")
    }

    private fun next() {
        if (!active()) { close(); return }
        val index = scores.size
        val ticket = ++generation
        val done = index == VoiceFit.total
        val prefix = if (index == 0) "Practice only. Repeat each phrase after the beep. " else
            if (index == 3) "Now the second microphone setting. " else ""
        val phrase = if (done) "" else VoiceFit.phrases[index % 3]
        val choice = VoiceFit.choose(scores)
        val message = if (done) {
            val a = scores.take(3).count { it }
            val b = scores.drop(3).count { it }
            val change = when(choice) {
                true -> "Using the more sensitive microphone setting."
                false -> "Using the default microphone setting."
                null -> "Keeping your current microphone setting."
            }
            "Voice setup complete. Default, $a out of 3. Sensitive, $b out of 3. $change"
        } else prefix + phrase
        display.text = if (done) message else "Practice " + (index+1) + " of 6 · Wait for the beep\n\n" + phrase
        fun valid() = generation == ticket && active()
        fun stopOnly() {
            if (!valid()) return
            capture = QuietSpeechCapture(activity.applicationContext, ready = {}, result = { value ->
                if (valid()) {
                    val command = AbortWords.recognized(value)
                    if (command != null) abort(command) else stopOnly()
                }
            }, failure = { if (valid()) close() }, interruptOnly = true, playback = true).also { it.start() }
        }
        stopOnly()
        output.say(message) { played ->
            if (!valid()) return@say
            generation++
            capture?.stop()
            if (!played) { status = "Practice audio unavailable. Microphone setting unchanged."; close() }
            else if (done) {
                choice?.let { QuietSpeechCapture.saveAlternate(activity,it) }
                status = message
                close()
            } else ui.postDelayed({ if (active()) listen(index,phrase) }, 600)
        }
        ui.postDelayed({ if (valid()) close() }, 30_000)
    }

    private fun listen(index: Int, phrase: String) {
        val ticket = ++generation
        val arm = AtomicBoolean(false)
        fun valid() = generation == ticket && active()
        capture = QuietSpeechCapture(activity.applicationContext,
            ready = {
                if (valid()) {
                    tone?.release()
                    tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC,50) }.getOrNull()
                    runCatching { tone?.startTone(ToneGenerator.TONE_PROP_BEEP,120) }
                    ui.postDelayed({
                        if (valid()) {
                            display.text = "Practice " + (index+1) + " of 6 · Listening\n\n" + phrase
                            arm.set(true)
                        }
                    }, 150)
                }
            },
            result = { heard ->
                if (valid()) {
                    val command = AbortWords.recognized(heard)
                    if (command != null) abort(command)
                    else {
                        generation++
                        capture?.stop()
                        val matched = VoiceFit.matches(index,heard)
                        scores.add(matched)
                        display.text = if (matched) "Matched" else "Missed · continuing practice"
                        ui.postDelayed({ if (active()) next() }, 600)
                    }
                }
            },
            failure = { if (valid()) { status = "Microphone unavailable. No settings changed."; close() } },
            approval = index % 3 != 0, armed = arm, requireUnsilenced = true, practiceInput = index >= 3
        ).also { it.start() }
        ui.postDelayed({
            if (valid()) { status = "Voice setup timed out. Microphone setting unchanged."; close() }
        }, 22_000)
    }
}
