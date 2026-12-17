package dev.quest.assistant

internal fun latencyScenarios(){
    val accept={v:QuietTranscript?,n:Int->QuietDecoder.retain(v,n,false,true,false)}
    val barge={v:QuietTranscript?,n:Int->QuietDecoder.retain(v,n,false,true,true)}
    val clip=ShortArray(32000)
    scenario("media audio follows speech without interrupting the decoder or setting a level"){
        for(app in listOf(MediaApp.YOUTUBE,MediaApp.STREMIO)){
            val target=PlaybackTarget(app,app.packages.first(),1)
            var muted=false
            val changes=mutableListOf<String>()
            val audio=SpeechMediaMute({SpeechMediaMute.State(muted,if(muted)0 else 12,true)},
                {muted=it},{changes.add(it)})
            val gate=SpeechMuteGate()
            var now=0L
            fun run(voice:Boolean,count:Int){
                repeat(count){
                    now+=20
                    when(gate.accept(voice)){
                        true->audio.begin(now,target)
                        false->audio.release()
                        null->Unit
                    }
                }
            }
            run(true,2);run(false,12)
            check(!muted)
            run(true,3)
            check(muted)
            run(false,11)
            check(muted)
            run(false,1)
            check(!muted)
            run(true,4)
            check(muted)
            audio.check(now,null,false)
            check(!muted&&changes==listOf("on","off","on","off"))
        }
    }
    scenario("latency short runaway cannot swallow a complete language request"){
        val valid=QuietTranscript("English subtitles",.92f,.1f)
        val runaway=QuietTranscript("english subtitles ".repeat(40),.97f,.04f)
        check(runaway.usableForControl())
        check(!ContinuousVoice.accept(runaway,false,false,"",true))
        QuietNative.reset(runaway,valid,null)
        val heard=QuietDecoder.decode(clip,false,false,true,{false},accept)
        check(heard==valid&&QuietNative.calls==listOf("fast","wide","full"))
        check(ContinuousVoice.accept(heard,false,false,"",true))
        check(!ContinuousVoice.accept(heard,false,false,"English subtitles",true))
        QuietNative.reset(runaway,runaway,null)
        check(QuietDecoder.decode(clip,false,false,true,{false},accept)==null)
        QuietNative.reset(runaway,valid,null)
        check(QuietDecoder.finishPreview(clip,runaway,{false},accept){}==valid)
        check(QuietNative.calls==listOf("wide","full"))
        check(QuietDecoder.finishPreview(clip,runaway,{true},accept){error("stale")}==null)
    }
    scenario("latency limited preview never releases a control prefix"){
        val unsafe=QuietTranscript("Resume",.99f,.01f)
        val valid=QuietTranscript("English subtitles",.94f,.06f)
        QuietNative.reset(unsafe,valid,null)
        QuietNative.limited=true
        val preview=QuietDecoder.Preview()
        preview.start(clip,clip.size,java.util.concurrent.atomic.AtomicBoolean(),accept,true)
        check(preview.pending())
        val result=QuietDecoder.finishPreview(clip,preview.await(),{false},accept,preview.limited){}
        preview.invalidate()
        check(result==valid&&QuietNative.calls==listOf("fast","wide","full"))
    }
    scenario("overflow uses full audio and never acts on its prefix"){
        val valid=QuietTranscript("English subtitles",.66f,.03f)
        QuietNative.reset(QuietTranscript("Resume",.9f,.01f),null,null)
        QuietNative.limited=true
        QuietNative.wide=valid
        check(QuietDecoder.decode(clip,false,false,true,{false},accept)==valid)
        check(QuietNative.calls==listOf("fast","wide"))
        QuietNative.reset(null,valid,null)
        check(QuietDecoder.decode(clip,false,false,true,{false},accept)==valid)
        check(QuietNative.calls==listOf("fast","full"))
    }
    scenario("short search recovery cannot promote a player action"){
        val pass=ContinuousVoice.Retry.SEARCH
        for(word in listOf("Pause","English subtitles","Stop","Search YouTube for Markiplier")){
            val v=QuietTranscript(word,.92f,.03f)
            QuietNative.reset(null,v,null)
            val result=QuietDecoder.retry(clip,pass,null){false}
            check((result==v)==(word=="Stop"||word.startsWith("Search")))
            check(QuietNative.calls==listOf("search"))
        }
    }
    scenario("latency resumed speech cancels only the stale native preview"){
        val started=java.util.concurrent.CountDownLatch(1)
        val resume=java.util.concurrent.CountDownLatch(1)
        val spoken=QuietTranscript("Japanese subtitles",.88f,.1f)
        QuietNative.reset(spoken,null,null)
        var id=0L
        QuietNative.onPreview={ticket->
            id=ticket
            started.countDown()
            check(resume.await(3,java.util.concurrent.TimeUnit.SECONDS))
        }
        val preview=QuietDecoder.Preview()
        val stopped=java.util.concurrent.atomic.AtomicBoolean()
        preview.start(clip,clip.size,stopped,accept,true)
        try{
            check(started.await(3,java.util.concurrent.TimeUnit.SECONDS))
            preview.invalidate()
            check(!preview.pending()&&id>0&&QuietNative.cancelled==id)
        }finally{resume.countDown()}
        // The next committed decode serializes behind the cancelled pass.
        check(QuietDecoder.decode(clip,false,false,true,{false},accept)==spoken)
        QuietNative.onPreview=null
    }
    scenario("latency short recovery respects ordinary decision boundaries"){
        val long=QuietTranscript("A very long dictation sentence ".repeat(23).trim(),.97f,.04f)
        for (phrase in listOf("I approve","Deny","Do not change subtitles","Stop listening")){
            val complete=QuietTranscript(phrase,.94f,.05f)
            QuietNative.reset(complete,QuietTranscript("English subtitles",.97f,.03f),null)
            check(QuietDecoder.decode(clip,false,false,true,{false},accept)==complete)
            check(QuietNative.calls==listOf("fast"))
            check(ContinuousVoice.localPlayer(complete)==null&&PlayerWords.parse(phrase)==null)
        }
        QuietNative.reset(long,long,null)
        check(QuietDecoder.decode(ShortArray(171000),false,false,true,{false},accept)==long)
    }
    scenario("latency fast Stop wins without waiting on slow dictation"){
        for(phrase in listOf("Stop","Stop listening","Cancel","Abort")){
            val stop=QuietTranscript(phrase,.42f,.12f)
            QuietNative.reset(stop,QuietTranscript("Resume",.99f,.02f),null)
            check(QuietDecoder.stremioProbe(ShortArray(32000))==stop)
            check(QuietNative.calls==listOf("fast"))
            check(barge(stop,32000))
            check(!QuietDecoder.retain(stop,32000,false,false,false))
        }
    }
    scenario("latency negated and incomplete cancellation still needs full context"){
        val final=QuietTranscript("I did not say stop",.95f,.12f)
        for(uncertain in listOf(QuietTranscript("Stop",.34f,.12f),QuietTranscript("Stop",.66f,.81f),
            QuietTranscript("Stop or not",.57f,.1f))){
            QuietNative.reset(uncertain,final,null)
            check(QuietDecoder.decode(clip,false,false,true,{false},accept)==final)
            check(QuietNative.calls==listOf("fast","full"))
        }
    }
    scenario("latency long turn retains full context"){
        val final=QuietTranscript("Tell me a long story",.95f,.1f)
        QuietNative.reset(QuietTranscript("Pause",.95f,.1f),final,null)
        check(QuietDecoder.decode(ShortArray(170000),false,false,true,{false},accept)==final)
        check(QuietNative.calls==listOf("full"))
    }
    scenario("latency busy interruption only releases Stop and retains short fallback"){
        val stop=QuietTranscript("Stop",.42f,.12f)
        val play=QuietTranscript("Play",.91f,.12f)
        QuietNative.reset(stop,play,null)
        check(QuietDecoder.interrupt(clip){false}==stop&&QuietNative.calls==listOf("fast"))
        QuietNative.reset(play,stop,null)
        check(QuietDecoder.interrupt(clip){false}==stop&&QuietNative.calls==listOf("fast","short"))
        QuietNative.reset(play,play,null)
        check(QuietDecoder.interrupt(clip){false}==null)
        QuietNative.reset(stop,stop,null)
        check(QuietDecoder.interrupt(clip){true}==null&&QuietNative.calls.isEmpty())
    }
    scenario("latency Stremio barge-in commits only exact local steps at 45 percent"){
        val tracks=QuietTranscript("Audio tracks",.45f,.10f)
        val fallback=QuietTranscript("I meant something else",.91f,.05f)
        QuietNative.reset(tracks,fallback,null)
        check(QuietDecoder.finishPreview(clip,tracks,{false},barge){error("unneeded fallback")}==tracks)
        check(QuietNative.calls.isEmpty())
        check(QuietDecoder.decode(clip,false,false,true,{false},barge)==tracks)
        check(QuietNative.calls==listOf("fast"))
        check(!QuietDecoder.retain(tracks,32000,false,false,true))
        check(!barge(tracks.copy(text="Search YouTube"),32000))
        val weak=tracks.copy(confidence=.44f)
        QuietNative.reset(weak,fallback,null)
        check(QuietDecoder.finishPreview(clip,weak,{true},barge){error("stale fallback")}==null)
        check(QuietNative.calls.isEmpty())
        check(QuietDecoder.finishPreview(clip,weak,{false},barge){}==fallback)
        check(QuietNative.calls==listOf("full"))
    }
}
