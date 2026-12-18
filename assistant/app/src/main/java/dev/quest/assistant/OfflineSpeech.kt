package dev.quest.assistant

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import ai.onnxruntime.OrtSession
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.Executors

internal object BundledSynth {
    init { System.loadLibrary("questvoice") }
    external fun phones(text: String): String?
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
    // Playback clock, not synthesis time. Only retain the current 20 ms envelope sample.
    @Volatile private var frame: SpeechFrame? = null
    @Volatile private var meterUntil = 0L
    fun playbackFrame(): SpeechFrame? {
        // Only diagnostics currently request this. Never scan PCM during ordinary playback.
        meterUntil = SystemClock.elapsedRealtime() + 500L
        return frame
    }
    private val lock = Any()
    companion object {
        // Flite has process-wide state. Keep the fixed test dialogue on its single worker.
        fun testDialogue(lines:List<String>,ready:(List<ShortArray>)->Unit) {
            worker.execute {
                val samples=runCatching { lines.map { requireNotNull(BundledSynth.render(it)) } }.getOrDefault(emptyList())
                Handler(Looper.getMainLooper()).post { ready(samples) }
            }
        }
        private val output = Executors.newSingleThreadExecutor { r -> Thread(r, "quest-voice-output") }
        private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "quest-local-voice") }
    }

    private var warmed=false
    fun warmUp(){
        if(warmed)return
        warmed=true
        worker.execute {
            try { RosieSynth.prepare(app) }
            catch (_:Exception) { /* say() retries with its usual fallback. */ }
            catch (_:LinkageError) { }
        }
    }

    // Only the worker opens and closes RunOptions. UI cancellation and
    // disposal share the same lock so a native handle cannot outlive its run.
    private class Render(val text:String) {
        var options:OrtSession.RunOptions?=null
        var cancelled=false
        var samples:ShortArray?=null
        fun cancel(){
            cancelled=true
            options?.let{runCatching{it.setTerminate(true)}}
            samples?.fill(0)
            samples=null
        }
    }
    private var active:Render?=null
    private var prepared:Render?=null

    private fun generate(job:Render):ShortArray? {
        OrtSession.RunOptions().use { options->
            synchronized(lock){
                if(job.cancelled)return null
                job.options=options
            }
            try {
                return RosieSynth.render(app,job.text,options){synchronized(lock){!job.cancelled}}
            } catch(ex:Exception){
                if(!synchronized(lock){job.cancelled})throw ex
                return null
            } finally {
                synchronized(lock){job.options=null}
            }
        }
    }

    // Speculation is local and silent. Only say() can release an exact prefix
    // of the final, claimed reply to the output thread.
    fun prepareOpening(part:String){
        if(part.isBlank()||part.length>100)return
        val job=Render(part)
        synchronized(lock){prepared?.cancel();prepared=job}
        worker.execute{
            val pcm=try{generate(job)}catch(_:Exception){null}catch(_:LinkageError){null}
            synchronized(lock){if(job.cancelled)pcm?.fill(0) else job.samples=pcm}
        }
    }

    fun discardOpening(){
        synchronized(lock){prepared?.cancel();prepared=null}
    }

    private fun clip(part:String,id:Long):ShortArray? {
        while(generation==id){
            val job=synchronized(lock){
                if(id!=generation)return null
                if(held)null else Render(part).also{active=it}
            }
            if(job==null){Thread.sleep(16);continue}
            try {
                val pcm=generate(job)
                synchronized(lock){
                    if(!job.cancelled)return pcm
                    pcm?.fill(0)
                }
            } finally {
                synchronized(lock){if(active===job)active=null}
            }
        }
        return null
    }

    // Hold both the current clip and any clip being rendered ahead. A false
    // start can resume the same track without repeating a sentence.
    private var held = false
    fun hold(value: Boolean) {
        synchronized(lock) {
            if (held == value) return
            held = value
            if(value){frame=null;active?.cancel()}
            track?.let { runCatching { if (value) it.pause() else it.play() } }
        }
    }

    fun stop() {
        generation++
        engine?.stop()
        synchronized(lock) {
            held = false
            frame = null
            active?.cancel()
            track?.let { runCatching { it.pause(); it.flush() } }
        }
    }

    fun shutdown() {
        discardOpening()
        stop()
        engine?.shutdown()
        engine = null
        ready = false
    }

    fun say(text: String, narration:Narration?=null, complete: (Boolean) -> Unit) {
        stop()
        val id = generation
        val message = text.take(114_000)
        val lead=synchronized(lock){
            val job=prepared
            prepared=null
            if(job!=null&&narration==null&&Narration.quickParts(message).firstOrNull()==job.text){
                active=job
                job
            }else{
                job?.cancel()
                null
            }
        }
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
        fun legacy() {
            if (generation != id) return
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

        worker.execute {
            if (generation != id) return@execute
            var started = false
            val began = SystemClock.elapsedRealtime()
            var playing: java.util.concurrent.Future<Boolean>? = null
            val ok = try {
                val clips=narration?.parts { generation == id } ?: Narration.quickParts(message)
                for (part in clips) {
                    if (generation != id) return@execute
                    val cached=if(!started&&lead!=null)synchronized(lock){
                        if(active===lead)active=null
                        lead.samples.also{lead.samples=null}
                    }else null
                    if(cached!=null)android.util.Log.i("QuestRosie","opening_reused")
                    val samples=cached?:clip(part,id)?:if(generation!=id)return@execute else error("No local samples")
                    // Render at most one part ahead of playback. Never enqueue stale audio.
                    val previousSucceeded = playing?.get() != false
                    if (!previousSucceeded || generation != id) {
                        samples.fill(0)
                        if (generation != id) return@execute
                        error("Audio output failed")
                    }
                    playing = output.submit<Boolean> {
                        try {
                            val completed = play(samples,id,RosieEnglish.RATE)
                            if (completed && narration == null && message == RosieEnglish.PREVIEW)
                                android.util.Log.i("QuestRosie","preview_frames="+samples.size)
                            completed
                        } finally { samples.fill(0) }
                    }
                    if (!started) android.util.Log.i("QuestRosie","ready_ms="+(SystemClock.elapsedRealtime()-began))
                    started = true
                }
                playing?.get() == true
            } catch (ex: Exception) {
                if(generation!=id)return@execute
                android.util.Log.w("QuestRosie","Synthesis failed: "+ex.javaClass.simpleName)
                false
            } catch (_: LinkageError) {
                android.util.Log.w("QuestRosie","Engine unavailable")
                false
            }
            ui.post {
                if (generation == id) {
                    if (ok) android.util.Log.i("QuestRosie","completed")
                    if (!ok && !started) legacy() else done(ok)
                }
            }
        }
    }

    private fun play(pcm: ShortArray, id: Long, rate: Int = 16000): Boolean {
        if (id != generation || pcm.isEmpty()) return false
        val audio = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
        try {
            if (audio.write(pcm, 0, pcm.size) != pcm.size) return false
            synchronized(lock) {
                if (generation != id) return false
                track = audio
                if (!held) audio.play()
            }
            var deadline = SystemClock.elapsedRealtime() + pcm.size * 1000L / rate + 3000L
            var last = SystemClock.elapsedRealtime()
            while (generation == id) {
                val now = SystemClock.elapsedRealtime()
                if (synchronized(lock) { held }) deadline += now - last
                last = now
                if (now >= deadline) return false
                val position = audio.playbackHeadPosition
                if (position >= pcm.size) return true
                if (now < meterUntil) {
                    val sample = SpeechFrame.at(pcm, position, rate)
                    synchronized(lock) {
                        if (generation == id && !held) frame = sample
                    }
                } else if (frame != null) frame = null
                Thread.sleep(20)
            }
            return false
        } finally {
            synchronized(lock) { if (track === audio) { track = null; frame = null } }
            audio.release()
        }
    }
}
