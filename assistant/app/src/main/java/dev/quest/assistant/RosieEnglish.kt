package dev.quest.assistant

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/** CMU phones to the English IPA input of the pinned Kitten TTS Mini model. */
internal object RosieEnglish {
    const val PREVIEW = "Hey, you. Good to have you back. What should we watch tonight?"
    const val RATE = 24000
    // Calibrated with the pinned speaker and the 12-word preview after pcm().
    // The model's duration prediction is nonlinear. 1.188 gives about 190 WPM.
    const val SPEED = 1.188f
    private val vowels = mapOf(
        "aa" to "ɑː", "ae" to "æ", "ah" to "ʌ", "ao" to "ɔː", "aw" to "aʊ",
        "ax" to "ə", "ay" to "aɪ", "eh" to "ɛ", "er" to "ɜː", "ey" to "eɪ",
        "ih" to "ɪ", "iy" to "iː", "ow" to "oʊ", "oy" to "ɔɪ", "uh" to "ʊ", "uw" to "uː")
    private val sounds = mapOf(
        "ch" to "tʃ", "dh" to "ð", "dx" to "ɾ", "g" to "ɡ", "hh" to "h",
        "jh" to "dʒ", "ng" to "ŋ", "r" to "ɹ", "sh" to "ʃ", "th" to "θ",
        "y" to "j", "zh" to "ʒ", "el" to "əl", "en" to "ən", "em" to "əm")
    // Token indices are fixed model data. Keep duplicate punctuation positions.
    private val ids = ("$;:,.!?¡¿—…\"«»\"\" ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz" +
        "ɑɐɒæɓʙβɔɕçɗɖðʤəɘɚɛɜɝɞɟʄɡɠɢʛɦɧħɥʜɨɪʝɭɬɫɮʟɱɯɰŋɳɲɴøɵɸθœɶʘɹɺɾɻʀʁɽʂʃʈʧʉʊʋⱱʌɣɤʍχʎʏʑʐʒʔʡʕʢǀǁǂǃˈˌːˑʼʴʰʱʲʷˠˤ˞↓↑→↗↘'̩'ᵻ")
        .withIndex().associate { it.value to it.index.toLong() }

    fun ipa(phones: String): String {
        val parts = mutableListOf<String>()
        for (word in phones.split('|')) {
            val syllables = StringBuilder()
            var accent = false
            for (unit in word.split(' ')) {
                val key = unit.removeSuffix("1")
                if (key.isBlank() || key == "pau") continue
                if (key.length == 1 && key[0] in ",.?!:;") {
                    syllables.append(' ').append(key)
                    continue
                }
                val stressed = key != unit
                val vowel = vowels[key]
                if (vowel != null) {
                    if (stressed && key != "ax") {
                        syllables.append(if (accent) 'ˌ' else 'ˈ')
                        accent = true
                    }
                    syllables.append(when {
                        key == "er" -> if (stressed) "ɜːɹ" else "ɚ"
                        !stressed && key == "ah" -> "ə"
                        !stressed && key == "iy" -> "i"
                        !stressed && key == "uw" -> "u"
                        else -> vowel
                    })
                } else syllables.append(sounds[key] ?: key)
            }
            if (syllables.isNotBlank()) parts.add(syllables.toString().trim())
        }
        return parts.joinToString(" ")
    }

    fun tokens(phones: String): LongArray {
        val phonemes = ipa(phones)
        require(phonemes.any(Char::isLetter) && phonemes.length <= 480)
        return longArrayOf(0) + phonemes.map { ids.getValue(it) }.toLongArray() + longArrayOf(10, 0)
    }

    // Keep adjacent short sentences together. Prefer clause breaks over cutting words.
    fun parts(text: String): List<String> {
        val clean = text.replace(Regex("[*_`#]"),"").replace(Regex("""\s+""")," ").trim()
        val result = mutableListOf<String>()
        for (part in SpeechParts.chunks(clean)) {
            var rest = part
            while (rest.length > 140) {
                val boundary = (139 downTo 40).firstOrNull { rest[it] == ' ' && rest[it-1] in ".?!,;:" }
                    ?: rest.lastIndexOf(' ', 139).takeIf { it >= 30 } ?: 140
                result.add(rest.take(boundary))
                rest = rest.drop(boundary).trimStart()
            }
            if (rest.any(Char::isLetterOrDigit)) result.add(rest)
        }
        return result
    }

    fun pcm(wave: FloatArray): ShortArray {
        require(wave.size in 2400..RATE*60)
        // Remove DC, normalize with headroom, and keep a short natural tail.
        var previous = wave[0]
        var filtered = 0f
        var peak = 0f
        var energy = 0.0
        var end = 0
        for (i in wave.indices) {
            val sample = wave[i]
            require(sample.isFinite())
            filtered = sample - previous + .982f * filtered
            previous = sample
            wave[i] = filtered
            peak = maxOf(peak,abs(filtered))
            energy += filtered * filtered
            if (abs(filtered) > .003f) end = i + 1
        }
        require(end > 0 && peak.isFinite())
        val gain = min(.95 / peak, .092 / sqrt(energy / wave.size)) * 32767
        val length = min(wave.size, end + 3600)
        return ShortArray(length) { i ->
            val fade = min(1.0,min(i,length-1-i)/168.0)
            (wave[i]*gain*fade).toInt().toShort()
        }
    }
}
