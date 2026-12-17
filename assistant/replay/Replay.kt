package dev.quest.assistant

import android.os.SystemClock
import dev.quest.assistant.FakeStremio.Screen
import dev.quest.assistant.MediaEvidence.*

private var count=0
private var failures=0
private var filter=""
private fun scenario(name:String,film:Boolean=false,body:FakeStremio.()->Unit){
    if(!name.contains(filter,true))return
    count++
    val env=FakeStremio(film)
    try{env.body()}
    catch(t:Throwable){
        failures++
        System.err.println("FAIL $name at ${SystemClock.now}ms, actions=${env.effects}, last=${android.util.Log.last}")
        t.printStackTrace()
    }
}
private fun FakeStremio.expect(cmd:PlayerCommand,want:MediaEvidence,vararg steps:String, trusted:Boolean=true){
    val result=run(cmd,trusted)
    check(result.evidence==want){"${cmd.op} expected $want got ${result.evidence}: ${result.detail}"}
    check(effects==steps.toList()){"${cmd.op} expected actions ${steps.toList()} got $effects"}
}
private fun FakeStremio.say(text:String,want:MediaEvidence,vararg steps:String){
    say(QuietTranscript(text,.95f,.05f),want,*steps)
}
private fun FakeStremio.say(speech:QuietTranscript,want:MediaEvidence,vararg steps:String){
    val text=speech.text
    val spoken=voice.accept(speech,SystemClock.now,false)
    val cmd=when(spoken){
        BackgroundVoiceWindow.Command.PAUSE->PlayerCommand(PlayerOp.PAUSE)
        BackgroundVoiceWindow.Command.RESUME->PlayerCommand(PlayerOp.RESUME)
        else->{
            check(ContinuousVoice.accept(speech,playing,false,"",MediaRules.normalized(text)=="subtitles")){"Speech gate rejected $text"}
            when(val step=MediaConversation.parse(text)){
                is PlayerCommand->step
                is MediaConversation.Pick->if(step.back)PlayerCommand(PlayerOp.BACK) else error("Unexpected ordinal")
                else->error("Unrouted: $text")
            }
        }
    }
    expect(cmd,want,*steps)
}

private fun transport(){
    for(film in listOf(false,true))for(lag in listOf(0L,180L,420L,530L,760L,925L)){
        scenario("transport repeated film=$film delay=$lag",film){
            delay=lag
            repeat(3){
                screen=Screen.HIDDEN
                say("Pause",PAUSED,"reveal","toggle")
                check(!playing)
                say("Pause",PAUSED)
                say("Carry on",RESUMED,"toggle")
                check(playing)
                say("Play",RESUMED)
            }
        }
    }
    scenario("overlord uninterrupted followups"){
        say("Pause",PAUSED,"reveal","toggle")
        say("Carry on",RESUMED,"toggle")
        screen=Screen.HIDDEN
        say("Audio tracks",MENU,"reveal","audio")
        say("What audio tracks are available?",OPTIONS)
        say("Go back",MENU,"back")
        say("Subtitles",MENU,"subs")
        say("Go back",MENU,"back")
        say("Carry on",RESUMED,"toggle")
        say("Pause",PAUSED,"toggle")
    }
    scenario("movie format-only row",true){
        say("Audio tracks",MENU,"reveal","audio")
        say("What audio tracks are available?",OPTIONS)
        say("English audio",UNVERIFIED)
        say("Go back",MENU,"back")
        say("Main menu",MENU,"home")
        check(screen==Screen.HOME)
    }
    scenario("warming up transient child"){
        lostChild=2
        say("Pause",PAUSED,"reveal","toggle")
    }
    scenario("wrong movie version",true){
        service.packageManager.version="other"
        say("Pause",UNVERIFIED,"reveal")
    }
    scenario("ambiguous toggle"){duplicate=true;say("Pause",UNVERIFIED,"reveal")}
    scenario("buffering is not pause"){screen=Screen.PLAYER;loading=true;say("Pause",UNVERIFIED)}
    scenario("manual pause no blind resume"){playing=false;screen=Screen.PLAYER;say("Play",UNVERIFIED)}
    scenario("accepted toggle never takes effect"){screen=Screen.PLAYER;swallow=true;say("Pause",UNVERIFIED,"toggle")}
    scenario("rejected click"){screen=Screen.PLAYER;reject=true;say("Pause",UNVERIFIED,"toggle")}
    scenario("hidden without binding"){expect(PlayerCommand(PlayerOp.PAUSE),UNVERIFIED,trusted=false)}
}

private fun menus(){
    for(same in listOf(false,true))for(small in listOf(true,false)){
        scenario("audio window same=$same compact=$small"){
            compact=small;sameWindow=same
            say("Audio tracks",MENU,"reveal","audio")
            say("Current audio",UNVERIFIED)
            say("Close this menu",MENU,"back")
            check(parent==null&&service.window==10)
        }
    }
    scenario("alternate disabled sheet"){
        subtitle=""; languages=listOf("Japanese")
        say("Subtitles",MENU,"reveal","subs")
        say("Current subtitles",OPTIONS)
        say("Turn subtitles off",TRACK)
        say("Scroll down",UNVERIFIED)
        say("Go back",MENU,"back")
    }
    scenario("episode exit and nested season tabs"){
        say("Back to the episode list",MENU,"reveal","episodes")
        expect(PlayerCommand(PlayerOp.DOWN,episodeTitle="Fixture"),MOVED,"down")
        expect(PlayerCommand(PlayerOp.UP,episodeTitle="Fixture"),MOVED,"up")
        check(page==0)
    }
    scenario("focus is not selection"){
        say("Subtitles",MENU,"reveal","subs")
        say("Move down one",MOVED,"focus-1")
        check(focus==1&&subtitle=="English")
    }
    scenario("long picker, one viewport only"){
        longList=true
        say("Subtitles",MENU,"reveal","subs")
        say("Scroll down",MOVED,"down")
        say("Scroll up",MOVED,"up")
        say("Scroll up",BOUNDARY)
    }
    scenario("verified English French off restore"){
        compact=false;showDelay=true;languages=listOf("English","French")
        say("Subtitles",MENU,"reveal","subs")
        say("English subtitles",TRACK)
        say("French subtitles",TRACK,"subtitle-French")
        say("Turn subtitles off",TRACK,"source")
        say("English subtitles",TRACK,"subtitle-English")
        check(subtitle=="English")
    }
    scenario("Japanese then English with no checked marker"){
        say("Subtitles",MENU,"reveal","subs")
        val start=SystemClock.now
        say("Japanese subtitles",UNVERIFIED,"subtitle-Japanese")
        check(subtitle=="Japanese"&&SystemClock.now-start<3000L)
        say("English subtitles",UNVERIFIED,"subtitle-English")
        check(subtitle=="English")
    }
    scenario("marked tracks with two-track preflight and final reread"){
        compact=false;marked=true;showDelay=true;languages=listOf("English","French")
        say("Japanese audio with French subtitles",TRACK,"reveal","audio","back","subs","back",
            "audio","audio-Japanese","back","subs","subtitle-French","back","audio","back")
        check(track=="Japanese"&&subtitle=="French"&&screen==Screen.PLAYER)
    }
    scenario("missing language stops before soundtrack change"){
        say("Japanese audio with French subtitles",UNVERIFIED,"reveal","audio","back","subs")
        check(track=="English")
    }
}

private fun interruptions(){
    for(at in listOf(0L,200L,800L,1700L)){
        scenario("stop during verification $at"){
            var before=0
            later(at){before=effects.size;runner?.cancel("Stopped",STOPPED)}
            val outcome=run(PlayerCommand(PlayerOp.PAUSE))
            check(outcome.evidence==STOPPED&&effects.size==before)
        }
    }
    scenario("stop during list scan"){
        longList=true;screen=Screen.SUBS
        later(250){runner?.cancel("Stopped",STOPPED)}
        say("Japanese subtitles",STOPPED,"down")
    }
    scenario("permission revoked"){later(10){granted=false};say("Pause",INTERRUPTED,"reveal")}
    scenario("screen off"){later(50){service.power.isInteractive=false};say("Pause",INTERRUPTED,"reveal")}
    scenario("episode changes in same window"){later(100){stale=true};say("Pause",INTERRUPTED,"reveal")}
    scenario("other package"){later(10){service.front=false};say("Pause",INTERRUPTED,"reveal")}
    scenario("unexpected dialog"){later(100){screen=Screen.DIALOG;service.window=91};say("Audio tracks",INTERRUPTED,"reveal")}
}

private fun speech(){
    scenario("speech endpoint and brief controls"){
        val e=QuietEndpoint(32,5,adaptive=true)
        repeat(8){e.accept(true)}
        repeat(31){check(e.accept(false)!=QuietEndpoint.Event.COMPLETE)}
        check(e.accept(false)==QuietEndpoint.Event.COMPLETE)
        check(ContinuousVoice.briefAllowed(QuietTranscript("Audio tracks",.94f,.08f),false))
    }
    scenario("weak audio tracks only recovered by agreement"){
        val first=QuietTranscript("Audio tracks",.61f,.1f)
        val second=first.copy(confidence=.92f)
        check(!ContinuousVoice.accept(first,true,false,"",true))
        check(ContinuousVoice.retryPicker(first))
        val recovered=requireNotNull(ContinuousVoice.recoverPicker(first,second))
        check(recovered==second)
        say(recovered,MENU,"reveal","audio")
        for(other in listOf("Japanese audio","Go back","Subtitles","Play","Turn them on")){
            check(ContinuousVoice.recoverPicker(first,second.copy(text=other))==first)
        }
    }
    for(same in listOf(true,false)){
        scenario("repeat transport then recovered audio and Japanese then English same=$same"){
            sameWindow=same
            delay=530L
            repeat(2){
                screen=Screen.HIDDEN
                say("Pause",PAUSED,"reveal","toggle")
                say("Carry on",RESUMED,"toggle")
            }
            screen=Screen.HIDDEN
            val first=QuietTranscript("Audio tracks",.61f,.1f)
            val pass=requireNotNull(ContinuousVoice.retryMode(first,true,22_000,false,true,false))
            check(pass==ContinuousVoice.Retry.PICKER)
            val result=requireNotNull(ContinuousVoice.resolveRetry(pass,first,first.copy(confidence=.89f)))
            check(ContinuousVoice.briefAllowed(result,false))
            say(result,MENU,"reveal","audio")
            say("Go back",MENU,"back")
            say("Subtitles",MENU,"subs")
            for(language in listOf("Japanese","English")){
                val start=SystemClock.now
                say("$language subtitles",UNVERIFIED,"subtitle-$language")
                check(subtitle==language&&SystemClock.now-start<3000L)
            }
            check(!playing&&track=="English")
        }
    }
    scenario("local decoder retry modes preserve nearby media limits"){
        val audio=QuietTranscript("Audio tracks",.62f,.1f)
        val clean=audio.copy(confidence=.94f)
        fun mode(a:QuietTranscript,st:Boolean)=ContinuousVoice.retryMode(a,st,22_000,false,false,false)
        check(mode(audio,false)==null)
        check(mode(audio,true)==ContinuousVoice.Retry.PICKER)
        check(mode(clean,true)==null)
        check(mode(clean.copy(text="Subtitles"),true)==null)
        check(ContinuousVoice.resolveRetry(requireNotNull(mode(audio,true)),audio,clean)==clean)
        check(ContinuousVoice.resolveRetry(ContinuousVoice.Retry.SEARCH,audio,clean)==audio)
        check(!ContinuousVoice.recoveryBudget(5000,true,true))
        check(ContinuousVoice.retryMode(audio,true,65_000,false,false,false)==null)
    }
    scenario("duplicate English and changed ordinals refuse to select"){
        screen=Screen.SUBS;languages=listOf("English","English")
        say("English subtitles",UNVERIFIED)
        languages=listOf("Japanese","French")
        expect(PlayerCommand(PlayerOp.PICK,index=1,choices=listOf(TrackSpec("ja"),TrackSpec("en"))),UNVERIFIED)
    }
    scenario("same-window precondition change ends a pending action"){
        screen=Screen.PLAYER
        later(300){stale=true}
        say("Pause",INTERRUPTED)
    }
    scenario("echo and quoted commands"){
        val v=QuietTranscript("Audio tracks",.93f,.05f)
        check(!ContinuousVoice.accept(v,true,false,"Available audio tracks include English",true))
        for(s in listOf("Don't open subtitles","He said pause","“Play”","How do I change subtitles?")){
            check(PlayerWords.parse(s)==null&&MediaConversation.control(s)==null)
        }
    }
}

fun main(args:Array<String>){
    filter=args.joinToString(" ")
    transport();menus();interruptions();speech()
    check(count>0){"No matching scenario"}
    println("Synthetic Stremio replay: ${count-failures}/$count passed, $failures failed")
    check(failures==0)
}
