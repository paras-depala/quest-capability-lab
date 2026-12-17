package dev.quest.assistant

import android.os.SystemClock
import dev.quest.assistant.FakeStremio.Screen
import dev.quest.assistant.MediaEvidence.*

private var count=0
private var failures=0
private var filter=""
internal fun scenario(name:String,film:Boolean=false,body:FakeStremio.()->Unit){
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
    val local=ContinuousVoice.localPlayer(speech)
    val cmd=when(spoken){
        BackgroundVoiceWindow.Command.PAUSE->PlayerCommand(PlayerOp.PAUSE)
        BackgroundVoiceWindow.Command.RESUME->PlayerCommand(PlayerOp.RESUME)
        else->{
            check(ContinuousVoice.accept(speech,playing,false,"",true)){"Speech gate rejected $text"}
            when(val step=local?:MediaConversation.parse(text)){
                is MediaConversation.Control->PlayerCommand(if(step.value==PlaybackControl.PAUSE)PlayerOp.PAUSE else PlayerOp.RESUME)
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

// The identical sequence must work before and after the handle becomes visible.
private fun pgsMenus(handle:Boolean){
    for(same in listOf(true,false))for(expanded in listOf(false,true)){
        scenario("PGS dialog handle=$handle same=$same expanded=$expanded"){
            sameWindow=same;compact=!handle;pgs=true;showAdjustments=expanded
            say("Subtitles",MENU,"reveal","subs")
            showAdjustments=true
            say("Japanese subtitles",TRACK,"subtitle-Japanese")
            say("English subtitles",TRACK,"subtitle-English")
            say("Close subtitles",MENU,"back")
            autoDismissAudio=true
            say("Open audio tracks",MENU,"audio")
            say("Switch to Japanese",UNVERIFIED,"audio-Japanese")
            check(!playing&&knownPause)
            say("Resume",RESUMED,"toggle")
        }
    }
}

private fun menus(){
    pgsMenus(true)
    pgsMenus(false)
    for(same in listOf(false,true)){
        for(stuck in listOf(false,true)){
            scenario("PGS Signs and Songs Japanese then English same=$same stuck=$stuck"){
                sameWindow=same;pgs=true;showAdjustments=true
                subtitleSources=mapOf("Japanese" to "English (Signs & Songs)")
                say("Subtitles",MENU,"reveal","subs")
                say("Japanese subtitles",UNVERIFIED,"subtitle-Japanese")
                check(subtitle=="Japanese")
                swallow=stuck
                say("English subtitles",if(stuck)UNVERIFIED else TRACK,"subtitle-English")
                check(subtitle==if(stuck)"Japanese" else "English")
                if(!stuck)say("English subtitles",TRACK)
                swallow=false
                say("Close subtitles",MENU,"back")
                say("Resume",RESUMED,"toggle")
            }
        }
        scenario("PGS Signs and Songs marked left language overrides source same=$same"){
            sameWindow=same;pgs=true;showAdjustments=true;marked=true
            subtitleSources=mapOf("Japanese" to "English (Songs and Signs)")
            say("Subtitles",MENU,"reveal","subs")
            say("Japanese subtitles",TRACK,"subtitle-Japanese")
            say("Japanese subtitles",TRACK)
            say("English subtitles",TRACK,"subtitle-English")
        }
        scenario("PGS language only on the left same=$same"){
            sameWindow=same;pgs=true;screen=Screen.PLAYER
            say("Subtitles",MENU,"subs")
            say("Subtitles",MENU)
            // The right source already says English but gives no proof of selection.
            say("English subtitles",UNVERIFIED,"subtitle-English")
            showAdjustments=true
            say("Japanese subtitles",TRACK,"subtitle-Japanese")
            say("Japanese subtitles",TRACK)
            say("Close subtitles",MENU,"back")
        }
        scenario("PGS explicit Resume from verified menu same=$same"){
            sameWindow=same;pgs=true;showAdjustments=true
            say("Subtitles",MENU,"reveal","subs")
            check(pauseClock!=null&&!playing)
            say("Resume",RESUMED,"back","toggle")
            check(playing)
        }
        scenario("PGS requested menu switch same=$same"){
            sameWindow=same;pgs=true
            say("Subtitles",MENU,"reveal","subs")
            say("Audio tracks",MENU,"back","audio")
            say("Audio tracks",MENU)
            say("Subtitles",MENU,"back","subs")
            say("Close subtitles",MENU,"back")
            check(!playing)
        }
        scenario("PGS manual position change forbids resume toggle same=$same"){
            sameWindow=same;pgs=true
            say("Subtitles",MENU,"reveal","subs")
            say("Close subtitles",MENU,"back")
            position+=30_000L
            say("Resume",UNVERIFIED)
            check(!playing)
        }
        scenario("PGS delayed rows and late handle same=$same"){
            sameWindow=same;pgs=true;screen=Screen.PLAYER;extraLabel=true
            later(1025){extraLabel=false;showAdjustments=true}
            say("Subtitles",MENU,"subs")
            compact=false
            say("Close subtitles",MENU,"back")
            check(knownPause)
            say("Resume",RESUMED,"toggle")
        }
        scenario("PGS manual dismissal after verified opening same=$same"){
            sameWindow=same;pgs=true
            say("Subtitles",MENU,"reveal","subs")
            check(knownPause)
            screen=Screen.PLAYER;service.window=10
            say("Close subtitles",UNVERIFIED)
            say("Resume",RESUMED,"toggle")
        }
        scenario("PGS cancellation before menu settles same=$same"){
            sameWindow=same;pgs=true;screen=Screen.PLAYER;extraLabel=true
            later(700){granted=false}
            say("Subtitles",INTERRUPTED,"subs")
            check(parent==null)
        }
    }
    scenario("PGS missing user-visible pause proof cannot dismiss for Resume"){
        screen=Screen.SUBS;playing=false;pgs=true
        say("Resume",UNVERIFIED)
        check(screen==Screen.SUBS)
    }
    scenario("PGS concise receipts preserve the full detail"){
        val detail="I requested Japanese audio. Stremio didn't confirm it."
        check(PlayerSpeech.automatic(PlayerOp.SET,MediaOutcome(detail,UNVERIFIED))=="Track unconfirmed.")
        check(PlayerSpeech.automatic(PlayerOp.OPEN,MediaOutcome("Opened",MENU)).isEmpty())
        check(PlayerSpeech.automatic(PlayerOp.RESUME,MediaOutcome("Playing",RESUMED)).isEmpty())
        check(PlayerSpeech.automatic(PlayerOp.OPEN,MediaOutcome("Opened",MENU,menuPaused=true))=="Playback paused.")
        for(k in listOf("Audio","Subtitles"))check(!VoiceTurnRouter.echo(k,PlayerSpeech.TYPE_QUESTION))
    }
    scenario("PGS late handle with no player binding never permits a blind Back"){
        screen=Screen.SUBS;playing=false;compact=false;pgs=true;showAdjustments=true
        expect(PlayerCommand(PlayerOp.BACK,TrackKind.SUBS),UNVERIFIED,trusted=false)
        check(screen==Screen.SUBS&&!playing)
    }
    scenario("PGS manual return without pause evidence never permits a blind toggle"){
        screen=Screen.PLAYER;playing=false;knownPause=false
        autoDismissAudio=true
        say("Open audio tracks",MENU,"audio")
        say("Japanese audio",UNVERIFIED,"audio-Japanese")
        check(!knownPause)
        val start=SystemClock.now
        val result=run(PlayerCommand(PlayerOp.RESUME))
        check(effects.isEmpty()&&!playing&&result.evidence!=RESUMED)
        check(SystemClock.now-start<3000)
    }
    for(same in listOf(false,true)){
        scenario("live dismiss named menu same=$same"){
            sameWindow=same
            say("Audio tracks",MENU,"reveal","audio")
            say("Close subtitles",UNVERIFIED)
            check(screen==Screen.AUDIO)
            say(QuietTranscript("Dismiss the audio tracks menu",.45f,.1f),MENU,"back")
            say("Subtitles",MENU,"subs")
            say(QuietTranscript("Close subtitles",.45f,.1f),MENU,"back")
            say("Close subtitles",UNVERIFIED)
            check(screen==Screen.PLAYER&&!playing)
        }
        scenario("live short follow ups same=$same"){
            sameWindow=same;marked=true
            val speech=QuietTranscript("Audio tracks",.45f,.1f)
            say(speech,MENU,"reveal","audio")
            for(t in listOf("Back","Go back","Close that menu","Back to video","Close audio tracks")){
                for(score in listOf(.45f,.95f)){
                    val hit=speech.copy(text=t,confidence=score)
                    check(ContinuousVoice.briefAllowed(hit,false,true)){t}
                    check(!ContinuousVoice.briefAllowed(hit,false,false)){t}
                }
                check(!ContinuousVoice.briefAllowed(speech.copy(text=t,confidence=.44f),false,true))
            }
            say(speech.copy(text="Switch to Japanese"),TRACK,"audio-Japanese")
            say(speech.copy(text="Back to video"),MENU,"back")
        }
        scenario("live compact delay and disabled adjustment same=$same"){
            sameWindow=same
            say("Subtitles",MENU,"reveal","subs")
            showDelay=true;disabledAdjustment=true
            say("Japanese subtitles",TRACK,"subtitle-Japanese")
            say("English subtitles",TRACK,"subtitle-English")
            say("Go back",MENU,"back")
            check(screen==Screen.PLAYER&&!playing&&subtitle=="English")
        }
        scenario("live partial subtitle tree settles same=$same"){
            sameWindow=same
            say("Subtitles",MENU,"reveal","subs")
            extraLabel=true
            later(700){extraLabel=false;showDelay=true;disabledAdjustment=true}
            say("Japanese subtitles",TRACK,"subtitle-Japanese")
            check(screen==Screen.SUBS)
            say("Close subtitles",MENU,"back")
        }
        scenario("live delayed auto-dismiss and marker same=$same"){
            sameWindow=same;autoDismissAudio=true;marked=true
            say("Audio tracks",MENU,"reveal","audio")
            delay=425L
            say("Switch to Japanese",TRACK,"audio-Japanese","audio")
            check(track=="Japanese"&&screen==Screen.AUDIO)
        }
        scenario("live player loses focus after selection same=$same"){
            sameWindow=same;autoDismissAudio=true;marked=true
            say("Audio tracks",MENU,"reveal","audio")
            later(20){service.front=false}
            say("Switch to Japanese",INTERRUPTED,"audio-Japanese")
        }
        scenario("live cancel during unclassified subtitle menu same=$same"){
            sameWindow=same
            say("Subtitles",MENU,"reveal","subs")
            extraLabel=true
            later(100){runner?.cancel("Stopped",STOPPED)}
            say("Close subtitles",STOPPED)
            check(screen==Screen.SUBS)
        }
        scenario("live lost subtitle structure same=$same"){
            sameWindow=same
            say("Subtitles",MENU,"reveal","subs")
            extraLabel=true
            val start=SystemClock.now
            say("Japanese subtitles",UNVERIFIED)
            check(SystemClock.now-start<2000)
            say("Go back",UNVERIFIED)
        }
        for(noChange in listOf(false,true))for(marker in listOf(true,false)){
            scenario("live audio auto-dismiss same=$same noChange=$noChange marker=$marker"){
                sameWindow=same;autoDismissAudio=true;ignoreAudio=noChange;marked=marker
                say("Audio tracks",MENU,"reveal","audio")
                val outcome=run(PlayerCommand(PlayerOp.ASK,track=TrackSpec("ja")))
                check(outcome.evidence==if(marker&&!noChange)TRACK else UNVERIFIED)
                check("Audio or subtitles" !in outcome.detail&&"Japanese" in outcome.detail){outcome.detail}
                check(effects==if(marker)listOf("audio-Japanese","audio") else listOf("audio-Japanese"))
                check(track==if(noChange)"English" else "Japanese")
                check(!playing&&screen==if(marker)Screen.AUDIO else Screen.PLAYER)
            }
        }
    }
    for(same in listOf(false,true))for(small in listOf(true,false)){
        scenario("audio window same=$same compact=$small"){
            compact=small;sameWindow=same
            say("Audio tracks",MENU,"reveal","audio")
            say("Current audio",UNVERIFIED)
            say("Close this menu",MENU,"back")
            check(parent==null&&service.window==10)
        }
    }
    scenario("live Back needs known player or prior parent"){
        screen=Screen.AUDIO
        expect(PlayerCommand(PlayerOp.BACK),UNVERIFIED,trusted=false)
        check(screen==Screen.AUDIO)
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
    scenario("PGS Signs and Songs cannot restore as plain English"){
        pgs=true;showAdjustments=true;subtitle="Japanese"
        subtitleSources=mapOf("Japanese" to "English (Signs and Songs)")
        say("Subtitles",MENU,"reveal","subs")
        val current=run(PlayerCommand(PlayerOp.CURRENT,TrackKind.SUBS))
        check(current.evidence==OPTIONS&&"signs and songs" in current.detail&&effects.isEmpty())
        say("Turn subtitles off",TRACK,"source")
        check(prior==TrackSpec.read("English (Signs & Songs)")&&prior!=TrackSpec("en"))
        say("Turn subtitles back on",UNVERIFIED)
        check(subtitle.isEmpty())
        say("English subtitles",TRACK,"subtitle-English")
        say("Turn subtitles off",TRACK,"source")
        say("Turn subtitles back on",TRACK,"subtitle-English")
    }
    scenario("PGS Signs and Songs without Delay never proves a change or enables Off"){
        pgs=true;subtitle="Japanese"
        subtitleSources=mapOf("Japanese" to "English (Signs & Songs)")
        say("Subtitles",MENU,"reveal","subs")
        say("Turn subtitles off",UNVERIFIED)
        say("English subtitles",UNVERIFIED,"subtitle-English")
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
    scenario("decoder first weak menu survives for verification"){
        val low=QuietTranscript("Audio tracks",.61f,.1f)
        QuietNative.reset(low,null,low.copy(confidence=.91f))
        val first=QuietDecoder.decode(ShortArray(32000),false,false,true,{false},
            {v,n->ContinuousVoice.retainPreview(v,false,true,n)})
        check(first==low&&QuietNative.calls==listOf("fast")){"First candidate lost: "+QuietNative.calls}
    }
    for(phrase in listOf("Audio tracks","Subtitles","Japanese subtitles","English subtitles")){
        scenario("decoder checks weak $phrase before slow fallback"){
            val low=QuietTranscript(phrase,.41f,.1f)
            val high=low.copy(confidence=.91f)
            val clip=ShortArray(32_000)
            QuietNative.reset(low,null,high)
            val first=QuietDecoder.decode(clip,false,false,true,{false},
                {v,n->ContinuousVoice.retainPreview(v,false,true,n)})
            val pass=requireNotNull(ContinuousVoice.retryMode(first,true,clip.size,false,false,false))
            val checked=requireNotNull(QuietDecoder.retry(clip,pass,first,{false}))
            check(QuietNative.calls==listOf("fast","beam"))
            check(checked.recoveredTrack==PlayerWords.parse(phrase))
            val target=PlaybackTarget(MediaApp.STREMIO,"com.stremio.twod",10)
            check(ContinuousVoice.recoveryInScope(checked,target,target,null))
            check(!ContinuousVoice.recoveryInScope(checked,target,target.copy(windowId=11),null))
            check(!ContinuousVoice.recoveryInScope(checked,target,target,PlayerWords.parse("French subtitles")))
            check(!ContinuousVoice.recoveryInScope(checked,null,null,null))
            if(pass==ContinuousVoice.Retry.PICKER)
                say(checked,MENU,"reveal",if(phrase=="Audio tracks")"audio" else "subs")
            else{
                screen=Screen.SUBS
                subtitle=if(phrase.startsWith("English"))"Japanese" else "English"
                say(checked,UNVERIFIED,"subtitle-"+phrase.substringBefore(" "))
            }
        }
    }
    scenario("decoder second pass can only confirm or stop"){
        val a=QuietTranscript("Japanese subtitles",.65f,.12f)
        val clip=ShortArray(32000)
        val pass=ContinuousVoice.Retry.LANGUAGE
        for(s in listOf("English subtitles","Japanese audio","Japanese forced subtitles",
            "Subtitles","Japanese audio with English subtitles","turn subtitles off","approve","go back")){
            QuietNative.reset(a,null,a.copy(text=s,confidence=.96f))
            check(QuietDecoder.retry(clip,pass,a,{false})==null)
        }
        QuietNative.reset(a,null,QuietTranscript("Stop",.91f,.1f))
        check(AbortWords.recognized(QuietDecoder.retry(clip,pass,a,{false}))?.verb=="stop")
        var stale=false
        QuietNative.reset(a,null,a.copy(confidence=.94f))
        check(QuietDecoder.retry(clip,pass,a,{val prior=stale;stale=true;prior})==null)
        check(QuietDecoder.retry(clip,pass,a,{true})==null)
        check(QuietNative.calls==listOf("beam"))
    }
    scenario("decoder stays scoped and respects fallback budget"){
        val low=QuietTranscript("Audio tracks",.41f,.1f)
        val clip=ShortArray(32_000)
        QuietNative.reset(low,null,null)
        check(QuietDecoder.decode(clip,false,false,true,{false},
            {v,n->ContinuousVoice.retainPreview(v,false,false,n)})==null)
        check(QuietNative.calls==listOf("fast","full"))
        check(!ContinuousVoice.retainPreview(low,false,true,64_001))
        check(!ContinuousVoice.recoveryBudget(6001,false,true))
        check(ContinuousVoice.recoveryBudget(6001,false,true,ContinuousVoice.Retry.PICKER))
        check(!ContinuousVoice.recoveryBudget(6001,true,true,ContinuousVoice.Retry.PICKER))
        check(!ContinuousVoice.recoveryBudget(6500,false,true,ContinuousVoice.Retry.LANGUAGE))
        QuietNative.reset(null,low,low.copy(confidence=.95f))
        var fallback=false
        val full=QuietDecoder.decode(clip,false,false,true,{false},
            {v,n->ContinuousVoice.retainPreview(v,false,true,n)}){fallback=true}
        check(fallback&&full==low)
        val pass=requireNotNull(ContinuousVoice.retryMode(full,true,clip.size,false,false,false))
        val result=requireNotNull(QuietDecoder.retry(clip,pass,full,{false}))
        check(QuietNative.calls==listOf("fast","full","beam"))
        say(result,MENU,"reveal","audio")
        check(ContinuousVoice.recoveryBudget(6001,false,false))
        val a=low.copy(text="Japanese subtitles")
        check(ContinuousVoice.retryMode(a,true,clip.size,false,true,false)==null)
        check(ContinuousVoice.retryMode(a,false,clip.size,false,false,false)==ContinuousVoice.Retry.SEARCH)
    }
    scenario("clean menu lower score without a second pass"){
        val request=QuietTranscript("Audio tracks",.66f,.1f)
        QuietNative.reset(request,request,request.copy(confidence=.73f))
        val heard=QuietDecoder.stremioProbe(ShortArray(32000))
        check(QuietNative.calls==listOf("fast"))
        check(heard!=null&&ContinuousVoice.accept(heard,true,false,"",true))
        check(!heard.usableForControl()&&!ContinuousVoice.accept(heard,true,false,"",false))
        check(!ContinuousVoice.accept(heard,true,false,"Audio tracks",true))
        say(heard,MENU,"reveal","audio")
    }
    scenario("lower score sequence is typed and local only"){
        fun recognition(text:String):QuietTranscript{
            val spoken=QuietTranscript(text,.45f,.2f)
            QuietNative.reset(spoken,null,null)
            val result=requireNotNull(QuietDecoder.stremioProbe(ShortArray(32000)))
            check(result==spoken&&QuietNative.calls==listOf("fast"))
            check(!result.usableForControl()&&!ContinuousVoice.accept(result,true,false,"",false))
            return result
        }
        say(recognition("Pause"),PAUSED,"reveal","toggle")
        say(recognition("Carry on"),RESUMED,"toggle")
        say(recognition("Audio tracks"),MENU,"audio")
        say(recognition("Go back"),MENU,"back")
        say(recognition("Subtitles"),MENU,"subs")
        say(recognition("Japanese subtitles"),UNVERIFIED,"subtitle-Japanese")
        say(recognition("English subtitles"),UNVERIFIED,"subtitle-English")
        check(subtitle=="English")
    }
    scenario("lower score never authorizes general tools or dialogue"){
        for(t in listOf("Approve","Do not open subtitles","I use English subtitles sometimes",
            "The audio track sounds great","We arrived just before the rain began.","No audio",
            "Turn off English subtitles","English","Audio","Next episode","Open YouTube",
            "Play a movie","Go back and search for dragons","Buy it","Main menu","Close Stremio",
            "Select the first one","Japanese audio with English subtitles")){
            check(ContinuousVoice.localPlayer(QuietTranscript(t,.65f,.1f))==null){t}
        }
        for(v in listOf(QuietTranscript("Pause",.449f,.1f),QuietTranscript("Audio tracks",.72f,.4f),
            QuietTranscript("Play",Float.NaN,.1f))){
            check(ContinuousVoice.localPlayer(v)==null)
        }
    }
    scenario("speech endpoint and brief controls"){
        val e=QuietEndpoint(32,5,adaptive=true)
        repeat(8){e.accept(true)}
        repeat(31){check(e.accept(false)!=QuietEndpoint.Event.COMPLETE)}
        check(e.accept(false)==QuietEndpoint.Event.COMPLETE)
        check(ContinuousVoice.briefAllowed(QuietTranscript("Audio tracks",.94f,.08f),false))
    }
    scenario("weak audio tracks only recovered by agreement"){
        val first=QuietTranscript("Audio tracks",.41f,.1f)
        val second=first.copy(confidence=.92f)
        check(!ContinuousVoice.accept(first,true,false,"",true))
        check(ContinuousVoice.retryPicker(first))
        val recovered=requireNotNull(ContinuousVoice.recoverPicker(first,second))
        check(recovered==second)
        say(recovered,MENU,"reveal","audio")
        for(other in listOf("Japanese audio","Go back","Subtitles","Play","Turn them on")){
            check(ContinuousVoice.recoverPicker(first,second.copy(text=other))==null)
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
            val first=QuietTranscript("Audio tracks",.41f,.1f)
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
        val audio=QuietTranscript("Audio tracks",.42f,.1f)
        val clean=audio.copy(confidence=.94f)
        fun mode(a:QuietTranscript,st:Boolean)=ContinuousVoice.retryMode(a,st,22_000,false,false,false)
        check(mode(audio,false)==ContinuousVoice.Retry.SEARCH)
        check(mode(audio.copy(confidence=.62f),false)==null)
        check(mode(audio,true)==ContinuousVoice.Retry.PICKER)
        check(mode(clean,true)==null)
        check(mode(clean.copy(text="Subtitles"),true)==null)
        check(ContinuousVoice.resolveRetry(requireNotNull(mode(audio,true)),audio,clean)==clean)
        check(ContinuousVoice.resolveRetry(ContinuousVoice.Retry.SEARCH,audio,clean)==audio)
        check(!ContinuousVoice.recoveryBudget(5000,true,true))
        check(ContinuousVoice.retryMode(audio,true,65_000,false,false,false)==ContinuousVoice.Retry.SEARCH)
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
    if(args.singleOrNull()=="--diagnose-pgs"){
        pgsMenus(true)
        pgsMenus(false)
    }else{
        filter=args.joinToString(" ")
        transport();menus();interruptions();speech();latencyScenarios();questScenarios()
    }
    check(count>0){"No matching scenario"}
    println("Synthetic Stremio replay: ${count-failures}/$count passed, $failures failed")
    check(failures==0)
}
