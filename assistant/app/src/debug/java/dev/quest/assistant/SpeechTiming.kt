package dev.quest.assistant

import android.os.SystemClock

/** Local, synthetic-only comparison. No Activity, microphone, network or device actions. */
internal object SpeechTiming {
    @JvmStatic fun main(args:Array<String>){
        if(args.contentEquals(arrayOf("rosie"))){
            for(line in listOf(RosieEnglish.PREVIEW, "Your battery is at 52 percent.", "Play the next episode.")){
                val phones=checkNotNull(BundledSynth.phones(line))
                println("ROSIE "+line.length+" "+RosieEnglish.tokens(phones).joinToString(","))
            }
            return
        }
        require(args.size==1 && args.single() in listOf("baseline","candidate","profile"))
        val profile=args.single()=="profile"
        val fast=args.single()=="candidate"
        check(QuietNative.prepare("/data/local/tmp/quest-voice-bench-v34/model.bin"))
        val phrases=listOf("Play Overlord season one episode one",
            "I want to watch Breaking Bad season one episode one",
            "Play the next episode","What time is it","Tell me about the weather tomorrow",
            "Please play season one episode two of Overlord")
        val regex=Regex("[^a-z0-9]+")
        fun words(s:String)=s.lowercase(java.util.Locale.ROOT).replace(regex," ").trim()
            .replace(Regex("\\b1\\b"),"one").replace(Regex("\\b2\\b"),"two")
        // Warm up once, then alternate the phrase order across passes.
        for(round in 0..2)for(index in when(round){
            0->listOf(0)
            1->phrases.indices.toList()
            else->phrases.indices.reversed().toList()
        }){
            val expected=phrases[index]
            val samples=checkNotNull(BundledSynth.render(expected))
            val clip=ShortArray(maxOf(32000,samples.size+9600))
            samples.copyInto(clip,4800)
            samples.fill(0)
            if(profile){
                if(round==1)for(ctx in listOf(192,224,256,288,320,352,384,448,512,640)){
                    if(ctx*320<clip.size+4800)continue
                    val metrics=FloatArray(2)
                    val start=SystemClock.elapsedRealtime()
                    val text=QuietNative.decodeFast(clip,metrics,ctx).orEmpty()
                    val elapsed=SystemClock.elapsedRealtime()-start
                    val match=words(text)==words(expected)
                    val accepted=QuietTranscript(text,metrics[0],metrics[1]).usableForControl()
                    println("PROFILE case=$index ctx=$ctx ms=$elapsed exact=$match control=$accepted")
                }
                clip.fill(0)
                continue
            }
            var retry=false
            val start=SystemClock.elapsedRealtime()
            val heard=QuietDecoder.decode(clip,false,false,fast,{false}){retry=true}
            val elapsed=SystemClock.elapsedRealtime()-start
            val exact=heard!=null && words(heard.text)==words(expected)
            val usable=heard?.usableForPrompt()==true
            val control=heard?.usableForControl()==true
            clip.fill(0)
            if(round>0)println("VOICE round=$round case=$index samples="+clip.size+
                " ms=$elapsed exact=$exact prompt=$usable control=$control fallback=$retry")
        }
    }
}
