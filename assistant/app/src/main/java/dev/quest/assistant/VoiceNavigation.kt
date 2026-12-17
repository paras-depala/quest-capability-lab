package dev.quest.assistant

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.ViewGroup
import android.widget.*

/** Only our own view hierarchy, never another app's windows or system prompts. */
internal class VoiceNavigation(private val activity:Activity,
    private val permitted:()->Boolean,private val fallback:()->Boolean,private val blocked:()->Boolean,
    private val report:(String)->Unit,private val custom:(UiSpeech,Boolean)->Boolean,
    private val rootOverride:(()->View?)?=null,
    private val conversation:(String)->Unit={},private val canConverse:()->Boolean={false},
    private val media:((String,MediaRequest,Boolean)->Unit)?=null,
    private val busy:()->Boolean={false},private val contextKey:()->String={""},
    private val state:(String)->Unit=report,private val audioLevel:(Int,Int)->Unit={_,_->},
    private val interruptOnly:()->Boolean=busy,private val playback:()->Boolean={false},
    private val spokenText:()->String={""},private val holdReply:(Boolean)->Unit={},
    private val cutReply:()->Unit={},
    private val mediaPlaying:()->Boolean={ContinuousVoice.playing(activity)}){
    private var holding=false
    private var failures=0
    private val roomMute by lazy { androidSpeechMute(activity){android.util.Log.i("QuestRoom","speech_mute="+it)} }
    private var mutedHere=false
    private fun releaseMute(){
        if(!mutedHere)return
        repeat(3){if(roomMute.active)roomMute.release()}
        mutedHere=roomMute.active
    }
    private fun hold(value:Boolean){
        if(value==holding)return
        holding=value
        holdReply(value)
        android.util.Log.i("QuestBarge",if(value)"paused" else "resumed")
    }
    companion object {
        private var owner:VoiceNavigation?=null
        private var panel:VoiceNavigation?=null
        internal var roomRefresh:(()->Unit)?=null
        fun panelInFront()=panel?.let{it.resumed && it.reservesMicrophoneHere()}==true
        fun reservesMicrophone():Boolean=owner?.reservesMicrophoneHere()==true
    }
    private val ui=Handler(Looper.getMainLooper())
    private val dialogs=mutableListOf<AlertDialog>()
    private var resumed=false
    private var destroyed=false
    private var recognizer:QuietSpeechCapture?=null
    private var generation=0L
    private var deadline=0L
    private var nextAt=0L
    private var unavailable=false
    private var lastRoot:View?=null
    private var lastContext=""
    private var lastInterrupt=false
    private var lastPlayback=false
    private var voiceState="Off"
    private fun status(message:String){if(voiceState!=message){voiceState=message;state(message)}}
    private val tick=object:Runnable{
        override fun run(){
            if(!resumed||destroyed)return
            val root=localRoot()
            val ctx=contextKey()
            val interrupt=interruptOnly()
            val playing=playback()
            val expired=timedOut()
            val allowed=owner===this@VoiceNavigation&&permitted()&&(!expired||interrupt)&&root!=null&&!blocked()
            if(!allowed||root!==lastRoot||ctx!=lastContext||interrupt!=lastInterrupt||playing!=lastPlayback){
                halt();lastRoot=root;lastContext=ctx;lastInterrupt=interrupt;lastPlayback=playing
            }
            if(mutedHere)roomMute.check(SystemClock.elapsedRealtime(),MediaNavigation.playbackTarget(),allowed)
            if(!permitted())status("Off")
            else if(expired&&!interrupt)status("Session ended — restart Voice Mode")
            else if(!allowed)status("Paused")
            else if(allowed&&!unavailable&&recognizer==null&&SystemClock.elapsedRealtime()>=nextAt)listen(requireNotNull(root))
            ui.postDelayed(this,200L)
        }
    }
    fun register(d:AlertDialog){dialogs.removeAll{!it.isShowing};if(d.isShowing){dialogs.remove(d);dialogs.add(d)};suspendAudio()}
    fun resume(){
        if(destroyed)return
        resumed=true
        if(rootOverride==null)panel=this
        claim()
        ui.removeCallbacks(tick)
        ui.post(tick)
    }
    fun focusChanged(){
        if(!resumed||destroyed)return
        if(reservesMicrophoneHere())claim() else { halt();roomRefresh?.invoke() }
    }
    fun claim(){
        if(!resumed||destroyed)return
        if((rootOverride==null&&!reservesMicrophoneHere())||(rootOverride!=null&&panelInFront()))return
        if(owner!==this){owner?.halt();owner=this}
        if(rootOverride==null)roomRefresh?.invoke()
        if(reservesMicrophoneHere())BackgroundVoiceService.yieldAudio()
        if(deadline==0L&&permitted())deadline=SystemClock.elapsedRealtime()+30*60_000L
    }
    fun enable(){
        if(destroyed)return
        halt()
        deadline=SystemClock.elapsedRealtime()+30*60_000L
        nextAt=0;failures=0;unavailable=false
        if(!resumed)return
        claim()
        status("Starting local Voice Mode…")
    }
    fun suspendAudio(){halt();nextAt=SystemClock.elapsedRealtime()+250L;status("Paused")}
    private fun timedOut()=!BackgroundVoiceService.enabled()&&deadline!=0L&&SystemClock.elapsedRealtime()>=deadline
    fun needsRestart()=unavailable||timedOut()
    fun pause(){
        resumed=false;ui.removeCallbacks(tick);halt();status("Paused")
        if(owner===this)owner=null
        if(panel===this){panel=null;roomRefresh?.invoke()}
    }
    fun destroy(){pause();destroyed=true;ui.removeCallbacksAndMessages(null);dialogs.clear()}
    private fun localRoot():View?{
        dialogs.removeAll{!it.isShowing}
        val d=dialogs.lastOrNull()
        val root=if(d!=null)d.window?.decorView else if(rootOverride!=null)rootOverride.invoke() else activity.window?.decorView
        return root?.takeIf{rootOverride!=null||it.hasWindowFocus()}
    }
    private fun reservesMicrophoneHere()=resumed&&(rootOverride!=null||localRoot()!=null||
        dialogs.isNotEmpty()||blocked())
    private fun halt(){generation++;val old=recognizer;recognizer=null;old?.stop();releaseMute();hold(false)}
    private fun listen(root:View){
        if(activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            unavailable=true;status("Microphone permission needed");return
        }
        val ticket=++generation
        val ctx=contextKey()
        val modal=dialogs.lastOrNull()!=null
        val stopOnly=interruptOnly()
        val playing=playback()
        val talkOver=playing&&!stopOnly&&!modal
        val room=rootOverride!=null
        val nearby=!playing&&!modal&&(room||BackgroundVoiceService.enabled())&&mediaPlaying()
        val player=if(room&&!stopOnly)MediaNavigation.playbackTarget() else null
        val binding=if(room&&!stopOnly)ContinuousVoice.TurnPlayers(player) else null
        BackgroundVoiceService.yieldAudio()
        fun valid()=generation==ticket&&resumed&&owner===this@VoiceNavigation&&permitted()&&
            (!timedOut()||stopOnly)&&!blocked()&&localRoot()===root&&contextKey()==ctx&&interruptOnly()==stopOnly&&playback()==playing
        status("Starting local microphone…")
        val capture=QuietSpeechCapture(activity.applicationContext,
            ready={if(valid()){
                failures=0
                HeadsetAcceptance.note(HeadsetAcceptance.Signal.PANEL_MIC)
                status(if(stopOnly)"Listening for Stop or Abort" else if(talkOver)"Speaking — interrupt at any time" else if(modal)"Listening for menu controls" else "Listening — speak naturally")
            }},
            result={value->
                if(valid()){
                    val abort=AbortWords.recognized(value)!=null
                    val previous=spokenText()
                    val echo=(talkOver||room)&&previous.isNotBlank()&&value!=null&&!abort&&VoiceTurnRouter.echo(value.text,previous)
                    val current=if(binding!=null)MediaNavigation.playbackTarget() else null
                    val stale=binding?.stale(value,current){AssistantSession.playerAnswer(it)!=null}==true
                    val scoped=if(room&&!busy()&&!modal&&!stopOnly&&!echo&&!stale&&AssistantSession.mediaPreauthorized)
                        RoomTurns.player(value,player,current,AssistantSession::playerAnswer) else null
                    val mediaNow=nearby||room&&(!playing||holding)&&mediaPlaying()
                    val localStatus=mediaNow&&!stopOnly&&!busy()&&ContinuousVoice.statusRequest(value)&&
                        value!=null&&QuestCommand.parse(value.text)==null
                    val filtered=echo||stale||scoped==null&&mediaNow&&!localStatus&&value!=null&&!abort&&
                        !ContinuousVoice.accept(value,true,AssistantSession.awaitingPlaybackDetail(value.text),"")
                    val route=if(localStatus)VoiceTurn.Control(UiSpeech("local status"))
                        else VoiceTurnRouter.route(if(echo||filtered)null else value,modal,busy(),canConverse(),stopOnly||playing&&!talkOver,media=mediaNow||talkOver)
                    val cut=talkOver&&(holding||abort)&&(scoped!=null||route !is VoiceTurn.Ignored)
                    if(cut)holding=false // Do not restart audio just before cancelling it.
                    halt();nextAt=SystemClock.elapsedRealtime()+180L
                    if(filtered||talkOver&&!cut)return@QuietSpeechCapture
                    if(value!=null){
                        val pct=(value.confidence*100).toInt().coerceIn(0,100)
                        report("Heard: "+value.text.take(160)+" (recognition score "+pct+"%)")
                    }
                    if(resumed&&owner===this@VoiceNavigation&&permitted()&&!blocked()&&localRoot()===root&&contextKey()==ctx&&interruptOnly()==stopOnly&&playback()==playing){
                        if(cut){
                            cutReply()
                            android.util.Log.i("QuestBarge","cut "+route.javaClass.simpleName)
                        }
                        if(scoped!=null&&value!=null){
                            AssistantSession.followMedia(ContinuousVoice.clean(value.text),scoped,true){
                                resumed&&owner===this@VoiceNavigation&&permitted()&&!blocked()
                            }
                            return@QuietSpeechCapture
                        }
                        when(route){
                            is VoiceTurn.Control->dispatch(root,route.command)
                            is VoiceTurn.Prompt->conversation(route.text)
                            is VoiceTurn.Media->media?.invoke(route.text,route.request,route.reviewFirst)
                                ?:report("Open the assistant panel for media requests.")
                            is VoiceTurn.Ignored->{report(route.reason+(value?.let{" Heard: "+it.text.take(100)}?:""))}
                        }
                    }
                }else if(generation==ticket)halt()
            },
            failure={message->if(generation==ticket){
                halt()
                unavailable=!MicrophoneIssue.retryable(message)
                failures=(failures+1).coerceAtMost(5)
                nextAt=SystemClock.elapsedRealtime()+failures*1500L
                status(message)
                report(message)
            }},
            stage={message->if(valid())status(message)},
            level={rms,threshold->if(valid())audioLevel(rms,threshold)},interruptOnly=stopOnly||playing&&!talkOver,playback=playing,mediaNearby=nearby,
            onSpeech=if(room&&nearby&&!stopOnly)({active->
                if(!active)releaseMute()
                else if(valid()&&AssistantSession.mediaAllowed&&player!=null&&MediaNavigation.playbackTarget()==player&&mediaPlaying()){
                    roomMute.begin(SystemClock.elapsedRealtime(),player)
                    mutedHere=roomMute.active
                }
            })else null,
            onHold=if(talkOver)({value->if(valid())hold(value)})else null)
        recognizer=capture
        capture.start()
    }
    private fun all(root:View):List<View>{
        val rows=mutableListOf<View>()
        fun walk(v:View){
            if(v.visibility!=View.VISIBLE||!v.isEnabled)return
            rows.add(v);if(v is ViewGroup&&v !is Spinner)for(i in 0 until v.childCount)walk(v.getChildAt(i))
        }
        walk(root);return rows
    }
    private fun labels(v:View):List<String>{
        val names=mutableListOf<String>()
        v.contentDescription?.toString()?.takeIf{it.isNotBlank()}?.let{names.add(it)}
        when(v){is EditText->v.hint?.toString()?.takeIf{it.isNotBlank()}?.let{names.add(it)}
            is TextView->v.text?.toString()?.takeIf{it.isNotBlank()}?.let{names.add(it)}}
        return names.distinct()
    }
    private fun matches(v:View,n:String)=labels(v).any{VoiceUiWords.key(it)==VoiceUiWords.key(n)}
    private fun secret(e:EditText):Boolean{
        val variation=e.inputType and InputType.TYPE_MASK_VARIATION
        return e.transformationMethod is PasswordTransformationMethod||variation in setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)||
            ((e.inputType and InputType.TYPE_MASK_CLASS)==InputType.TYPE_CLASS_NUMBER&&variation==InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    }
    private fun dispatch(root:View,c:UiSpeech){
        if(localRoot()!==root)return
        val dialog=dialogs.lastOrNull()
        if(custom(c,dialog!=null))return
        val views=all(root);val buttons=views.filter{it is Button&&it.isClickable}
        val fields=views.filterIsInstance<EditText>().filterNot(::secret);val spinners=views.filterIsInstance<Spinner>()
        fun unique(rows:List<View>,op:(View)->Unit){
            if(rows.size==1){if(localRoot()===root&&rows[0].isEnabled)op(rows[0])}
            else report(if(rows.isEmpty())"No matching voice control: "+c.target else "Ambiguous control. Say its full label.")
        }
        when(c.verb){
            "help"->report("Say Assistant click, check, uncheck, hold, choose, type, scroll or back. Controls: "+(buttons+fields+spinners).mapNotNull{labels(it).firstOrNull()}.distinct().take(30).joinToString("; "))
            "back"->{val button=dialog?.getButton(AlertDialog.BUTTON_NEGATIVE);if(button!=null&&button.visibility==View.VISIBLE&&button.isEnabled)button.performClick() else report("Say Assistant click followed by a visible control label.")}
            "click","hold","check","uncheck"->unique(buttons.filter{matches(it,c.target)}.filter{when(c.verb){"hold"->it.isLongClickable;"check","uncheck"->it is CompoundButton;else->true}}){v->
                when(c.verb){"hold"->v.performLongClick();"check","uncheck"->{val b=v as CompoundButton;val desired=c.verb=="check";if(b.isChecked!=desired)b.performClick()};else->v.performClick()}
            }
            "type"->unique(fields.filter{matches(it,c.target)}){v->val e=v as EditText;e.setText(c.value.take(2400));e.setSelection(e.text.length)}
            "choose"->{
                val choices=mutableListOf<Pair<Spinner,Int>>()
                for(s in spinners){
                    if(c.value.isNotBlank()&&!matches(s,c.target))continue
                    val name=c.value.ifBlank{c.target};val a=s.adapter?:continue
                    for(i in 0 until a.count)if(VoiceUiWords.key(a.getItem(i).toString())==VoiceUiWords.key(name))choices.add(s to i)
                }
                if(choices.size==1){val(s,i)=choices.single();s.setSelection(i)}else report("No unique dropdown choice. Say the dropdown name and option.")
            }
            "up","down","top","bottom"->{val s=views.filterIsInstance<ScrollView>().maxByOrNull{it.height.toLong()*it.width}
                if(s!=null)when(c.verb){"up"->s.smoothScrollBy(0,-s.height*3/4);"down"->s.smoothScrollBy(0,s.height*3/4);"top"->s.fullScroll(View.FOCUS_UP);else->s.fullScroll(View.FOCUS_DOWN)}
            }
            else->report("This voice command is unavailable here.")
        }
    }
}
