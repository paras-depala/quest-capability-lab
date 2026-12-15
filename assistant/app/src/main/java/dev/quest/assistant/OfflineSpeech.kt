package dev.quest.assistant

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.Executors

internal object BundledSynth {
    init { System.loadLibrary("questvoice") }
    external fun render(text: String): ShortArray?
}

internal object SpeechParts {
    fun chunks(text: String): List<String> {
        val ascii = Normalizer.normalize(text.replace('’', '\'').replace('–', ',').replace('—', ','),
            Normalizer.Form.NFKD).replace(Regex("\\p{M}"), "").replace(Regex("[^ -~]+"), " ").trim()
        val parts = mutableListOf<String>()
        var start = 0
        while (start < ascii.length) {
            val limit = minOf(start + 220, ascii.length)
            val space = if (limit == ascii.length) limit else ascii.lastIndexOf(' ', limit)
            val end = if (space > start) space else limit
            val part = ascii.substring(start, end).trim()
            if (part.any { it.isLetterOrDigit() }) parts.add(part)
            start = end
            while (start < ascii.length && ascii[start] == ' ') start++
        }
        return parts
    }
}

/** One cancellable utterance per owner. A single worker owns Flite's global voice. */
internal class OfflineSpeech(context: Context) {
    private val app = context.applicationContext
    private val ui = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var ready = false
    private var useBundled = false
    @Volatile private var generation = 0L
    private var track: AudioTrack? = null
    private val lock = Any()
    private companion object {
        val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "quest-local-voice") }
    }

    fun stop() {
        generation++
        engine?.stop()
        synchronized(lock) {
            track?.let { runCatching { it.pause(); it.flush() } }
        }
    }

    fun shutdown() {
        stop()
        engine?.shutdown()
        engine = null
        ready = false
    }

    fun say(text: String, complete: (Boolean) -> Unit) {
        stop()
        val id = generation
        val message = text.take(114_000)
        fun done(ok: Boolean) {
            if (generation != id) return
            stop()
            complete(ok)
        }
        fun fallback() {
            if (id != generation) return
            useBundled = true
            ready = false
            engine?.shutdown()
            engine = null
            worker.execute {
                if (id != generation) return@execute
                val ok = try {
                    val parts = SpeechParts.chunks(message)
                    parts.isNotEmpty() && parts.all { part ->
                        if (generation != id) return@all false
                        val samples = BundledSynth.render(part) ?: return@all false
                        try { play(samples, id) } finally { samples.fill(0) }
                    }
                } catch (_: Exception) { false } catch (_: LinkageError) { false }
                ui.post { done(ok) }
            }
        }
        fun speakAndroid() {
            if (generation != id || useBundled) return
            val t = engine ?: return fallback()
            val local = runCatching {
                val voices = t.voices.orEmpty().filter { !it.isNetworkConnectionRequired }
                voices.firstOrNull { it.locale.language == Locale.getDefault().language }
                    ?: voices.firstOrNull { it.locale.language == "en" }
            }.getOrNull()
            if (local == null || t.setVoice(local) != TextToSpeech.SUCCESS) return fallback()
            val chunks = message.chunked(minOf(TextToSpeech.getMaxSpeechInputLength() - 1, 3800))
            if (chunks.isEmpty()) return done(false)
            val last = "$id-" + chunks.lastIndex
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == last) ui.post { if (!useBundled) done(true) }
                }
                @Deprecated("Legacy callback")
                override fun onError(utteranceId: String?) {
                    if (utteranceId?.startsWith("$id-") == true) ui.post { if (!useBundled) done(false) }
                }
            })
            for ((index, part) in chunks.withIndex()) {
                val mode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                if (t.speak(part, mode, null, "$id-$index") != TextToSpeech.SUCCESS) {
                    if (index == 0) fallback() else done(false)
                    return
                }
            }
        }
        if (useBundled) return fallback()
        if (ready) return speakAndroid()
        engine?.shutdown()
        engine = TextToSpeech(app) { code ->
            ui.post {
                if (generation == id && !useBundled) {
                    ready = code == TextToSpeech.SUCCESS
                    if (ready) speakAndroid() else fallback()
                }
            }
        }
        ui.postDelayed({ if (generation == id && !useBundled && !ready) fallback() }, 3000)
    }

    private fun play(pcm: ShortArray, id: Long): Boolean {
        if (id != generation || pcm.isEmpty()) return false
        val audio = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(16000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
        try {
            if (audio.write(pcm, 0, pcm.size) != pcm.size) return false
            synchronized(lock) {
                if (generation != id) return false
                track = audio
                audio.play()
            }
            val deadline = SystemClock.elapsedRealtime() + pcm.size / 16 + 3000L
            while (generation == id && SystemClock.elapsedRealtime() < deadline) {
                if (audio.playbackHeadPosition >= pcm.size) return true
                Thread.sleep(20)
            }
            return false
        } finally {
            synchronized(lock) { if (track === audio) track = null }
            audio.release()
        }
    }
}
