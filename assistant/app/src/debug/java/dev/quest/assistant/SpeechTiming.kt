package dev.quest.assistant

import android.os.SystemClock

/** Local, synthetic-only comparison. No Activity, microphone, network or device actions. */
internal object SpeechTiming {
    // The exact same 3.5 s samples feed each independent pass and the full production path.
    // Only the raw JNI calls expose their limit flag. The production path can recover internally.
    private fun retryStudy(){
        val commands=VoiceLevelRounds.prompts+"Subtitles"
        val phrases=commands+listOf("Do not pause","The audio track sounds great")
        val modes=listOf("320","448","full","candidate")
        val lead=QuietEndpoint.SAMPLE_RATE*4/10
        for((index,phrase) in phrases.withIndex()){
            val samples=checkNotNull(BundledSynth.render(phrase))
            val clip=ShortArray(VoiceLevelRounds.FRAMES*QuietEndpoint.FRAME_SAMPLES)
            try{
                check(clip.size==56_000&&samples.isNotEmpty()&&lead+samples.size<=clip.size)
                samples.copyInto(clip,lead)
                val expected=if(index<commands.size)checkNotNull(MediaConversation.parse(phrase)) else null
                if(index==0)QuietNative.decodeFast(clip,FloatArray(3),320)
                // Vary which pass runs first to distribute warm-up and thermal effects.
                for(i in modes.indices){
                    val mode=modes[(index+i)%modes.size]
                    val metrics=FloatArray(3)
                    var limit="na"
                    val start=SystemClock.elapsedRealtime()
                    val heard=if(mode=="candidate")QuietDecoder.stremioProbe(clip) else {
                        val text=if(mode=="full")QuietNative.decode(clip,metrics,false,false)
                            else QuietNative.decodeFast(clip,metrics,mode.toInt())
                        val limited=metrics[2]!=0f||(text!=null&&text.length>500)
                        limit=limited.toString()
                        if(limited||text.isNullOrBlank()||metrics.any{!it.isFinite()})null
                        else QuietTranscript(text.trim(),metrics[0],metrics[1])
                    }
                    val elapsed=SystemClock.elapsedRealtime()-start
                    val parsed=heard?.let{MediaConversation.parse(it.text)}
                    val match=expected!=null&&parsed==expected
                    val command=BackgroundVoiceWindow(0,true).accept(heard,SystemClock.elapsedRealtime(),false)
                    val allowed=command==BackgroundVoiceWindow.Command.PAUSE||command==BackgroundVoiceWindow.Command.RESUME||
                        ContinuousVoice.accept(heard,true,false,"",true)
                    println("RETRY case=$index mode=$mode ms=$elapsed limit=$limit match=$match allowed=$allowed")
                }
            }finally{clip.fill(0);samples.fill(0)}
        }
    }

    private fun flowCase(clip:ShortArray,index:Int,mix:String,expected:MediaConversation.Step?){
        val start=SystemClock.elapsedRealtime()
        val heard=QuietDecoder.stremioProbe(clip)
        val match=heard?.let{MediaConversation.parse(it.text)}==expected
        val command=BackgroundVoiceWindow(0,true).accept(heard,SystemClock.elapsedRealtime(),false)
        val allowed=command==BackgroundVoiceWindow.Command.PAUSE||command==BackgroundVoiceWindow.Command.RESUME||
            ContinuousVoice.accept(heard,true,false,"",true)
        val elapsed=SystemClock.elapsedRealtime()-start
        println("FLOW mix=$mix case=$index ms=$elapsed match=$match allowed=$allowed recovered="+
            (heard?.recoveredTrack!=null))
    }

    private fun stremio(flow:Boolean){
        val dialogue="We arrived just before the rain began."
        val phrases=listOf("Audio tracks","Subtitles","English subtitles","Japanese subtitles","Pause","Carry on")+
            if(flow)listOf("Open audio tracks","The audio track sounds great","I use English subtitles sometimes",
                "Do not open subtitles",dialogue) else emptyList()
        val background=checkNotNull(BundledSynth.render(dialogue))
        check(background.isNotEmpty())
        for((index,phrase) in phrases.withIndex()){
            val samples=checkNotNull(BundledSynth.render(phrase))
            val clip=ShortArray(maxOf(32000,samples.size+9600))
            check(samples.isNotEmpty()&&clip.size<=64000)
            samples.copyInto(clip,4800)
            samples.fill(0)
            val expected=if(index<7)checkNotNull(MediaConversation.parse(phrase)) else null
            if(index==0)QuietDecoder.decode(clip,false,false,true,{false},{_,_->true})
            // Check that retiring a speculative decode leaves the next job usable.
            // This standalone synthetic process never starts a live recorder.
            if(flow&&index==2){
                val window=QuietDecoder.context(clip.size)
                QuietNative.cancelPreview(1L)
                check(QuietNative.decodePreview(clip,FloatArray(3),window,1L)==null)
                check(!QuietNative.decodePreview(clip,FloatArray(3),window,2L).isNullOrBlank())
            }
            for(mix in listOf("clean","mixed")){
                if(mix=="mixed")for(i in clip.indices){
                    // The final negative contains the competing dialogue alone.
                    clip[i]=if(index==10)(clip[i]/8).toShort()
                        else (clip[i]+background[i%background.size]/8).coerceIn(-32768,32767).toShort()
                }
                if(flow){
                    flowCase(clip,index,mix,expected)
                    continue
                }
                for(mode in listOf("fast","full","beam")){
                    if(mode=="beam"&&index>=4)continue
                    val start=SystemClock.elapsedRealtime()
                    val heard=when(mode){
                        "fast"->QuietDecoder.decode(clip,false,false,true,{false},{_,_->true})
                        "full"->QuietDecoder.decode(clip,false,false,false,{false})
                        else->{
                            // Measure the second opinion independently of the first result.
                            val metrics=FloatArray(2)
                            QuietNative.decodeTrack(clip,metrics,512)?.let{QuietTranscript(it.trim(),metrics[0],metrics[1])}
                        }
                    }
                    val elapsed=SystemClock.elapsedRealtime()-start
                    val exact=heard!=null&&MediaConversation.parse(heard.text)==expected
                    val accepted=exact&&heard!=null&&heard.usableForControl()&&
                        heard.confidence in .80f..1f&&heard.noSpeech in 0f..0.35f
                    println("STREMIO mix=$mix case=$index mode=$mode ms=$elapsed exact=$exact control=$accepted")
                }
            }
            clip.fill(0)
        }
        background.fill(0)
    }

    @JvmStatic fun main(args:Array<String>){
        if(args.contentEquals(arrayOf("rosie"))){
            for(line in listOf(RosieEnglish.PREVIEW, "Your battery is at 52 percent.", "Play the next episode.")){
                val phones=checkNotNull(BundledSynth.phones(line))
                println("ROSIE "+line.length+" "+RosieEnglish.tokens(phones).joinToString(","))
            }
            return
        }
        require(args.size==1 && args.single() in listOf("baseline","candidate","profile","stremio","stremio-flow","retry-study"))
        val profile=args.single()=="profile"
        val fast=args.single()=="candidate"
        check(QuietNative.prepare("/data/local/tmp/quest-voice-bench-v34/model.bin"))
        if(args.single()=="retry-study")return retryStudy()
        if(args.single()=="stremio"||args.single()=="stremio-flow")return stremio(args.single()=="stremio-flow")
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
