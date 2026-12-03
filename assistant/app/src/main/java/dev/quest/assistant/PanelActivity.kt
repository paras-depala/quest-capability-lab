package dev.quest.assistant

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.util.Locale

/** Windowed assistant: works independently of the immersive activity. */
class PanelActivity : Activity() {
    private val session=AssistantSession
    private lateinit var accountLine:TextView
    private lateinit var statusLine:TextView
    private lateinit var titleLine:TextView
    private lateinit var transcript:TextView
    private lateinit var scroll:ScrollView
    private lateinit var composer:EditText
    private lateinit var sendButton:Button
    private lateinit var stopButton:Button
    private lateinit var talkButton:Button
    private lateinit var chatButton:Button
    private lateinit var workButton:Button
    private lateinit var force:CheckBox
    private var speech:SpeechRecognizer?=null
    private var tts:TextToSpeech?=null
    private var ttsReady=false
    private var listening=false
    private var foreground=false
    private var observedReply=0L
    private var exportText:String?=null
    private var sessionDialog:AlertDialog?=null
    private val watcher:()->Unit={render()}

    private val bg=Color.rgb(13,20,32)
    private val surface=Color.rgb(29,43,61)
    private val soft=Color.rgb(169,190,212)
    private val blue=Color.rgb(38,127,205)
    private val orange=Color.rgb(190,95,31)
    private fun dp(value:Int)=(value*resources.displayMetrics.density).toInt()
    private fun shape(color:Int,radius:Int=12)=GradientDrawable().apply{setColor(color);cornerRadius=dp(radius).toFloat()}
    private fun label(value:String,size:Float=15f,color:Int=Color.WHITE)=TextView(this).apply{
        text=value;textSize=size;setTextColor(color);setPadding(dp(6),dp(4),dp(6),dp(4))
    }
    private fun action(value:String,handler:()->Unit)=Button(this).apply{
        text=value;isAllCaps=false;minHeight=dp(42);setOnClickListener{handler()}
    }
    private fun row(parent:LinearLayout,vararg children:View):LinearLayout {
        val r=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        children.forEach{r.addView(it,LinearLayout.LayoutParams(0,-2,1f))}
        parent.addView(r,LinearLayout.LayoutParams(-1,-2));return r
    }
    private fun column()=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(12),dp(16),dp(12))}
    private fun openBrowser(uri:Uri) {
        try{startActivity(Intent(Intent.ACTION_VIEW,uri))}
        catch(_:Exception){session.report("The system browser could not be opened.")}
    }
    private fun official(){
        AlertDialog.Builder(this).setTitle("Open official ChatGPT")
            .setMessage("Use your existing account in the browser. Choose Chat or Work there, including its available voice and model features. This app cannot read your ChatGPT history, memory or Work tasks. Check your account's usage/credit controls before starting any Work task.")
            .setNegativeButton("Cancel",null).setPositiveButton("Open"){_,_->openBrowser(Uri.parse("https://chatgpt.com/"))}.show()
    }

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState);session.init(this);observedReply=session.replySerial
        val root=column().apply{setBackgroundColor(bg)}
        val top=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        titleLine=label("Quest Assistant",24f).apply{typeface=Typeface.DEFAULT_BOLD}
        top.addView(titleLine,LinearLayout.LayoutParams(0,-2,1f))
        top.addView(action("Settings"){settings()})
        root.addView(top)
        accountLine=label("",13f,soft);root.addView(accountLine)
        row(root,action("Account / models"){accounts()},action("Enter room"){enterRoom()},action("Open ChatGPT"){official()})
        chatButton=action("●  Chat"){session.selectMode("Chat")}
        workButton=action("●  Work specialist"){session.selectMode("Work")}
        row(root,chatButton,workButton)
        statusLine=label("",14f,soft);root.addView(statusLine)
        scroll=ScrollView(this).apply{background=shape(surface);isFillViewport=true}
        transcript=label("",17f).apply{setTextIsSelectable(true);setPadding(dp(12),dp(12),dp(12),dp(12))}
        scroll.addView(transcript,ViewGroup.LayoutParams(-1,-2))
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        composer=EditText(this).apply{
            hint="Ask the selected avatar…";minLines=2;maxLines=5
            setTextColor(Color.WHITE);setHintTextColor(soft);setBackgroundColor(surface)
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setPadding(dp(12),dp(8),dp(12),dp(8))
        }
        root.addView(composer,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(10)})
        force=CheckBox(this).apply{text="Require approval for this request";setTextColor(soft)}
        root.addView(force)
        talkButton=action("Speak"){startVoice()}
        sendButton=action("Send"){requestSend()}
        stopButton=action("Stop"){stopVoice();tts?.stop();session.cancel()}
        row(root,talkButton,sendButton,stopButton)
        row(root,action("Save last answer"){saveAnswer()},action("New conversation"){
            AlertDialog.Builder(this).setTitle("Clear local conversation?").setMessage("Clears this account's assistant history on this headset only.")
                .setNegativeButton("Cancel",null).setPositiveButton("Clear"){_,_->session.clearHistory()}.show()
        })
        setContentView(root)
        render()
    }
    override fun onResume(){
        super.onResume();foreground=true;session.subscribe(watcher)
        if(session.policy==null)sessionSettings(true)
    }
    override fun onPause(){
        foreground=false;session.unsubscribe(watcher);stopVoice();tts?.stop();super.onPause()
    }
    override fun onDestroy(){
        session.unsubscribe(watcher);stopVoice();tts?.shutdown();tts=null;super.onDestroy()
    }
    private fun render(){
        if(!::titleLine.isInitialized)return
        titleLine.text="Quest Assistant · "+session.mode
        val profile=session.account
        val model=session.models.firstOrNull{it.id==session.selectedModel}?.title ?: "No model selected"
        accountLine.text=(profile?.label ?: "Not connected")+" · "+model+" · "+session.effort+
                (if(session.creditsVerified)" · Included usage confirmed" else " · AI locked pending usage confirmation")
        statusLine.text=session.status
        chatButton.backgroundTintList=android.content.res.ColorStateList.valueOf(if(session.mode=="Chat")blue else surface)
        workButton.backgroundTintList=android.content.res.ColorStateList.valueOf(if(session.mode=="Work")orange else surface)
        chatButton.setTextColor(Color.WHITE);workButton.setTextColor(Color.WHITE)
        val text=session.historyText()
        if(transcript.text.toString()!=text){
            transcript.text=text
            scroll.post{scroll.fullScroll(View.FOCUS_DOWN)}
        }
        sendButton.isEnabled=!session.busy
        talkButton.isEnabled=!session.busy&&!listening
        stopButton.isEnabled=session.busy||listening||tts?.isSpeaking==true
        if(session.replySerial!=observedReply){
            observedReply=session.replySerial
            if(foreground&&session.speakReplies&&session.lastReply.isNotBlank())speak(session.lastReply)
        }
    }

    private fun enterRoom(){
        if(session.policy==null){sessionSettings(true);return}
        try{
            startActivity(Intent(this,RoomActivity::class.java).apply{action=Intent.ACTION_MAIN;addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)})
            finishAndRemoveTask()
        }catch(_:Exception){session.report("Could not start the immersive room.")}
    }
    private fun requestSend(){
        val text=composer.text.toString().trim()
        if(text.isBlank())return
        if(session.busy)return
        if(session.policy==null){sessionSettings(true);return}
        if(session.account?.enabled!=true||!session.creditsVerified||session.selectedModel==null){
            session.report("Connect an account, confirm included usage and select a model first.")
            accounts();return
        }
        val submit={tts?.stop();stopVoice();if(session.send(text))composer.setText("")}
        if(SubmissionPolicy.requiresApproval(session.policy,force.isChecked))
            AlertDialog.Builder(this).setTitle("Approve AI request?")
                .setMessage("Send this message and recent local conversation context to OpenAI using the selected plan connection? No purchase or paid API fallback is available.")
                .setNegativeButton("Cancel",null).setPositiveButton("Send"){_,_->submit()}.show()
        else submit()
    }
    private fun accounts(){
        val content=column()
        val p=session.account
        content.addView(label(p?.label ?: "No connected ChatGPT account",18f))
        content.addView(label("Sign in in the system browser and separately grant plan usage. This is the documented open-source authorization flow. Eligibility is determined by OpenAI."))
        val dialog=AlertDialog.Builder(this).setTitle("Account and model").setView(ScrollView(this).apply{addView(content)}).setNegativeButton("Close",null).create()
        fun add(text:String,fn:()->Unit){content.addView(action(text){dialog.dismiss();fn()})}
        if(!session.busy){
            add("Continue with ChatGPT"){session.signIn(p?.id){uri->openBrowser(uri)}}
            add("Add another account or workspace"){session.signIn(null){uri->openBrowser(uri)}}
            session.accounts.filter{it.id!=p?.id}.forEach{saved->
                add("Use "+saved.label){session.switchAccount(saved.id);accounts()}
            }
            if(p!=null)add("Sign out"){session.signOut()}
        }else add("Cancel current operation"){session.cancel()}
        add("Manage plan usage and credits"){openBrowser(Uri.parse("https://chatgpt.com/settings/usage"))}
        content.addView(label("Before enabling requests, check Settings → Usage → App limits. Disable use of credits after included limits. The headset app cannot verify this setting automatically.",14f,soft))
        val checked=CheckBox(this).apply{
            text="I have disabled paid-credit use for this app."
            isChecked=session.creditsVerified
            isEnabled=p?.enabled==true&&!session.busy
            setOnCheckedChangeListener{_,v->session.allowIncludedUsage(v)}
        }
        content.addView(checked)
        if(!session.busy&&p?.enabled==true)add("Load / refresh available models"){session.refreshModels()}
        if(session.models.isNotEmpty()){
            content.addView(label("Model (account catalogue)"))
            val items=session.models
            val spinner=Spinner(this).apply{
                adapter=ArrayAdapter(this@PanelActivity,android.R.layout.simple_spinner_dropdown_item,items.map{it.title})
                setSelection(items.indexOfFirst{it.id==session.selectedModel}.coerceAtLeast(0))
                isEnabled=!session.busy
                onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener{
                    override fun onNothingSelected(parent:AdapterView<*>?){}
                    override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){session.chooseModel(items[position].id)}
                }
            };content.addView(spinner)
        }
        content.addView(label("Reasoning effort (provider may reject unsupported settings)"))
        val keys=listOf("default","low","medium","high","xhigh")
        content.addView(Spinner(this).apply{
            adapter=ArrayAdapter(this@PanelActivity,android.R.layout.simple_spinner_dropdown_item,listOf("Model default","Low / fast","Medium","High","Extra high"))
            setSelection(keys.indexOf(session.effort).coerceAtLeast(0))
            isEnabled=!session.busy
            onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener{
                override fun onNothingSelected(parent:AdapterView<*>?){}
                override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){session.chooseEffort(keys[position])}
            }
        })
        dialog.show()
    }

    private fun settings(){
        val content=column()
        content.addView(label("Movement (room geometry required for Follow or Patrol)"))
        val moves=listOf("Stationary","Follow","Patrol")
        val motion=Spinner(this).apply{adapter=ArrayAdapter(this@PanelActivity,android.R.layout.simple_spinner_dropdown_item,moves);setSelection(moves.indexOf(session.movement).coerceAtLeast(0))}
        content.addView(motion)
        content.addView(label("Avatar reaction"))
        val reactions=listOf("Wave","Pulse","None")
        val reaction=Spinner(this).apply{adapter=ArrayAdapter(this@PanelActivity,android.R.layout.simple_spinner_dropdown_item,reactions);setSelection(reactions.indexOf(session.reaction).coerceAtLeast(0))}
        content.addView(reaction)
        content.addView(label("Reaction cooldown (milliseconds, 0–180000)"))
        val cooldown=EditText(this).apply{inputType=android.text.InputType.TYPE_CLASS_NUMBER;setText(session.cooldownMs.toString())}
        content.addView(cooldown)
        content.addView(label("Payments are not implemented. No autonomous external operations or background sensor recording."))
        val d=AlertDialog.Builder(this).setTitle("Avatar preferences").setView(content).setNegativeButton("Cancel",null)
            .setPositiveButton("Save",null).setNeutralButton("Session permissions"){_,_->sessionSettings(false)}.create()
        d.setOnShowListener{d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val n=cooldown.text.toString().toLongOrNull()
            if(n==null||n !in 0L..180_000L){cooldown.error="Enter 0–180000";return@setOnClickListener}
            session.setMotion(moves[motion.selectedItemPosition]);session.setReaction(reactions[reaction.selectedItemPosition],n);d.dismiss()
        }}
        d.show()
    }
    private fun sessionSettings(initial:Boolean){
        if(sessionDialog?.isShowing==true)return
        val content=column()
        content.addView(label("Choose what this session may do. Money operations and paid fallbacks are disabled. The app does not execute background tasks or access sensors automatically."))
        val approvals=RadioGroup(this).apply{orientation=RadioGroup.VERTICAL}
        val always=RadioButton(this).apply{id=View.generateViewId();text="Ask for every AI request"}
        val optional=RadioButton(this).apply{id=View.generateViewId();text="Normal requests allowed when I press Send; force approval optional"}
        approvals.addView(always);approvals.addView(optional);approvals.check(if(session.policy=="optional")optional.id else always.id)
        content.addView(approvals)
        fun check(text:String,selected:Boolean)=CheckBox(this).apply{this.text=text;isChecked=selected;content.addView(this)}
        val mic=check("Allow push-to-talk microphone requests",session.microphoneAllowed)
        val room=check("Allow explicit room geometry loading",session.roomAllowed)
        val speak=check("Read replies aloud using installed offline voices",session.speakReplies)
        val remember=check("Save local conversation history between sessions",session.retainHistory)
        val d=AlertDialog.Builder(this).setTitle("Session permissions").setView(ScrollView(this).apply{addView(content)})
            .setCancelable(!initial).setPositiveButton("Continue"){_,_->
                session.configure(if(approvals.checkedRadioButtonId==optional.id)"optional" else "always",
                    mic.isChecked,room.isChecked,speak.isChecked,remember.isChecked)
                if(!mic.isChecked)stopVoice()
                if(!speak.isChecked)tts?.stop()
            }.create()
        sessionDialog=d;d.show()
    }

    private fun startVoice(){
        if(session.busy||listening)return
        if(!session.microphoneAllowed){sessionSettings(false);return}
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),21);return
        }
        if(SpeechRecognizer.isOnDeviceRecognitionAvailable(this)){listen(true);return}
        if(!SpeechRecognizer.isRecognitionAvailable(this)){
            session.report("No compatible speech recognizer is exposed. Type, or use voice in the official ChatGPT browser.");return
        }
        AlertDialog.Builder(this).setTitle("Use the headset speech service?")
            .setMessage("An on-device recognizer was not detected. The system speech provider may process audio online. It will only run for this explicit utterance. This app does not use a paid audio API. The transcript stays in the composer until you send it.")
            .setNegativeButton("Cancel",null).setPositiveButton("Continue"){_,_->listen(false)}.show()
    }
    override fun onRequestPermissionsResult(code:Int,permissions:Array<out String>,results:IntArray){
        super.onRequestPermissionsResult(code,permissions,results)
        if(code==21){if(results.firstOrNull()==PackageManager.PERMISSION_GRANTED&&foreground&&session.microphoneAllowed)startVoice()
            else session.report("Microphone permission denied. Typing remains available.")}
    }
    private fun stopVoice(){
        listening=false
        speech?.let{runCatching{it.cancel()};runCatching{it.destroy()}}
        speech=null
        if(::talkButton.isInitialized)talkButton.isEnabled=!session.busy
    }
    private fun listen(onDevice:Boolean){
        if(!foreground||!session.microphoneAllowed||checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)return
        stopVoice();tts?.stop()
        try{
            val recognizer=if(onDevice)SpeechRecognizer.createOnDeviceSpeechRecognizer(this) else SpeechRecognizer.createSpeechRecognizer(this)
            speech=recognizer;listening=true
            recognizer.setRecognitionListener(object:RecognitionListener{
                override fun onReadyForSpeech(params:Bundle?){if(speech===recognizer)session.report("Listening… speak now.")}
                override fun onBeginningOfSpeech(){}
                override fun onRmsChanged(rmsdB:Float){}
                override fun onBufferReceived(buffer:ByteArray?){}
                override fun onEndOfSpeech(){if(speech===recognizer)session.report("Finishing speech recognition…")}
                override fun onError(error:Int){if(speech===recognizer){stopVoice();session.report("Speech recognition unavailable or interrupted (code "+error+"). Type or use official ChatGPT voice.")}}
                override fun onResults(results:Bundle?){
                    if(speech!==recognizer)return
                    val text=results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    stopVoice()
                    if(!text.isNullOrBlank()&&foreground){
                        composer.setText(text);composer.setSelection(composer.text.length);session.report("Review your transcript, then press Send.")
                    }else session.report("No speech transcript returned.")
                }
                override fun onPartialResults(partialResults:Bundle?){}
                override fun onEvent(eventType:Int,params:Bundle?){}
            })
            recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply{
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE,Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,onDevice)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,1)
            })
            session.report("Starting microphone…")
        }catch(_:Exception){stopVoice();session.report("Speech service could not start. Typing remains available.")}
    }
    private fun speak(text:String){
        if(!foreground||!session.speakReplies)return
        fun play(){
            val engine=tts ?: return
            val local=engine.voices?.firstOrNull{!it.isNetworkConnectionRequired&&it.locale.language==Locale.getDefault().language}
                ?:engine.voices?.firstOrNull{!it.isNetworkConnectionRequired&&it.locale.language=="en"}
            if(local==null){session.report("No installed offline speech voice; the text response is available.");return}
            engine.setVoice(local)
            val limit=minOf(TextToSpeech.getMaxSpeechInputLength()-1,3800)
            text.chunked(limit).take(30).forEachIndexed{i,chunk->engine.speak(chunk,if(i==0)TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD,null,"reply-"+session.replySerial+"-"+i)}
            stopButton.isEnabled=true
        }
        if(ttsReady){play();return}
        tts?.shutdown()
        tts=TextToSpeech(this){code->runOnUiThread{
            if(isDestroyed)return@runOnUiThread
            ttsReady=code==TextToSpeech.SUCCESS
            if(ttsReady&&foreground&&session.speakReplies)play()
            else if(!ttsReady)session.report("Speech playback engine unavailable.")
        }}
    }
    private fun saveAnswer(){
        if(session.lastReply.isBlank()){session.report("No completed reply to save in this session.");return}
        if(exportText!=null)return
        exportText=session.lastReply
        try{startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/plain").putExtra(Intent.EXTRA_TITLE,"quest-assistant-answer.txt"),44)}
        catch(_:Exception){exportText=null;session.report("File picker unavailable.")}
    }
    override fun onActivityResult(code:Int,result:Int,data:Intent?){
        super.onActivityResult(code,result,data)
        if(code!=44)return
        val text=exportText;exportText=null
        if(result==RESULT_OK&&text!=null)data?.data?.let{uri->
            try{requireNotNull(contentResolver.openOutputStream(uri,"w")).use{it.write(text.toByteArray(Charsets.UTF_8))};session.report("Answer saved to selected file.")}
            catch(_:Exception){session.report("File could not be saved.")}
        }
    }
}
