package dev.quest.assistant

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** Pinned local model and one speaker. Runs only on OfflineSpeech's serial worker. */
internal object RosieSynth {
    private const val MODEL_BYTES = 78268016
    private val env by lazy { OrtEnvironment.getEnvironment().also { it.setTelemetry(false) } }
    private var session: OrtSession? = null
    private lateinit var styles: FloatBuffer

    private fun load(app: Context): OrtSession {
        session?.let { return it }
        val profile = app.assets.open("rosie/rosie.f32").use { it.readBytes() }
        check(profile.size == 400*256*4)
        styles = ByteBuffer.wrap(profile).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        // The APK signature authenticates the assets. Avoid a second model copy on disk.
        val model = ByteBuffer.allocateDirect(MODEL_BYTES)
        app.assets.open("rosie/mini.onnx").use { src ->
            val block = ByteArray(65536)
            while (true) {
                val n = src.read(block)
                if (n < 0) break
                model.put(block,0,n)
            }
        }
        check(model.position() == MODEL_BYTES)
        model.flip()
        return OrtSession.SessionOptions().use { opts ->
            opts.setIntraOpNumThreads(3)
            opts.setInterOpNumThreads(1)
            opts.addConfigEntry("session.intra_op.allow_spinning","0")
            opts.addConfigEntry("session.inter_op.allow_spinning","0")
            opts.setMemoryPatternOptimization(false)
            env.createSession(model,opts).also { session = it }
        }
    }

    fun prepare(app:Context) { load(app) }

    fun render(app: Context, text: String, options:OrtSession.RunOptions, current: () -> Boolean): ShortArray? {
        if (!current()) return null
        val phones = BundledSynth.phones(text) ?: return null
        val tokens = RosieEnglish.tokens(phones)
        val model = load(app)
        if (!current()) return null
        val style = FloatArray(256)
        styles.position(text.length.coerceAtMost(399)*256)
        styles.get(style)
        return OnnxTensor.createTensor(env,LongBuffer.wrap(tokens),longArrayOf(1,tokens.size.toLong())).use { ids ->
            OnnxTensor.createTensor(env,FloatBuffer.wrap(style),longArrayOf(1,256)).use { voice ->
                OnnxTensor.createTensor(env,FloatBuffer.wrap(floatArrayOf(RosieEnglish.SPEED)),longArrayOf(1)).use { speed ->
                    model.run(mapOf("input_ids" to ids,"style" to voice,"speed" to speed),options).use { result ->
                        if (!current()) return null
                        val buffer = (result.get(0) as OnnxTensor).floatBuffer
                        require(buffer.remaining() in 2400..RosieEnglish.RATE*60)
                        val samples = FloatArray(buffer.remaining())
                        buffer.get(samples)
                        try { RosieEnglish.pcm(samples) } finally { samples.fill(0f) }
                    }
                }
            }
        }
    }
}
