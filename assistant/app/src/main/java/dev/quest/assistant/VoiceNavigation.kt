package dev.quest.assistant

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.ViewGroup
import android.widget.*

/** Only our own view hierarchy, never another app's windows or system prompts. */
internal class VoiceNavigation(private val activity:Activity,
    private val permitted:()->Boolean,private val fallback:()->Boolean,private val blocked:()->Boolean,
    private val report:(String)->Unit,private val custom:(UiSpeech,Boolean)->Boolean,
    private val rootOverride:(()->View?)?=null){
    companion object {private var owner:VoiceNavigation?=null}
    private val ui=Handler(Looper.getMainLooper())
    private val dialogs=mutableListOf<AlertDialog>()
    private var resumed=false
    private var destroyed=false
    private var recognizer:SpeechRecognizer?=null
    private var generation=0L
    private var deadline=0L
    private var nextAt=0L
    private var failures=0
    private var lastRoot:View?=null
    private val tick=object:Runnable{
        override fun run(){
            if(!resumed||destroyed)return
            val root=localRoot()
            val allowed=owner===this@VoiceNavigation&&permitted()&&SystemClock.elapsedRealtime()<deadline&&root!=null&&!blocked()
            if(!allowed||root!==lastRoot){halt();lastRoot=root}
            if(allowed&&recognizer==null&&SystemClock.elapsedRealtime()>=nextAt)listen(requireNotNull(root))
            ui.postDelayed(this,200L)
        }
    }
    fun register(d:AlertDialog){dialogs.removeAll{!it.isShowing};if(d.isShowing){dialogs.remove(d);dialogs.add(d)};suspendAudio()}
    fun resume(){if(destroyed)return;resumed=true;claim();ui.removeCallbacks(tick);ui.post(tick)}
    fun claim(){
        if(!resumed||destroyed)return
        if(owner!==this){owner?.halt();owner=this}
        if(deadline==0L&&permitted())deadline=SystemClock.elapsedRealtime()+30*60_000L
    }
    fun enable(){if(!resumed||destroyed)return;deadline=SystemClock.elapsedRealtime()+30*60_000L;nextAt=0;failures=0;claim();report("Voice controls ready to start. Say Assistant help.")}
    fun suspendAudio(){halt();nextAt=SystemClock.elapsedRealtime()+250L}
    fun pause(){resumed=false;ui.removeCallbacks(tick);halt();if(owner===this)owner=null}
    fun destroy(){pause();destroyed=true;ui.removeCallbacksAndMessages(null);dialogs.clear()}
    private fun localRoot():View?{
        dialogs.removeAll{!it.isShowing}
        val d=dialogs.lastOrNull()
        val root=if(d!=null)d.window?.decorView else if(rootOverride!=null)rootOverride.invoke() else activity.window?.decorView
        return root?.takeIf{rootOverride!=null||it.hasWindowFocus()}
    }
    private fun halt(){generation++;val old=recognizer;recognizer=null;old?.let{runCatching{it.cancel()};runCatching{it.destroy()}}}
    private fun listen(root:View){
        if(activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){nextAt=SystemClock.elapsedRealtime()+3000L;return}
        val offline=runCatching{SpeechRecognizer.isOnDeviceRecognitionAvailable(activity)}.getOrDefault(false)
        if(!offline&&(!fallback()||!runCatching{SpeechRecognizer.isRecognitionAvailable(activity)}.getOrDefault(false))){
            nextAt=Long.MAX_VALUE;report("Voice controls require on-device recognition or explicit system speech permission.");return
        }
        val ticket=++generation
        try{
            val sr=if(offline)SpeechRecognizer.createOnDeviceSpeechRecognizer(activity)else SpeechRecognizer.createSpeechRecognizer(activity)
            recognizer=sr
            fun valid()=recognizer===sr&&generation==ticket&&resumed&&owner===this@VoiceNavigation&&permitted()&&
                SystemClock.elapsedRealtime()<deadline&&!blocked()&&localRoot()===root
            fun next(delay:Long){halt();nextAt=SystemClock.elapsedRealtime()+delay}
            sr.setRecognitionListener(object:RecognitionListener{
                override fun onReadyForSpeech(params:Bundle?){}
                override fun onBeginningOfSpeech(){}
                override fun onRmsChanged(rmsdB:Float){}
                override fun onBufferReceived(buffer:ByteArray?){}
                override fun onEndOfSpeech(){}
                override fun onPartialResults(partialResults:Bundle?){}
                override fun onEvent(eventType:Int,params:Bundle?){}
                override fun onError(error:Int){
                    if(!valid()){if(recognizer===sr)next(400);return}
                    if(error in setOf(SpeechRecognizer.ERROR_NO_MATCH,SpeechRecognizer.ERROR_SPEECH_TIMEOUT)){failures=0;next(250)}
                    else{failures++;next(if(failures>=3)30_000L else 1500L);if(failures==3)report("Voice service interrupted (code "+error+"). Retrying while enabled.")}
                }
                override fun onResults(results:Bundle?){
                    if(!valid()){if(recognizer===sr)next(400);return}
                    val cmd=VoiceUiWords.consensus(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?:emptyList(),results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES))
                    failures=0;next(180)
                    if(cmd!=null&&resumed&&owner===this@VoiceNavigation&&permitted()&&!blocked()&&localRoot()===root)dispatch(root,cmd)
                }
            })
            sr.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply{
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE,"en-GB");putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,offline)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,false);putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,3)
                // Addressed Assistant ask/dictate utterances also need room for a short pause.
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,SpokenPrompt.SILENCE_MS)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,SpokenPrompt.SILENCE_MS)
            })
            ui.postDelayed({if(recognizer===sr&&ticket==generation)next(250)},60_000L)
        }catch(_:Exception){halt();nextAt=SystemClock.elapsedRealtime()+5000L;report("Voice navigation could not start.")}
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
            "back"->{if(dialog!=null&&dialog.getButton(AlertDialog.BUTTON_NEGATIVE)!=null)dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick() else report("Say Assistant click followed by a visible control label.")}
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
