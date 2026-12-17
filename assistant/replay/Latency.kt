package dev.quest.assistant

internal fun latencyScenarios(){
    val accept={v:QuietTranscript?,n:Int->QuietDecoder.retain(v,n,false,true,false)}
    val barge={v:QuietTranscript?,n:Int->QuietDecoder.retain(v,n,false,true,true)}
    val clip=ShortArray(32000)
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
