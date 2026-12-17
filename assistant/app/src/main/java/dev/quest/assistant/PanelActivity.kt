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
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*

/** Windowed assistant: works independently of the immersive activity. */
class PanelActivity : Activity() {
    companion object {
        internal const val SHOW_ACCEPTANCE_RESULTS = "dev.quest.assistant.SHOW_ACCEPTANCE_RESULTS"
    }

    private val session=AssistantSession
    private val stremioSetup by lazy { StremioSetup(this) { owned(it) } }
    private lateinit var bridge:QuestBridge
    private lateinit var headsetActions:HeadsetActions
    private lateinit var localActions:LocalActionController
    private lateinit var voiceApprovals:VoiceApprovals
    private lateinit var voiceNav:VoiceNavigation
    private var narration:Narration?=null
    private var readingToken=-1L
    private fun streamingStory()=narration!=null&&readingToken==session.operationToken()&&readingToken==session.narrationToken
    private fun interruptReply(){
        val token=readingToken
        stopReplySpeech()
        if(session.busy&&token>=0L){
            if(lastSubmittedPrompt.isNotBlank()&&composer.text.toString().trim()==lastSubmittedPrompt)composer.setText("")
            lastSubmittedPrompt="";spokenDraft=null
            session.interruptNarration(token)
        }
    }
    private var replySpeaking=false
    private var replyWords=""
    private var spokenDraft:String?=null
    private var replyTicket=0L
    private var replyInPlayback=0L
    private lateinit var shellControl:PrivilegedAppControl
    private lateinit var shellButton:Button
    private lateinit var visionButton:Button
    private lateinit var mediaButton:Button
    private var visionTicket=-1L
    private var visionDialog:AlertDialog?=null
    private val visionRequestCode=71
    private var shellStatusView:TextView?=null
    private var shellDialog:AlertDialog?=null
    private var submitDialog:AlertDialog?=null
    private var enteringRoom=false
    private lateinit var nativeButton:Button
    private lateinit var bridgeButton:Button
    private lateinit var accountLine:TextView
    private lateinit var statusLine:TextView
    private lateinit var voiceLine:TextView
    private var voiceState="Off"
    private var voiceMeter=""
    private var voiceDetail=""
    private var pendingBackgroundVoice=false
    private var voicePermissionPromptOpen=false
    private lateinit var titleLine:TextView
    private lateinit var messages:LinearLayout
    private lateinit var connectionButton:Button
    private var sidebar:LinearLayout?=null
    private var navDialog:AlertDialog?=null
    private var navList:LinearLayout?=null
    private var navSearch=""
    private var renderedMessages:List<AssistantSession.ChatMessage> = emptyList()
    private var renderedThread=""
    private var renderedNav=""
    private var lastSubmittedPrompt=""
    private lateinit var scroll:ScrollView
    private lateinit var composer:EditText
    private lateinit var sendButton:Button
    private lateinit var stopButton:Button
    private lateinit var talkButton:Button
    private lateinit var chatButton:Button
    private lateinit var workButton:Button
    private lateinit var force:CheckBox
    private var voicePractice:PracticeSession?=null
    private val speech by lazy { OfflineSpeech(this) }
    private var foreground=false
    private var observedReply=0L
    private var exportText:String?=null
    private var sessionDialog:AlertDialog?=null
    private var acceptanceDialog:AlertDialog?=null
    private var mediaSetupFeedback:String?=null
    private var refreshAcceptanceDialog:(()->Unit)?=null
    private var pendingAcceptanceResults=false
    private val watcher:()->Unit={render()}

    private val bg=Color.rgb(24,24,24)
    private val surface=Color.rgb(43,43,43)
    private val soft=Color.rgb(183,183,183)
    private val blue=Color.rgb(45,100,160)
    private val orange=Color.rgb(156,80,28)
    private val side=Color.rgb(17,17,17)
    private val accent=Color.rgb(234,234,234)
    private fun dp(value:Int)=(value*resources.displayMetrics.density).toInt()
    private fun shape(color:Int,radius:Int=12)=GradientDrawable().apply{setColor(color);cornerRadius=dp(radius).toFloat()}
    private fun label(value:String,size:Float=15f,color:Int=Color.WHITE)=TextView(this).apply{
        text=value;textSize=size;setTextColor(color);setPadding(dp(6),dp(4),dp(6),dp(4))
    }
    private fun action(value:String,handler:()->Unit)=Button(this).apply{
        text=value;isAllCaps=false;minHeight=dp(44);minimumHeight=dp(44);textSize=14f;setTextColor(Color.WHITE);backgroundTintList=android.content.res.ColorStateList.valueOf(surface);setOnClickListener{handler()}
    }
    private fun row(parent:LinearLayout,vararg children:View):LinearLayout {
        val r=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        children.forEach{r.addView(it,LinearLayout.LayoutParams(0,-2,1f))}
        parent.addView(r,LinearLayout.LayoutParams(-1,-2));return r
    }
    private fun column()=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(12),dp(16),dp(12))}
    private fun owned(d:AlertDialog):AlertDialog{d.show();voiceNav.register(d);return d}
    private fun openBrowser(uri:Uri) {
        try{startActivity(Intent(Intent.ACTION_VIEW,uri))}
        catch(_:Exception){session.report("The system browser could not be opened.")}
    }
    private fun official(){openBrowser(Uri.parse("https://chatgpt.com/"))}
    private fun launchAuth(uri:Uri){startActivity(Intent(Intent.ACTION_VIEW,uri))}
    private fun navButton(title:String,handler:()->Unit)=action(title,handler).apply{
        gravity=Gravity.CENTER_VERTICAL or Gravity.START
        setPadding(dp(12),dp(6),dp(8),dp(6))
        maxLines=2
    }
    private fun buildNavigation():LinearLayout{
        val layout=column().apply{setBackgroundColor(side);setPadding(dp(10),dp(10),dp(10),dp(10))}
        layout.addView(label("QUEST ASSISTANT",13f,soft).apply{typeface=Typeface.DEFAULT_BOLD})
        layout.addView(navButton("+  New local chat"){session.newConversation();navDialog?.dismiss()})
        layout.addView(navButton("Open official ChatGPT ↗"){official()})
        layout.addView(navButton(HeadsetAcceptance.TITLE){navDialog?.dismiss();showAcceptance()})
        layout.addView(label("CHATGPT ACCOUNT  ·  BROWSER",11f,soft))
        layout.addView(navButton("Projects, recents, maps & sites ↗"){official()})
        layout.addView(navButton("GPTs ↗"){openBrowser(Uri.parse("https://chatgpt.com/gpts"))})
        layout.addView(navButton("Images ↗"){openBrowser(Uri.parse("https://chatgpt.com/images"))})
        layout.addView(navButton("Codex ↗"){openBrowser(Uri.parse("https://chatgpt.com/codex"))})
        layout.addView(label("Official features open in the system browser. They are not synced to local avatar chats.",11f,soft))
        layout.addView(label("LOCAL RECENTS",12f,soft).apply{typeface=Typeface.DEFAULT_BOLD})
        val search=EditText(this).apply{
            contentDescription="Search chats";hint="Search local chats";setSingleLine(true);textSize=14f;setTextColor(Color.WHITE);setHintTextColor(soft)
            setBackground(shape(surface));setPadding(dp(10),dp(6),dp(10),dp(6))
            addTextChangedListener(object:android.text.TextWatcher{
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){navSearch=s?.toString() ?: "";renderNav(true)}
                override fun afterTextChanged(s:android.text.Editable?){}
            })
        }
        layout.addView(search)
        navList=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        layout.addView(navList,LinearLayout.LayoutParams(-1,-2))
        return layout
    }
    private fun navigationDialog(){
        if(sidebar!=null)return
        val panel=buildNavigation()
        val d=AlertDialog.Builder(this).setTitle("Navigation").setView(ScrollView(this).apply{addView(panel)})
            .setNegativeButton("Close",null).create()
        navDialog=d
        d.setOnDismissListener{navDialog=null;navList=null;navSearch="";renderedNav=""}
        owned(d);renderNav(true)
    }
    private fun conversationMenu(id:String,title:String){
        if(session.busy)return
        val content=column()
        val d=AlertDialog.Builder(this).setTitle(title).setView(content).setNegativeButton("Close",null).create()
        content.addView(action("Rename"){
            d.dismiss()
            val input=EditText(this).apply{contentDescription="Chat name";setText(title);setSingleLine(true)}
            owned(AlertDialog.Builder(this).setTitle("Rename local chat").setView(input).setNegativeButton("Cancel",null)
                .setPositiveButton("Save"){_,_->session.renameConversation(id,input.text.toString())}.create())
        })
        content.addView(action("Delete local chat"){
            d.dismiss()
            owned(AlertDialog.Builder(this).setTitle("Delete local chat?").setMessage("Only this headset's local conversation is affected.")
                .setNegativeButton("Cancel",null).setPositiveButton("Delete"){_,_->session.deleteConversation(id)}.create())
        })
        owned(d)
    }
    private fun renderNav(forceUpdate:Boolean=false){
        val list=navList ?: return
        val recent=session.recentThreads()
        val key=session.activeThreadId()+"|"+session.busy+"|"+navSearch+"|"+recent.toString()
        if(!forceUpdate&&key==renderedNav)return
        renderedNav=key;list.removeAllViews()
        val filtered=recent.filter{it.title.contains(navSearch,true)}
        if(filtered.isEmpty())list.addView(label("No matching local chats",13f,soft))
        filtered.forEach{item->
            val b=navButton((if(item.id==session.activeThreadId())"●  " else "     ")+item.title){
                session.openConversation(item.id);navDialog?.dismiss()
            }
            b.isEnabled=!session.busy
            b.setOnLongClickListener{conversationMenu(item.id,item.title);true}
            if(item.id==session.activeThreadId())b.backgroundTintList=android.content.res.ColorStateList.valueOf(Color.rgb(61,61,61))
            list.addView(b)
        }
        list.addView(label("Long press a local chat to rename or delete.",11f,soft))
    }
    private fun renderMessages(){
        val data=session.messages()
        val thread=session.activeThreadId()
        if(data==renderedMessages&&thread==renderedThread&&messages.childCount>0)return
        val previous=renderedMessages
        val sameThread=thread==renderedThread
        renderedMessages=data;renderedThread=thread
        // Reuse the unchanged bubbles when a prompt and streaming reply are
        // appended. Never carry views across threads or reuse empty-state labels.
        var shared=0
        if(sameThread&&previous.isNotEmpty()&&data.isNotEmpty()&&messages.childCount==previous.size){
            val limit=minOf(previous.size,data.size)
            while(shared<limit&&previous[shared]==data[shared])shared++
        }
        val incremental=shared==data.lastIndex&&data.size==previous.size&&sameThread
        if(shared==0)messages.removeAllViews()
        else if(messages.childCount>shared)messages.removeViews(shared,messages.childCount-shared)
        if(data.isEmpty()){
            messages.addView(label("How can I help?",28f).apply{gravity=Gravity.CENTER;setPadding(dp(12),dp(65),dp(12),dp(12));typeface=Typeface.DEFAULT_BOLD})
            messages.addView(label("Start a local avatar conversation, or open official ChatGPT for your account history and tools.",15f,soft).apply{gravity=Gravity.CENTER})
        }else for(index in shared until data.size){
            val message=data[index]
            val user=message.role=="user"
            val container=LinearLayout(this).apply{
                orientation=LinearLayout.VERTICAL
                gravity=if(user)Gravity.END else Gravity.START
                setPadding(dp(8),dp(8),dp(8),dp(8))
            }
            container.addView(label(message.name,12f,soft).apply{typeface=Typeface.DEFAULT_BOLD})
            val bubble=label(message.content,17f).apply{
                setTextIsSelectable(true)
                setPadding(dp(14),dp(10),dp(14),dp(10))
                setLineSpacing(dp(3).toFloat(),1f)
                if(user)background=shape(surface,18)
            }
            val bubbleWidth=if(user)ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
            container.addView(bubble,LinearLayout.LayoutParams(bubbleWidth,-2))
            messages.addView(container,LinearLayout.LayoutParams(-1,-2))
        }
        if(!sameThread||!incremental||scroll.scrollY+scroll.height>=messages.height-dp(120))scroll.post{scroll.fullScroll(View.FOCUS_DOWN)}
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState);session.init(this);observedReply=session.replySerial
        if(intent.action==SHOW_ACCEPTANCE_RESULTS)pendingAcceptanceResults=HeadsetAcceptance.consumeResultsDisplay()
        val shell=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;setBackgroundColor(bg)}
        if(resources.configuration.screenWidthDp>=720){
            val nav=buildNavigation();sidebar=nav
            shell.addView(ScrollView(this).apply{setBackgroundColor(side);addView(nav)},LinearLayout.LayoutParams(dp(232),-1))
        }
        val root=column().apply{setBackgroundColor(bg);setPadding(dp(18),dp(10),dp(18),dp(10))}
        shell.addView(root,LinearLayout.LayoutParams(0,-1,1f))
        val top=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        if(sidebar==null)top.addView(action("Menu"){navigationDialog()})
        titleLine=label("Quest Assistant",21f).apply{typeface=Typeface.DEFAULT_BOLD;maxLines=2}
        top.addView(titleLine,LinearLayout.LayoutParams(0,-2,1f))
        top.addView(action("Room"){enterRoom()})
        top.addView(action("Settings"){settings()})
        top.addView(action("Permissions"){if(!session.busy)sessionSettings(false)})
        root.addView(top)
        val accountRow=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        accountLine=label("",13f,soft);accountRow.addView(accountLine,LinearLayout.LayoutParams(0,-2,1f))
        connectionButton=action("Connect account"){accounts()}.apply{contentDescription="Account"}
        accountRow.addView(connectionButton)
        root.addView(accountRow)
        voiceNav=VoiceNavigation(this,{session.voiceModeActive&&session.microphoneAllowed},{false},
            {voicePractice!=null||(::voiceApprovals.isInitialized&&voiceApprovals.isActive())},
            {message->voiceDetail=message;updateVoiceLine()},::handleVoiceCommand,
            conversation=::submitVoicePrompt,canConverse={session.policy!=null&&session.canChat()},
            media={text,request,review->requestMedia(text,request,review,spoken=true)},
            busy={session.busy&&!streamingStory()},contextKey={voiceContextKey()},
            state={message->
                if(message=="Hearing speech…")voiceDetail=""
                voiceState=message;voiceMeter="";updateVoiceLine()
            },
            audioLevel={rms,threshold->voiceMeter=" · mic "+rms+" / threshold "+threshold;updateVoiceLine()},
            interruptOnly={restrictedTurn()},playback={replySpeaking},
            spokenText={replyWords},holdReply={speech.hold(it)},cutReply={interruptReply()})
        voiceApprovals=VoiceApprovals(this,{foreground},{session.voiceModeActive&&session.voiceApprovalAllowed&&session.microphoneAllowed},{false},
            {voiceNav.suspendAudio();stopReplySpeech()},{message->voiceDetail=message;updateVoiceLine()},
            {message->voiceState=message;voiceMeter="";updateVoiceLine()},
            {voiceNav.register(it)},{stopEverything()})
        shellControl=PrivilegedAppControl(this,{foreground&&session.shellToolsAllowed},{message->session.report(message);refreshShellStatus()})
        headsetActions=HeadsetActions(this){voiceNav.register(it)}
        localActions=LocalActionController(this,headsetActions,voiceApprovals,shellControl)
        bridgeButton=action("Quest bridge: Off"){bridge.showSetup()}.apply{contentDescription="Quest bridge"}
        bridge=QuestBridge(this,{status->bridgeButton.text="Quest bridge: "+status},headsetActions,voiceApprovals,
            {!session.busy&&submitDialog==null&&sessionDialog?.isShowing!=true&&!replySpeaking},{voiceNav.register(it)})
        nativeButton=action("Native AI tools: Off"){if(!session.busy)sessionSettings(false)}.apply{contentDescription="Native tools"}
        row(root,nativeButton,bridgeButton)
        shellButton=action("Device control: Connect"){showShellControl()}.apply{contentDescription="Device control"}
        visionButton=action("Vision: capture"){openVision()}.apply{contentDescription="Vision"}
        mediaButton=action("Media navigation"){showMediaSetup()}.apply{contentDescription="Media navigation"}
        val checksButton=action("Checks"){showAcceptance()}.apply{contentDescription=HeadsetAcceptance.TITLE}
        row(root,shellButton,visionButton,mediaButton,checksButton)
        chatButton=action("Chat avatar"){session.selectMode("Chat")}
        workButton=action("Work specialist"){session.selectMode("Work")}
        row(root,chatButton,workButton,action("Official ChatGPT ↗"){official()})
        statusLine=label("",13f,soft);root.addView(statusLine)
        voiceLine=label("Voice Mode: Off",13f,soft).apply{maxLines=4};root.addView(voiceLine)
        scroll=ScrollView(this).apply{isFillViewport=true}
        messages=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(8),dp(4),dp(8),dp(8))}
        scroll.addView(messages,ViewGroup.LayoutParams(-1,-2))
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val box=column().apply{background=shape(surface,22);setPadding(dp(10),dp(8),dp(10),dp(8))}
        composer=EditText(this).apply{
            contentDescription="Message";hint="Message the selected avatar";minLines=2;maxLines=5
            setTextColor(Color.WHITE);setHintTextColor(soft);setBackgroundColor(Color.TRANSPARENT)
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setPadding(dp(10),dp(8),dp(10),dp(8))
        }
        box.addView(composer,LinearLayout.LayoutParams(-1,-2))
        force=CheckBox(this).apply{text="Require approval for this request";setTextColor(soft);textSize=12f}
        box.addView(force)
        talkButton=action("Start listening"){toggleVoiceMode()}.apply{contentDescription="Start listening"}
        sendButton=action("Send"){requestSend()}.apply{backgroundTintList=android.content.res.ColorStateList.valueOf(accent);setTextColor(Color.BLACK)}
        stopButton=action("Stop"){stopEverything()}
        row(box,talkButton,action("Voice setup"){calibrateVoice()},action("Mic test"){calibrateVoice(levels=true)},stopButton,sendButton)
        root.addView(box,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
        row(root,action("Hear Rosie"){
            if(!session.busy&&voicePractice==null&&!voiceApprovals.isActive()){
                voiceNav.suspendAudio()
                speak(RosieEnglish.PREVIEW,explicit=true)
            }
        },action("Save reply"){saveAnswer()},action("Save reply to Downloads"){saveToDownloads()},action("+ New chat"){session.newConversation()})
        setContentView(shell)
        render()
    }
    private fun refreshShellStatus(){
        if(!::shellControl.isInitialized)return
        shellStatusView?.text=shellControl.status()+
            if(!session.shellToolsAllowed)"\nSession device-control permission is OFF." else
                if(session.allActionsPreauthorized)"\nSession actions pre-authorized." else "\nIndividual force-stop approval required."
    }
    // Open an OS-owned developer settings screen only. Do not toggle settings,
    // launch a private pairing activity, or grant debugging permission.
    private fun openAndroidDeveloperOptions(){
        if(!foreground)return
        val packageName="com.android.settings"
        val action=android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
        val args=Bundle().apply{putString(":settings:fragment_args_key","toggle_adb_wireless")}
        val intent=Intent(action).setPackage(packageName).putExtra(":settings:show_fragment_args",args)
        try{
            val resolved=packageManager.resolveActivity(intent,PackageManager.ResolveInfoFlags.of(0L))?.activityInfo
            if(resolved==null||!resolved.exported||resolved.packageName!=packageName){
                session.report("Android Developer Options are not exposed on this headset. Use the authorized USB debugging setup if available.")
                return
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
            startActivity(intent)
        }catch(_:Exception){
            session.report("Horizon OS did not allow Android Developer Options to open. Use authorized USB debugging instead.")
        }
    }
    // Navigate to the system-owned App Info page for Android Settings.
    // The user must press Open and enable any developer settings themselves.
    private fun openAndroidSettingsAppInfo(){
        if(!foreground)return
        val pkg="com.android.settings"
        val intent=Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:"+pkg)).setPackage(pkg)
        fun failure(message:String){
            session.report(message)
            shellStatusView?.text=message
        }
        try{
            val resolved=packageManager.resolveActivity(intent,PackageManager.ResolveInfoFlags.of(0L))?.activityInfo
            if(resolved==null||!resolved.exported||resolved.packageName!=pkg){
                failure("Android Settings App Info is not exposed on this firmware. Use authorized USB debugging to start Shizuku.")
                return
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
            startActivity(intent)
        }catch(_:Exception){
            failure("Horizon OS rejected the Android Settings App Info shortcut. No settings were changed.")
        }
    }
    private fun openWirelessPairing(){
        if(session.busy)return
        if(!session.shellToolsAllowed){shellDialog?.dismiss();sessionSettings(false);return}
        try{
            stopListening()
            shellDialog?.dismiss()
            startActivity(Intent(this,WirelessAdbActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT))
        }catch(_:Exception){session.report("Wireless ADB pairing panel could not open.")}
    }
    private fun showShellControl(){
        if(shellDialog?.isShowing==true){refreshShellStatus();return}
        val content=column()
        shellStatusView=label(shellControl.status(),16f)
        content.addView(shellStatusView)
        content.addView(action("Wireless ADB pairing"){openWirelessPairing()})
        content.addView(label("Automatic local port discovery and connection without a computer or Shizuku. Open the Android pairing-code dialog and enter its six digits; manual ports remain available if discovery fails. Pairing authorization lasts for this session.",13f,soft))
        content.addView(action("Disconnect wireless ADB"){LocalWirelessAdb.disconnect();session.report("Wireless authorization forgotten. Remove the paired device in Android Settings to revoke its OS-side key.");refreshShellStatus()})
        content.addView(label("Optional Shizuku fallback: 1. Install/open official Shizuku. 2. Start its service using authorized wireless or USB debugging. 3. Enable Shizuku in Permissions (or Allow all). 4. Connect and grant the official Shizuku permission. Return here; the connection continues automatically.",14f,soft))
        content.addView(label("Only the restricted non-system app force-stop tool is supported. No arbitrary shell, root, input injection or screen capture. The service is released while this panel is inactive and reconnects on return if you requested it in this session. Force-stop may lose unsaved work.",13f,soft))
        content.addView(action("Open Android Settings App Info"){openAndroidSettingsAppInfo()})
        content.addView(label("If Developer Options says Please enable Developer, open Settings App Info, choose Open, then look for About Headset and Build number. Android's Developer Options must be enabled by you. This does not change settings or request root.",13f,soft))
        content.addView(action("Open Android Developer Options"){openAndroidDeveloperOptions()})
        content.addView(label("If Wireless Debugging is missing from Quest settings, try this shortcut. It opens Android's own settings, if exposed by Horizon OS. You must enable and pair debugging yourself.",13f,soft))
        content.addView(action("Open Shizuku"){shellControl.openManager()})
        content.addView(action("Official Shizuku downloads"){openBrowser(Uri.parse("https://github.com/RikkaApps/Shizuku/releases"))})
        content.addView(action("Shizuku setup guide"){openBrowser(Uri.parse("https://shizuku.rikka.app/guide/setup/"))})
        val d=AlertDialog.Builder(this).setTitle("Device control").setView(ScrollView(this).apply{addView(content)})
            .setNegativeButton("Close",null).create()
        content.addView(action("Session permissions"){d.dismiss();sessionSettings(false)})
        content.addView(action("Connect to Shizuku"){
            if(!session.shellToolsAllowed){d.dismiss();sessionSettings(false)}
            else {shellControl.connect();refreshShellStatus()}
        })
        content.addView(action("Disconnect Shizuku"){shellControl.disconnect();session.report("Shizuku disconnected.");refreshShellStatus()})
        content.addView(action("Refresh connection status"){refreshShellStatus()})
        shellDialog=d
        d.setOnDismissListener{if(shellDialog===d){shellDialog=null;shellStatusView=null}}
        owned(d);refreshShellStatus()
    }
    private val refreshVoiceIndicator:()->Unit={updateVoiceLine()}
    override fun onStart(){
        super.onStart()
        if(::bridge.isInitialized)bridge.onVisible()
        BackgroundVoiceService.observePanel(refreshVoiceIndicator)
    }
    override fun onStop(){BackgroundVoiceService.forgetPanel(refreshVoiceIndicator);stremioSetup.stop();if(::bridge.isInitialized)bridge.onHidden();super.onStop()}
    override fun onResume(){
        super.onResume();BackgroundVoiceService.panelResumed();foreground=true;if(::localActions.isInitialized)localActions.onResume();session.subscribe(watcher);voiceNav.resume()
        if(::shellControl.isInitialized)shellControl.onResume()
        if(session.policy==null)sessionSettings(true)
        else maybeStartBackgroundVoice()
        refreshShellStatus()
        onMediaSetupFocusReturned()
    }
    override fun onPause(){
        voicePractice?.close()
        visionDialog?.dismiss()
        foreground=false;speech.discardOpening();if(::voiceNav.isInitialized)voiceNav.pause();if(::voiceApprovals.isInitialized)voiceApprovals.stopAll();submitDialog?.dismiss();submitDialog=null;if(::localActions.isInitialized)localActions.onPause();if(::shellControl.isInitialized)shellControl.onPause();session.unsubscribe(watcher);stopReplySpeech(handoff=BackgroundVoiceService.enabled());super.onPause()
    }
    override fun onDestroy(){
        clearVision()
        if(::voiceNav.isInitialized)voiceNav.destroy();if(::voiceApprovals.isInitialized)voiceApprovals.destroy();if(::localActions.isInitialized)localActions.onPause();if(::shellControl.isInitialized)shellControl.destroy();if(::headsetActions.isInitialized)headsetActions.dismissMessage();if(::bridge.isInitialized)bridge.onDestroy();session.unsubscribe(watcher);speech.shutdown()
        if(isFinishing&&!enteringRoom&&!BackgroundVoiceService.panelRemoved())session.endOperationalSession()
        super.onDestroy()
    }
    override fun onWindowFocusChanged(hasFocus:Boolean){
        super.onWindowFocusChanged(hasFocus)
        if(hasFocus&&::voiceNav.isInitialized){
            voiceNav.claim()
            maybeStartBackgroundVoice()
            onMediaSetupFocusReturned()
            maybeShowAcceptanceResults()
        }
        if(!hasFocus&&BackgroundVoiceService.enabled()&&!VoiceNavigation.reservesMicrophone())
            stopReplySpeech(handoff=true)
    }
    override fun onNewIntent(intent:Intent){
        super.onNewIntent(intent)
        if(intent.action==SHOW_ACCEPTANCE_RESULTS&&HeadsetAcceptance.consumeResultsDisplay()){
            pendingAcceptanceResults=true
            maybeShowAcceptanceResults()
        }
    }
    private fun maybeShowAcceptanceResults(){
        if(pendingAcceptanceResults&&foreground&&hasWindowFocus()&&showAcceptance())pendingAcceptanceResults=false
    }
    private fun onMediaSetupFocusReturned(){
        if(!foreground||(!hasWindowFocus()&&acceptanceDialog?.window?.decorView?.hasWindowFocus()!=true))return
        session.mediaSettingsVisible(false)
        if(session.waitingForAcceptanceMedia&&MediaNavigation.available()&&!session.busy&&
            submitDialog==null&&!voiceApprovals.isActive()&&!bridge.hasPendingApproval()){
            if(session.resumeAcceptanceAfterMediaSetup())acceptanceDialog?.dismiss()
        }
    }
    private fun render(){
        if(!::titleLine.isInitialized)return
        titleLine.text=session.activeTitle()
        nativeButton.text=if(session.nativeToolsAllowed)"Native AI tools: "+(if(session.nativeConfirmEach)"Ask" else "Session allowed") else "Native AI tools: Off"
        nativeButton.isEnabled=!session.busy
        shellButton.text=if(!session.shellToolsAllowed)"Device control: permission off" else if(LocalWirelessAdb.ready(session.nativePermissionEpoch))"Wireless ADB: Ready" else if(LocalWirelessAdb.paired(session.nativePermissionEpoch))"Wireless ADB: paired — connect" else if(shellControl.ready())"Shizuku: Ready" else "Device control: Connect"
        refreshShellStatus()
        shellButton.isEnabled=!session.busy
        visionButton.text=when{
            VisionCapture.frame()!=null->"Vision: review image"
            VisionCapture.capturing()->"Vision: capturing — cancel"
            else->"Vision: capture"
        }
        visionButton.isEnabled=!session.busy
        mediaButton.text=if(MediaNavigation.available())"Media: ready" else "Media: setup"
        mediaButton.isEnabled=!session.busy
        val profile=session.account
        val model=session.models.firstOrNull{it.id==session.selectedModel}?.title ?: "No model selected"
        accountLine.text=(profile?.label ?: "Not connected")+" · "+model+" · "+session.effort+"\n"+session.connectionStep()
        connectionButton.text=if(session.canChat())"Account / model" else session.connectionStep()
        statusLine.text=session.status+(if(session.connectionError.isNotBlank()&&!session.status.contains(session.connectionError))"\n"+session.connectionError else "")
        chatButton.backgroundTintList=android.content.res.ColorStateList.valueOf(if(session.mode=="Chat")blue else surface)
        workButton.backgroundTintList=android.content.res.ColorStateList.valueOf(if(session.mode=="Work")orange else surface)
        chatButton.setTextColor(Color.WHITE);workButton.setTextColor(Color.WHITE)
        composer.isEnabled=!session.busy
        sendButton.isEnabled=!session.busy
        talkButton.isEnabled=true
        refreshListeningButton()
        stopButton.isEnabled=session.busy||session.waitingForAcceptanceMedia||session.voiceModeActive||
            replySpeaking||voiceApprovals.isActive()
        updateVoiceLine()
        refreshAcceptanceDialog?.invoke()
        if(session.waitingForAcceptanceMedia&&MediaNavigation.available())window.decorView.post{onMediaSetupFocusReturned()}
        val canRead=foreground&&(!BackgroundVoiceService.enabled()||VoiceNavigation.reservesMicrophone())&&
            voicePractice==null&&!voiceApprovals.isActive()&&(session.speakReplies||session.voiceModeActive)
        if(canRead)speech.warmUp()
        if(!canRead)speech.discardOpening()
        if(narration!=null&&(!canRead||!streamingStory()||session.busy&&session.draftAnswer.isBlank()||
                !session.busy&&session.replySerial==observedReply&&replyInPlayback==0L))stopReplySpeech()
        if(canRead&&session.busy&&session.narrationToken==session.operationToken()&&session.draftAnswer.isNotBlank()){
            val text=session.draftAnswer
            if(narration==null&&Narration.boundary(text,true,false)>0){
                val feed=Narration().apply{update(text)}
                speak(text,feed=feed)
            }else if(streamingStory()){
                replyWords=text
                narration?.update(text)
            }
        }
        if(session.replySerial!=observedReply){
            observedReply=session.replySerial
            if(lastSubmittedPrompt.isNotBlank()&&composer.text.toString().trim()==lastSubmittedPrompt)composer.setText("")
            lastSubmittedPrompt=""
            spokenDraft=null
            if(canRead&&session.claimSpokenReply(observedReply)){
                if(streamingStory()&&!session.busy&&session.lastReply.startsWith(replyWords)){
                    replyInPlayback=observedReply;replyWords=session.lastReply
                    narration?.update(session.lastReply,complete=true)
                }else speak(session.spokenReply,serial=observedReply)
            }
        }
        if(!session.busy)speech.discardOpening()
        renderMessages();renderNav()
    }

    private fun enterRoom(){
        if(session.policy==null){sessionSettings(true);return}
        try{
            enteringRoom=true
            startActivity(Intent(this,RoomActivity::class.java).apply{action=Intent.ACTION_MAIN;addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)})
            finishAndRemoveTask()
        }catch(_:Exception){enteringRoom=false;session.report("Could not start the immersive room.")}
    }
    private fun clearVision(){
        visionTicket=-1L;visionDialog?.dismiss();visionDialog=null
        VisionCapture.clear()
        stopService(Intent(this,VisionCaptureService::class.java))
    }
    private fun openVision(){
        if(!foreground||session.busy)return
        if(session.policy==null){sessionSettings(true);return}
        if(bridge.hasPendingApproval()){session.report("Resolve the pending MCP approval first.");return}
        if(VisionCapture.capturing()){
            clearVision();session.report("Screen capture cancelled.");return
        }
        val jpeg=VisionCapture.frame()
        if(jpeg!=null){reviewVision(jpeg);return}
        stopListening()
        val d=AlertDialog.Builder(this).setTitle("Capture a screen image?")
            .setMessage("Choose a screen or application in Android's screen-sharing prompt. One still image will be captured locally after a short delay. You can review or discard it before anything is sent. Avoid passwords, payment screens and private information. Protected content may be blank.")
            .setNegativeButton("Cancel",null).setPositiveButton("Choose screen"){_,_->
                if(foreground&&!session.busy){
                    try{
                        visionTicket=VisionCapture.begin()
                        val manager=getSystemService(android.media.projection.MediaProjectionManager::class.java)
                        startActivityForResult(manager.createScreenCaptureIntent(),visionRequestCode)
                    }catch(_:Exception){clearVision();session.report("Horizon OS did not open the screen-sharing consent prompt.")}
                }
            }.create()
        d.show()
    }
    private fun reviewVision(jpeg:ByteArray){
        if(visionDialog?.isShowing==true)return
        val preview=android.graphics.BitmapFactory.decodeByteArray(jpeg,0,jpeg.size)
            ?:run{clearVision();session.report("Screen preview could not be decoded.");return}
        val content=column()
        content.addView(label("Local preview — only this image will be shared. Check that the captured view is the intended app, not sensitive information. If the frame is black or incorrect, discard it.",14f,soft))
        val image=ImageView(this).apply{setImageBitmap(preview);adjustViewBounds=true;scaleType=ImageView.ScaleType.FIT_CENTER;contentDescription="Captured screen preview"}
        content.addView(image,LinearLayout.LayoutParams(-1,dp(250)))
        val question=EditText(this).apply{
            hint="Ask about this image";setText(composer.text.toString().trim().ifBlank{"What can you see in this image?"})
            setTextColor(Color.WHITE);isSaveEnabled=false;maxLines=4
        }
        content.addView(question)
        content.addView(label("Uses your connected ChatGPT plan with a compatible image-capable model. No separate API key or paid fallback. Image bytes are not saved in local chat history.",13f,soft))
        val d=AlertDialog.Builder(this).setTitle("Review and ask about screen")
            .setView(ScrollView(this).apply{addView(content)})
            .setNegativeButton("Discard"){_,_->
                clearVision()
                HeadsetAcceptance.note(HeadsetAcceptance.Signal.VISION_DISCARDED)
                session.report("Screen image discarded.")
            }
            .setPositiveButton("Send image to ChatGPT",null).create()
        visionDialog=d
        d.setOnDismissListener{
            image.setImageDrawable(null);preview.recycle()
            if(visionDialog===d)visionDialog=null
        }
        d.show()
        HeadsetAcceptance.note(HeadsetAcceptance.Signal.VISION_PREVIEW)
        d.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            if(!foreground||session.busy||bridge.hasPendingApproval()||VisionCapture.frame()!==jpeg){
                d.dismiss();session.report("Screen preview expired or the active session changed.");return@setOnClickListener
            }
            val text=question.text.toString().trim()
            if(text.isBlank()||text.length>24_000){question.error="Enter a question";return@setOnClickListener}
            if(!session.canChat()){session.report("Connect your ChatGPT plan and confirm included usage first.");return@setOnClickListener}
            voiceNav.suspendAudio();stopReplySpeech()
            if(session.send(text,vision=jpeg)){
                d.dismiss();clearVision()
            }
        }
    }
    private fun showMediaSetup(){
        if(!foreground||session.busy)return
        val state=MediaAccessibility.state(this)
        val builder=AlertDialog.Builder(this).setTitle("Media navigation")
            .setMessage(if(state==MediaAccessState.CONNECTED)
                "The Android media navigation service is connected. Try “Search YouTube for solar system” or “Play Breaking Bad on Stremio.”"
                else mediaSetupText(state))
            .setNegativeButton("Close",null)
        if(state!=MediaAccessState.CONNECTED){
            builder.setNeutralButton("Quest Assistant app info"){_,_->openMediaSystemSettings(MediaAccessibility.SettingsPage.APP_INFO)}
            builder.setPositiveButton("Accessibility settings"){_,_->openMediaSystemSettings(MediaAccessibility.SettingsPage.ACCESSIBILITY)}
        }
        owned(builder.create())
    }
    private fun mediaSetupText(state:MediaAccessState)=when(state){
        MediaAccessState.ENABLED -> "Android reports the service is enabled. Waiting for Android to connect it."
        else -> state.label+". Enable Quest Assistant media navigation in Android Accessibility. "+
            "If Android shows Restricted setting, open Quest Assistant app info and select ⋮ → Allow restricted settings if offered. "+
            "Then return to Accessibility and enable the service."
    }
    private fun openMediaSystemSettings(page:MediaAccessibility.SettingsPage):Boolean{
        if(!foreground||session.busy)return false
        voiceNav.suspendAudio();stopReplySpeech()
        session.mediaSettingsVisible(true)
        BackgroundVoiceService.yieldAudio()
        mediaSetupFeedback=null
        if(MediaAccessibility.open(this,page)){
            refreshAcceptanceDialog?.invoke()
            return true
        }
        session.mediaSettingsVisible(false)
        val label=if(page==MediaAccessibility.SettingsPage.APP_INFO)"Quest Assistant app info" else "Accessibility settings"
        val detail="Android could not open "+label+" from this shortcut."
        mediaSetupFeedback=detail
        session.report(detail)
        return false
    }
    private fun mediaTarget(app:MediaApp,stremio2DOnly:Boolean=false):Pair<InstalledApps,AppTarget>?{
        if(!foreground||session.busy||submitDialog!=null||bridge.hasPendingApproval())return null
        if(session.policy==null){sessionSettings(true);return null}
        if(!session.nativeToolsAllowed||!session.installedAppsAllowed){
            session.report("Enable native tools and installed-app tools in Permissions first.");sessionSettings(false);return null
        }
        val apps=InstalledApps(this)
        val launcher=apps.mediaLauncher(app,stremio2DOnly)
        val target=launcher.target
        if(target==null){localVoiceResult(launcher.detail);return null}
        return apps to target
    }
    private fun localVoiceResult(detail:String){
        session.report(detail)
        if(session.voiceModeActive)speak(detail)
    }
    private fun requestMediaLaunch(app:MediaApp){
        val (apps,target)=mediaTarget(app)?:return
        approveMedia("Open "+app.title+"?"){session.reportLocalReply(apps.launch(target).detail)}
    }
    private fun requestMedia(text:String,request:MediaRequest,reviewFirst:Boolean=false,spoken:Boolean=false){
        val (apps,target)=mediaTarget(request.app,request.stremio2DOnly)?:return
        if(!MediaNavigation.available()){showMediaSetup();return}
        val submit={spokenDecision:Boolean->
            voiceNav.suspendAudio();stopReplySpeech()
            lastSubmittedPrompt=text.takeIf{it==composer.text.toString().trim()}.orEmpty()
            if(!session.startMedia(text,request,target,spokenRequest=spoken,spokenApproval=spokenDecision){apps.launch(target)})lastSubmittedPrompt=""
        }
        val summary=when(val episode=request.episode){
            is EpisodeSelection.Movie -> "Play the movie "+request.query+(episode.year?.let{" ($it)"}?:"")+" in Stremio?"
            is EpisodeSelection.Exact -> "Play "+request.query+" "+episode.number.label+" in Stremio?"
            EpisodeSelection.Next -> "Play the next episode for the last identified Stremio series?"
            EpisodeSelection.EarliestUnwatched -> "Play the earliest unwatched episode of "+request.query+" in Stremio?"
            EpisodeSelection.Incomplete -> {
                session.reportLocalReply("Say both the season and episode, for example Play Breaking Bad season one episode one on Stremio.")
                return
            }
            null -> "Open "+request.app.title+" and "+(if(request.play)"search and play " else "search for ")+request.query+"?"
        }
        approveMedia(summary,reviewFirst||request.confirmAppName,submit)
    }
    private fun approveMedia(summary:String,reviewFirst:Boolean=false,action:(Boolean)->Unit){
        val epoch=session.nativePermissionEpoch
        val allowed={foreground&&!session.busy&&session.nativeToolsAllowed&&session.installedAppsAllowed&&session.nativePermissionEpoch==epoch}
        var spokenDecision=false
        val submit={if(allowed())action(spokenDecision)}
        if(session.mediaPreauthorized&&!force.isChecked)submit()
        else{
            val title=if(reviewFirst)"Confirm the recognised media request" else "Approve media navigation?"
            val decisionStatus=label("Use the buttons to decide.",16f).apply{
                setPadding(dp(22),dp(8),dp(22),dp(8))
            }
            val d=AlertDialog.Builder(this).setTitle(title).setView(decisionStatus)
                .setMessage(summary+" The action is limited to the selected app and its supported media controls.")
                .setNegativeButton("Deny",null).setPositiveButton("Approve"){_,_->voiceApprovals.stopFor(submitDialog);submit()}.create()
            submitDialog=d
            d.setOnDismissListener{voiceApprovals.stopFor(d);if(submitDialog===d)submitDialog=null}
            voiceApprovals.show(d,summary,allowed,{d.dismiss()},speakFirst=true,
                markSpoken={spokenDecision=true},display={decisionStatus.text=it})
        }
    }
    private fun requestSend(){
        val text=composer.text.toString().trim()
        if(text.isBlank())return
        if(session.busy||submitDialog!=null)return
        if(bridge.hasPendingApproval()){session.report("Resolve the pending MCP approval first.");return}
        if(VoiceUiWords.opensAcceptanceChecks(text)){
            if(showAcceptance())composer.setText("")
            return
        }
        if(session.policy==null){sessionSettings(true);return}
        val step=session.playerAnswer(text)?:MediaConversation.parse(text)
        if(step!=null&&!force.isChecked&&session.mediaPreauthorized){
            stopReplySpeech()
            voiceNav.suspendAudio()
            val spoken=spokenDraft==text
            composer.setText("")
            session.followMedia(text,step,spoken){true}
            return
        }
        session.movieChoice(text)?.let{requestMedia(text,it,spoken=spokenDraft==text);return}
        MediaRules.parse(text)?.let{requestMedia(text,it,spoken=spokenDraft==text);return}
        if(!session.canChat()){
            session.report("To send, use the setup button above: "+session.connectionStep()+". Your draft is still here.")
            return
        }
        val submit={
            voiceNav.suspendAudio();stopReplySpeech()
            val epoch=session.nativePermissionEpoch
            val confirm=SubmissionPolicy.requiresNativeApproval(session.nativeConfirmEach,force.isChecked)
            val elevated=session.shellToolsAllowed&&shellControl.ready()
            val preauthorized=session.allActionsPreauthorized&&!force.isChecked
            val exec=if(session.nativeToolsAllowed)localActions.bind(confirm,session.installedAppsAllowed,elevated,preauthorized){
                session.nativeToolsAllowed&&session.nativePermissionEpoch==epoch&&session.creditsVerified
            }else null
            if(session.nativeToolsAllowed&&exec==null)session.report("Native tools require the active, permitted assistant panel.")
            else{
                lastSubmittedPrompt=text
                if(!session.send(text,exec,elevated,force.isChecked,spokenRequest=spokenDraft==text,onOpening={part->
                    if(foreground&&session.nativePermissionEpoch==epoch&&!voiceApprovals.isActive()&&
                        voicePractice==null&&(session.speakReplies||session.voiceModeActive))speech.prepareOpening(part)
                }))lastSubmittedPrompt=""
            }
        }
        if(SubmissionPolicy.requiresApproval(session.policy,force.isChecked)){
            val d=AlertDialog.Builder(this).setTitle("Approve AI request?")
                .setMessage("Send this message and recent local conversation context to OpenAI using the selected plan connection?"+(if(session.nativeToolsAllowed)" The model may propose allowlisted local device actions." else "")+" No purchase or paid API fallback is available.")
                .setNegativeButton("Deny",null).setPositiveButton("Approve"){_,_->voiceApprovals.stopFor(submitDialog);submit()}.create()
            submitDialog=d
            d.setOnDismissListener{voiceApprovals.stopFor(d);if(submitDialog===d)submitDialog=null}
            voiceApprovals.show(d,"Send your current message and recent local context to OpenAI.",{foreground&&session.canChat()&&!session.busy},{d.dismiss();if(submitDialog===d)submitDialog=null;session.cancel()})
        }else submit()
    }
    private fun accounts(){
        val content=column()
        val p=session.account
        content.addView(label(p?.label ?: "No connected ChatGPT account",18f))
        content.addView(label("Connection: "+session.connectionStep(),16f))
        content.addView(label(session.status,14f,soft))
        if(session.connectionError.isNotBlank())content.addView(label(session.connectionError,14f,Color.rgb(255,176,150)))
        content.addView(label("1. Connect and grant plan access in the browser. 2. Check app credit settings and confirm below. 3. Models load automatically; pick one if desired. Return to the composer and press Send."))
        val dialog=AlertDialog.Builder(this).setTitle("Account and model").setView(ScrollView(this).apply{addView(content)}).setNegativeButton("Close",null).create()
        fun add(text:String,fn:()->Unit){content.addView(action(text){dialog.dismiss();fn()})}
        if(!session.busy){
            if(p?.enabled!=true)add(if(p==null)"Continue with ChatGPT" else "Reconnect and grant plan access"){session.signIn(p?.id){uri->launchAuth(uri)}}
            else add("Reconnect existing account"){session.signIn(p.id){uri->launchAuth(uri)}}
            add("Add another account or workspace"){session.signIn(null){uri->launchAuth(uri)}}
            session.accounts.filter{it.id!=p?.id}.forEach{saved->
                add("Use "+saved.label){session.switchAccount(saved.id);accounts()}
            }
            if(p!=null)add("Sign out"){session.signOut()}
        }else add("Cancel current operation"){session.cancel()}
        add("Manage plan usage and credits"){openBrowser(Uri.parse("https://chatgpt.com/settings/usage"))}
        content.addView(label("Before enabling requests, disable paid credits for this app in ChatGPT Settings → Usage → App limits. Your confirmation is saved for this account across updates and restarts. The headset cannot verify provider settings automatically; uncheck it before changing your credit limits. Reauthorization or plan/authorization errors may require confirmation again.",14f,soft))
        val checked=CheckBox(this).apply{
            contentDescription="Confirm paid credits disabled";text="I have disabled paid-credit use for this app."
            isChecked=session.creditsVerified
            isEnabled=p?.enabled==true&&!session.busy
            setOnCheckedChangeListener{_,v->session.allowIncludedUsage(v)}
        }
        content.addView(checked)
        if(!session.busy&&p?.enabled==true)add(if(session.models.isEmpty())"Retry model discovery" else "Refresh model catalogue"){session.refreshModels()}
        if(session.models.isNotEmpty()){
            content.addView(label("Model (account catalogue)"))
            val items=session.models
            val spinner=Spinner(this).apply{
                contentDescription="Model";adapter=ArrayAdapter(this@PanelActivity,android.R.layout.simple_spinner_dropdown_item,items.map{it.title})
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
            contentDescription="Reasoning effort";adapter=ArrayAdapter(this@PanelActivity,android.R.layout.simple_spinner_dropdown_item,listOf("Model default","Low / fast","Medium","High","Extra high"))
            setSelection(keys.indexOf(session.effort).coerceAtLeast(0))
            isEnabled=!session.busy
            onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener{
                override fun onNothingSelected(parent:AdapterView<*>?){}
                override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){session.chooseEffort(keys[position])}
            }
        })
        owned(dialog)
    }

    private fun settings(){
        val content=column()
        content.addView(action("Stremio add-ons"){stremioSetup.open()})
        content.addView(label("Movement (room geometry required for Follow or Patrol)"))
        val moves=listOf("Stationary","Follow","Patrol")
        val motion=Spinner(this).apply{contentDescription="Movement";adapter=ArrayAdapter(this@PanelActivity,android.R.layout.simple_spinner_dropdown_item,moves);setSelection(moves.indexOf(session.movement).coerceAtLeast(0))}
        content.addView(motion)
        content.addView(label("Avatar reaction"))
        val reactions=listOf("Wave","Pulse","None")
        val reaction=Spinner(this).apply{contentDescription="Reaction";adapter=ArrayAdapter(this@PanelActivity,android.R.layout.simple_spinner_dropdown_item,reactions);setSelection(reactions.indexOf(session.reaction).coerceAtLeast(0))}
        content.addView(reaction)
        content.addView(label("Reaction cooldown (milliseconds, 0–180000)"))
        val cooldown=EditText(this).apply{contentDescription="Cooldown";inputType=android.text.InputType.TYPE_CLASS_NUMBER;setText(session.cooldownMs.toString())}
        content.addView(cooldown)
        content.addView(label("Native AI tools are configured in Session permissions. No payment, screen capture, arbitrary UI input, unrestricted app control or background sensor recording."))
        val d=AlertDialog.Builder(this).setTitle("Settings").setView(ScrollView(this).apply{addView(content)}).setNegativeButton("Cancel",null)
            .setPositiveButton("Save",null).setNeutralButton("Session permissions"){_,_->sessionSettings(false)}.create()
        d.setOnShowListener{d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val n=cooldown.text.toString().toLongOrNull()
            if(n==null||n !in 0L..180_000L){cooldown.error="Enter 0–180000";return@setOnClickListener}
            session.setMotion(moves[motion.selectedItemPosition]);session.setReaction(reactions[reaction.selectedItemPosition],n);d.dismiss()
        }}
        owned(d)
    }
    private fun sessionSettings(initial:Boolean){
        if(sessionDialog?.isShowing==true)return
        val content=column()
        fun check(title:String,selected:Boolean,name:String)=CheckBox(this).apply{text=title;contentDescription=name;isChecked=selected;content.addView(this)}
        content.addView(label("Voice during playback · this session only",18f))
        val background=check("Keep listening in other apps until I say Stop listening",BackgroundVoiceService.enabled(),"Background voice")
        content.addView(label("Turn this on each session for Stremio and YouTube, even with Allow all. This also enables local Voice Mode. While you speak over Stremio 2D or YouTube, Rosie temporarily mutes all media on the headset. Use a volume key if you force-stop her while muted. No wake word. Closing the panel keeps voice on. Screen off pauses listening. Say Stop listening or use the notification to end it.",13f,soft))
        content.addView(label("Speech is recognized locally. Conversation and recent context can go to your approved ChatGPT plan. Nearby voices may trigger actions. Use earphones for media. With session media actions enabled, Rosie uses available Skip ad buttons in YouTube videos she starts.",13f,soft))
        val master=check("Allow all capabilities and actions for this session (no repeated approvals)",false,"Allow all capabilities")
        content.addView(label("Pre-authorizes all supported native actions for this session, including force-stop of eligible apps (may lose unsaved work). No repeated AI request or device-action approvals. Payments, unrestricted root/shell, protected OS prompts and remote MCP approvals are excluded. Wireless ADB or optional Shizuku still needs an authorized connection. Nearby speech may trigger requests in Voice Mode.",13f,soft))
        content.addView(label("Remembered preferences",18f))
        val voice=check("Enable local Voice Mode and spoken approvals (sends spoken prompts after silence)",session.voiceNavigationAllowed,"Voice Mode")
        val speak=check("Read replies aloud when not in Voice Mode",session.speakReplies,"Read replies aloud")
        val remember=check("Save encrypted local conversation history",session.retainHistory,"Save chat history")
        val native=check("Enable basic native tools (battery, avatar, local messages, fixed websites)",session.nativeToolsAllowed,"Native tools")
        val apps=check("Installed-app discovery and launching (targeted app names may be sent to AI)",session.installedAppsAllowed,"Installed apps")
        val confirmRequests=check("Ask again before sending an explicit AI request",session.confirmExplicitRequests&&!session.allActionsPreauthorized,"Confirm AI requests")
        content.addView(label("Fresh consent — this session only",18f))
        val room=check("Room geometry access",session.roomAllowed,"Room access")
        val shell=check("Device control: force-stop eligible installed apps",session.shellToolsAllowed,"Shell tools")
        val skipAction=check("Skip confirmations for media and ordinary device actions this session",!session.nativeConfirmEach,"Skip action confirmation")
        content.addView(label("Voice Mode uses the local English speech model. Nearby speech can be interpreted as a prompt. Say Stop to interrupt a task or Stop listening to end Voice Mode. Voice decisions are not speaker authentication. Without Allow all, force-stop requires individual approval. Allow all and skip-action consent are never remembered.",13f,soft))
        val capabilities=listOf(voice,native,apps,room,shell,skipAction)
        var saved=BooleanArray(capabilities.size)
        var savedConfirm=true
        var updatingMaster=false
        master.setOnCheckedChangeListener{_,checked->
            if(!updatingMaster){
                updatingMaster=true
                if(checked){
                    saved=BooleanArray(capabilities.size){capabilities[it].isChecked};savedConfirm=confirmRequests.isChecked
                    capabilities.forEach{it.isChecked=true};confirmRequests.isChecked=false
                }else{
                    capabilities.forEachIndexed{k,b->b.isChecked=saved[k]||(b===voice&&background.isChecked)};confirmRequests.isChecked=savedConfirm
                }
                updatingMaster=false
            }
        }
        background.setOnCheckedChangeListener{_,checked->if(checked)voice.isChecked=true}
        capabilities.forEach{box->box.setOnCheckedChangeListener{_,checked->
            if(box===voice&&!checked)background.isChecked=false
            if(!updatingMaster&&!checked&&master.isChecked){updatingMaster=true;master.isChecked=false;updatingMaster=false}
        }}
        confirmRequests.setOnCheckedChangeListener{_,checked->
            if(!updatingMaster&&checked&&master.isChecked){updatingMaster=true;master.isChecked=false;updatingMaster=false}
        }
        if(!initial&&session.allActionsPreauthorized){
            updatingMaster=true;master.isChecked=true;updatingMaster=false
            saved=BooleanArray(capabilities.size){capabilities[it]!==skipAction&&capabilities[it].isChecked}
            savedConfirm=session.confirmExplicitRequests
        }
        val builder=AlertDialog.Builder(this).setTitle("Permissions").setView(ScrollView(this).apply{addView(content)})
            .setCancelable(!initial).setPositiveButton("Continue"){_,_->
                pendingBackgroundVoice=voice.isChecked&&background.isChecked&&!BackgroundVoiceService.enabled()
                if(!voice.isChecked||!background.isChecked)BackgroundVoiceService.disable(this)
                session.configure(if(confirmRequests.isChecked)"always" else "optional",
                    voice.isChecked,room.isChecked,speak.isChecked,remember.isChecked,native.isChecked,!skipAction.isChecked,
                    apps.isChecked,voice.isChecked,false,shell.isChecked,voice.isChecked,master.isChecked)
                if(master.isChecked||skipAction.isChecked)force.isChecked=false
                if(!session.shellToolsAllowed){shellControl.disconnect();LocalWirelessAdb.disconnect()}
                voiceApprovals.useManual();localActions.cancelPending("Permissions changed.")
                if(voice.isChecked)enableVoiceAfterPermissions()
                else{voiceNav.suspendAudio();if(!speak.isChecked)stopReplySpeech()}
            }
        if(!initial)builder.setNegativeButton("Cancel",null)
        val d=builder.create()
        sessionDialog=d;owned(d)
    }

    private fun interrupting()=replySpeaking||restrictedTurn()
    private fun restrictedTurn()=session.busy&&!streamingStory()||submitDialog!=null||
        (::localActions.isInitialized&&localActions.hasPendingAction())||
        (::bridge.isInitialized&&bridge.hasPendingApproval())
    private fun voiceContextKey():String {
        if(!::composer.isInitialized)return ""
        val base=session.activeThreadId()+"|"+session.account?.id+"|"+session.mode+"|"+session.nativePermissionEpoch+"|"+session.operationToken()
        return if(restrictedTurn())base+"|stop-only" else base+"|"+replyTicket+"|"+(if(replySpeaking)"" else composer.text.toString())
    }
    private fun showAcceptance():Boolean{
        if(!foreground||submitDialog!=null||voiceApprovals.isActive()||bridge.hasPendingApproval())return false
        if(acceptanceDialog?.isShowing==true)return true
        val content=column()
        val dialog=AlertDialog.Builder(this).setTitle(HeadsetAcceptance.TITLE)
            .setView(ScrollView(this).apply{addView(content)})
            .setNegativeButton("Close",null).create()
        val instructions=label("Run device checks, test a public YouTube video with Pause and Resume, and search once in native Stremio and Netflix where available. If YouTube shows its optional sign-in invitation and it stays open, close it in YouTube. The check waits briefly for it to clear. For voice and Vision evidence, use those features after starting the run and reopen Checks. Results stay on this headset.",14f)
        val setupDetail=label("",14f,soft)
        val appInfo=action("Quest Assistant app info"){openMediaSystemSettings(MediaAccessibility.SettingsPage.APP_INFO)}
        val accessibility=action("Accessibility settings"){openMediaSystemSettings(MediaAccessibility.SettingsPage.ACCESSIBILITY)}
        val start=action("Run automatic checks"){
            if(foreground&&dialog.window?.decorView?.hasWindowFocus()==true&&!session.busy&&
                submitDialog==null&&!voiceApprovals.isActive()&&!bridge.hasPendingApproval()){
                stopReplySpeech()
                val state=MediaAccessibility.state(this)
                if(state!=MediaAccessState.CONNECTED&&session.nativeToolsAllowed&&session.installedAppsAllowed){
                    if(session.queueAcceptanceForMediaSetup()&&state!=MediaAccessState.ENABLED){
                        if(!openMediaSystemSettings(MediaAccessibility.SettingsPage.APP_INFO))
                            openMediaSystemSettings(MediaAccessibility.SettingsPage.ACCESSIBILITY)
                    }
                }else{
                    dialog.dismiss()
                    if(session.startAcceptanceChecks()&&!HeadsetAcceptance.media.running())showAcceptance()
                }
            }
        }.apply{contentDescription="Run automatic checks"}
        fun followCheck(title:String,app:MediaApp,flow:Boolean=false)=action(title){
            if(foreground&&dialog.window?.decorView?.hasWindowFocus()==true&&!session.busy&&
                session.mediaPreauthorized&&BackgroundVoiceService.enabled()&&
                submitDialog==null&&!voiceApprovals.isActive()&&!bridge.hasPendingApproval()){
                stopReplySpeech()
                if(!MediaNavigation.available())session.report("Wait for Media navigation to connect, then try again.")
                else {dialog.dismiss();ContinuousChecks.start(app,flow)}
            }
        }
        val checkHint=label("These checks use fixed requests without speech. YouTube searches twice, plays the first video, pauses, resumes and pauses again. Stremio plays Overlord S1E1, changes stream, then plays the next episode. Say Stop to cancel. "+ContinuousChecks.report,14f,soft)
        val playerHint=label("With Voice Mode off, test Wistoria S1E1, Overlord S1E1 or Night of the Living Dead (1968). Pause, resume, list audio and subtitles, scroll, then go to Home or Episodes. Leaves track choices unchanged.",14f,soft)
        fun playerCheck(title:String,alternate:Boolean,movie:Boolean=false,restore:Boolean=false,replacement:Boolean=false)=action(title){
            if(foreground&&dialog.window?.decorView?.hasWindowFocus()==true&&session.playerCheckAvailable()&&
                !session.busy&&submitDialog==null&&!voiceApprovals.isActive()&&!bridge.hasPendingApproval()){
                stopReplySpeech()
                dialog.dismiss()
                ContinuousChecks.startPlayer(alternate,movie,restore,replacement)
            }
        }
        val checkPlayer=playerCheck("Check Stremio player",false)
        val restoreHint=label("Subtitle tests use Breaking Bad S1E1 or an alternate Wistoria S1E1 stream. Only with confirmed English and unique choices, try French, Off, then restore English. If interrupted, check the original setting.",14f,soft)
        val checkAlternate=playerCheck("Check alternate subtitles",false,replacement=true)
        val checkRestore=playerCheck("Check subtitle restore",false,restore=true)
        val checkFilm=playerCheck("Check movie menus",false,true)
        val checkTracks=playerCheck("Check Overlord menus",true)
        val checkContext=action("Check title and ChatGPT pause"){
            if(foreground&&dialog.window?.decorView?.hasWindowFocus()==true&&session.checkContextAvailable()&&
                !session.busy&&submitDialog==null&&!voiceApprovals.isActive()&&!bridge.hasPendingApproval()){
                stopReplySpeech()
                dialog.dismiss()
                ContinuousChecks.startContext()
            }
        }
        val contextHint=label("With Voice Mode off, play two YouTube results, choose the second by title, send only “Freeze the video” to your existing ChatGPT plan, then check Resume, Pause and Back. Return here and use Stop to cancel.",14f,soft)
        val checkFlow=followCheck("Check YouTube while playing",MediaApp.YOUTUBE,true)
        val checkYouTube=followCheck("Check YouTube follow-ups",MediaApp.YOUTUBE)
        val checkStremio=followCheck("Check stream recovery",MediaApp.STREMIO)
        val scanDetail=label("Open Stremio screens and save an inventory of the controls Android exposes.",14f)
        val discoverStremio=action("Discover Stremio actions"){
            if(foreground&&dialog.window?.decorView?.hasWindowFocus()==true&&
                submitDialog==null&&!voiceApprovals.isActive()&&!bridge.hasPendingApproval()){
                stopReplySpeech()
                if(session.startStremioDiscovery())dialog.dismiss()
            }
        }
        val exportStremio=action("Export Stremio actions"){
            session.stremioDiscoveryReport()?.let{exportFile("stremio-actions.json",it,"application/json")}
        }
        val testEpisode=action("Test Stremio episode playback"){
            if(foreground&&dialog.window?.decorView?.hasWindowFocus()==true&&!session.busy&&
                submitDialog==null&&!voiceApprovals.isActive()&&!bridge.hasPendingApproval()){
                dialog.dismiss()
                val phrase="Play Breaking Bad season 1 episode 1 in Stremio 2D"
                MediaRules.parse(phrase)?.let{requestMedia(phrase,it,reviewFirst=true)}
            }
        }
        val exportEpisode=action("Export Stremio playback check"){
            session.stremioPlaybackReport()?.let{exportFile("stremio-playback-check.json",it,"application/json")}
        }
        val stop=action("Stop checks or discovery"){stopEverything()}.apply{contentDescription="Stop automatic checks"}
        val report=label("")
        listOf(instructions,playerHint,checkPlayer,checkTracks,checkFilm,restoreHint,checkRestore,checkAlternate,contextHint,checkContext,checkHint,checkFlow,checkYouTube,checkStremio,setupDetail,appInfo,accessibility,start,scanDetail,discoverStremio,exportStremio,testEpisode,exportEpisode,stop,report)
            .forEach{content.addView(it)}
        refreshAcceptanceDialog={
            val running=HeadsetAcceptance.media.running()||session.stremioDiscoveryRunning
            val waiting=session.waitingForAcceptanceMedia
            val state=MediaAccessibility.state(this)
            val guide=(!running&&state!=MediaAccessState.CONNECTED)
            instructions.visibility=if(running||waiting)View.GONE else View.VISIBLE
            setupDetail.visibility=if(guide)View.VISIBLE else View.GONE
            setupDetail.text=buildString{
                append(mediaSetupText(state))
                if(waiting)append(" Checks will start when you return and the service connects.")
                mediaSetupFeedback?.let{append("\n").append(it)}
            }
            appInfo.visibility=setupDetail.visibility
            accessibility.visibility=setupDetail.visibility
            start.visibility=instructions.visibility
            checkContext.visibility=if(!running&&!waiting&&session.checkContextAvailable())View.VISIBLE else View.GONE
            contextHint.visibility=checkContext.visibility
            checkPlayer.visibility=if(!running&&!waiting&&session.playerCheckAvailable())View.VISIBLE else View.GONE
            playerHint.visibility=checkPlayer.visibility
            checkPlayer.isEnabled=!session.busy&&MediaNavigation.available()
            restoreHint.visibility=checkPlayer.visibility
            checkAlternate.visibility=checkPlayer.visibility
            checkAlternate.isEnabled=checkPlayer.isEnabled
            checkRestore.visibility=checkPlayer.visibility
            checkRestore.isEnabled=checkPlayer.isEnabled
            checkFilm.visibility=checkPlayer.visibility
            checkFilm.isEnabled=checkPlayer.isEnabled
            checkTracks.visibility=checkPlayer.visibility
            checkTracks.isEnabled=checkPlayer.isEnabled
            checkContext.isEnabled=!session.busy&&MediaNavigation.available()
            for(item in listOf(checkHint,checkFlow,checkYouTube,checkStremio))item.visibility=if(!running&&!waiting&&session.mediaPreauthorized&&BackgroundVoiceService.enabled())View.VISIBLE else View.GONE
            start.text=if(guide&&session.nativeToolsAllowed&&session.installedAppsAllowed)"Set up and run checks" else "Run automatic checks"
            start.isEnabled=!session.busy
            discoverStremio.visibility=if(state==MediaAccessState.CONNECTED&&!running&&!waiting)View.VISIBLE else View.GONE
            discoverStremio.isEnabled=!session.busy
            scanDetail.visibility=discoverStremio.visibility
            exportStremio.visibility=if(session.stremioDiscoveryReport()!=null&&!running)View.VISIBLE else View.GONE
            testEpisode.visibility=discoverStremio.visibility
            testEpisode.isEnabled=!session.busy
            exportEpisode.visibility=if(session.stremioPlaybackReport()!=null&&!session.busy)View.VISIBLE else View.GONE
            stop.visibility=if(running||waiting||ContinuousChecks.active())View.VISIBLE else View.GONE
            report.text=session.acceptanceReport()
        }
        content.addView(action("Export checks"){
            stopReplySpeech()
            val version=packageManager.getPackageInfo(packageName,PackageManager.PackageInfoFlags.of(0L)).versionName
            exportFile("quest-assistant-headset-checks.txt",session.acceptanceReport()+
                "\n\nApp "+version+" · "+android.os.Build.MODEL+" · Android "+android.os.Build.VERSION.RELEASE+"\n")
        })
        acceptanceDialog=dialog
        dialog.setOnDismissListener{if(acceptanceDialog===dialog){acceptanceDialog=null;refreshAcceptanceDialog=null}}
        refreshAcceptanceDialog?.invoke()
        owned(dialog)
        dialog.window?.decorView?.viewTreeObserver?.addOnWindowFocusChangeListener{focused->
            if(focused)onMediaSetupFocusReturned()
        }
        return true
    }
    private fun updateVoiceLine(){
        if(!::voiceLine.isInitialized)return
        val text=VoiceIndicator.line(session.voiceModeActive,voiceState,voiceMeter,
            BackgroundVoiceService.enabled(),BackgroundVoiceService.panelDetail())
        voiceLine.text=text+(if(voiceDetail.isNotBlank())"\n"+voiceDetail.take(240) else "")
        refreshListeningButton()
    }
    private fun refreshListeningButton(){
        if(!::talkButton.isInitialized)return
        val active=session.voiceModeActive&&!voiceNav.needsRestart()
        val title=if(active)"Stop listening" else "Start listening"
        talkButton.text=title;talkButton.contentDescription=title
        talkButton.backgroundTintList=android.content.res.ColorStateList.valueOf(if(active)orange else blue)
    }
    private fun calibrateVoice(levels:Boolean=false){
        if(voicePractice!=null||!foreground||!hasWindowFocus()||interrupting()||voiceApprovals.isActive())return
        fun permitted()=foreground&&session.voiceModeActive&&session.microphoneAllowed&&
            !interrupting()&&!voiceApprovals.isActive()&&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED
        if(!permitted()){
            session.report("Start listening before voice setup.")
            return
        }
        voiceNav.suspendAudio()
        BackgroundVoiceService.yieldAudio()
        val stopped:(Boolean)->Unit={mute->if(mute)stopListening() else stopEverything()}
        val done:(String)->Unit={detail->voicePractice=null;voiceDetail=detail;updateVoiceLine();voiceNav.suspendAudio()}
        val practice=if(levels) VoiceLevelTest(this,{permitted()&&!session.busy},voiceNav::register,stopped,done)
            else VoicePractice(this,::permitted,voiceNav::register,stopped,done)
        voicePractice=practice
        practice.show()
    }
    private fun stopListening(){
        voicePractice?.close()
        pendingBackgroundVoice=false
        voiceApprovals.useManual()
        session.setVoiceMode(false)
        voiceNav.suspendAudio()
        voiceState="Off";voiceMeter="";voiceDetail="Microphone off. Start listening to resume."
        updateVoiceLine()
    }
    private fun toggleVoiceMode(){
        if(!foreground)return
        if(session.voiceModeActive&&!voiceNav.needsRestart()){
            stopListening();return
        }
        session.setVoiceMode(true);voiceDetail="";voiceState="Starting local Voice Mode…";updateVoiceLine()
        enableVoiceAfterPermissions()
    }
    private fun enableVoiceAfterPermissions(){
        val missing=buildList {
            if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)
                add(Manifest.permission.RECORD_AUDIO)
            if(pendingBackgroundVoice&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
                add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if(missing.isNotEmpty()){
            voicePermissionPromptOpen=true
            requestPermissions(missing.toTypedArray(),23)
        }else{
            voiceNav.enable()
            window.decorView.post{maybeStartBackgroundVoice()}
        }
    }
    override fun onRequestPermissionsResult(code:Int,permissions:Array<out String>,results:IntArray){
        super.onRequestPermissionsResult(code,permissions,results)
        if(code==23){
            voicePermissionPromptOpen=false
            if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
                pendingBackgroundVoice=false
                session.setVoiceMode(false);voiceDetail="Microphone permission denied.";updateVoiceLine()
            }else if(foreground&&session.voiceModeActive){
                voiceNav.enable()
                maybeStartBackgroundVoice()
            }
        }
    }
    private fun maybeStartBackgroundVoice(){
        if(!pendingBackgroundVoice||voicePermissionPromptOpen||!foreground||!hasWindowFocus()||isFinishing||
            checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)return
        pendingBackgroundVoice=false
        BackgroundVoiceService.enable(this)
        updateVoiceLine()
    }
    private fun submitVoicePrompt(text:String){
        if(!foreground||!session.voiceModeActive||!session.microphoneAllowed||session.busy||
            !window.decorView.hasWindowFocus()||submitDialog!=null||bridge.hasPendingApproval()||
            voiceApprovals.isActive()||replySpeaking||session.policy==null)return
        if(composer.text.toString().isNotBlank()){
            voiceDetail="An unsent draft is present. Say Assistant clear draft first."
            updateVoiceLine();return
        }
        spokenDraft=text
        composer.setText(text);composer.setSelection(composer.text.length)
        voiceState="Submitting spoken prompt…";updateVoiceLine();requestSend()
    }
    private fun stopReplySpeech(handoff:Boolean=false){
        if(handoff&&replyInPlayback!=0L)session.yieldSpokenReply(replyInPlayback)
        replyInPlayback=0L
        narration=null;readingToken=-1L
        replyTicket++;replySpeaking=false;replyWords="";speech.stop()
    }
    private fun stopEverything(){
        voicePractice?.close()
        stremioSetup.stop()
        clearVision()
        voiceApprovals.stopAll();submitDialog?.dismiss();submitDialog=null
        voiceNav.suspendAudio();speech.discardOpening();stopReplySpeech();session.cancel();localActions.cancelPending()
        session.setMotion("Stationary")
        if(::bridge.isInitialized)bridge.abortPending()
        spokenDraft?.let{if(composer.text.toString()==it)composer.setText("")};spokenDraft=null
        voiceDetail="Stopped. Voice Mode remains available.";updateVoiceLine()
    }
    private fun handleVoiceCommand(c:UiSpeech,modal:Boolean):Boolean{
        if(c.verb=="calibrate"&&!modal){calibrateVoice();return true}
        if(c.verb=="mute"){
            stopListening();return true
        }
        if(c.verb=="stop"){stopEverything();return true}
        if(modal)return false
        if(session.policy==null){session.report("Complete permissions first.");return true}
        if(c.verb in setOf("ask","dictate","draft","speak","send","clear")&&session.busy){session.report("Agent busy. Say Stop.");return true}
        when(c.verb){
            "open media"->{MediaApp.entries.firstOrNull{it.name==c.target}?.let(::requestMediaLaunch);return true}
            "local status"->{
                val battery=getSystemService(android.os.BatteryManager::class.java)
                    ?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf{it in 0..100}
                localVoiceResult(if(battery!=null)"Battery $battery percent. ${session.mode} selected."
                    else "Battery level unavailable. ${session.mode} selected.")
                return true
            }
            "playback help"->{
                localVoiceResult("For Pause and Resume, focus the supported media app with Background voice enabled.")
                return true
            }
            "speak"->{if(!session.voiceModeActive)toggleVoiceMode() else {voiceDetail="Listening. Speak your prompt naturally.";updateVoiceLine()};return true}
            "ask","dictate"->{submitVoicePrompt(c.target);return true}
            "draft"->{if(session.microphoneAllowed){composer.setText(c.target);composer.setSelection(composer.text.length)};return true}
            "send"->{requestSend();return true}
            "clear"->{composer.setText("");return true}
            "read"->{if(session.lastReply.isNotBlank())speak(session.lastReply,true);return true}
            "click"->when(VoiceUiWords.key(c.target)){
                "menu","navigation"->{if(sidebar==null)navigationDialog()else session.report("Navigation is visible.");return true}
                "settings","avatar settings"->{if(!session.busy)settings();return true}
                "permissions","session permissions"->{if(!session.busy)sessionSettings(false);return true}
                "media","media navigation","media setup"->{if(!session.busy)showMediaSetup();return true}
                "checks","acceptance checks"->{showAcceptance();return true}
                "new chat","new conversation"->{session.newConversation();return true}
                "chat","chat avatar"->{session.selectMode("Chat");localVoiceResult("Chat selected.");return true}
                "work","work avatar"->{session.selectMode("Work");localVoiceResult("Work selected.");return true}
                "account","account model"->{accounts();return true}
                "room","enter room"->{if(!session.busy)enterRoom();return true}
                "shizuku","shizuku connection","shell app control","device control","wireless adb"->{if(!session.busy)showShellControl();return true}
                "close assistant"->{if(!session.busy)finishAndRemoveTask();return true}
            }
        }
        return false
    }
    private fun speak(text:String,explicit:Boolean=false,serial:Long=0L,feed:Narration?=null){
        if(!foreground||(!explicit&&!session.speakReplies&&!session.voiceModeActive)||voiceApprovals.isActive())return
        stopReplySpeech()
        if(feed!=null){readingToken=session.operationToken();narration=feed}
        replyInPlayback=serial;replySpeaking=true;replyWords=text;voiceState=if(session.voiceModeActive)"Speaking — interrupt at any time" else "Speaking";updateVoiceLine()
        val ticket=++replyTicket
        fun done(){if(ticket==replyTicket){voiceNav.suspendAudio();replyInPlayback=0L;replySpeaking=false;replyWords="";narration=null;readingToken=-1L;render()}}
        speech.say(text,feed){ok->
            if(ticket==replyTicket){
                done()
                if(!ok&&foreground)session.report("Offline reply playback failed.")
            }
        }
    }
    private fun saveToDownloads(){
        val answer=session.lastReply
        if(answer.isBlank()){session.report("No completed reply to save.");return}
        val resolver=contentResolver
        val values=android.content.ContentValues().apply{
            put(android.provider.MediaStore.Downloads.DISPLAY_NAME,"quest-reply-"+System.currentTimeMillis()+".txt")
            put(android.provider.MediaStore.Downloads.MIME_TYPE,"text/plain")
            put(android.provider.MediaStore.Downloads.RELATIVE_PATH,android.os.Environment.DIRECTORY_DOWNLOADS)
            put(android.provider.MediaStore.Downloads.IS_PENDING,1)
        }
        var uri:android.net.Uri?=null
        try{
            val created=requireNotNull(resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,values))
            uri=created
            requireNotNull(resolver.openOutputStream(created,"w")).use{it.write(answer.toByteArray(Charsets.UTF_8))}
            val published=android.content.ContentValues().apply{put(android.provider.MediaStore.Downloads.IS_PENDING,0)}
            if(resolver.update(created,published,null,null)<=0)error("Could not publish file")
            session.report("Reply saved in Downloads.")
        }catch(_:Exception){
            uri?.let{runCatching{resolver.delete(it,null,null)}}
            session.report("Could not save directly to Downloads. The system file picker remains available.")
        }
    }
    private fun saveAnswer(){
        if(session.lastReply.isBlank()){session.report("No completed reply to save in this session.");return}
        exportFile("quest-assistant-answer.txt",session.lastReply)
    }
    private fun exportFile(title:String,text:String,mimeType:String="text/plain"){
        if(exportText!=null)return
        exportText=text
        try{startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(mimeType).putExtra(Intent.EXTRA_TITLE,title),44)}
        catch(_:Exception){exportText=null;session.report("File picker unavailable.")}
    }
    override fun onActivityResult(code:Int,result:Int,data:Intent?){
        super.onActivityResult(code,result,data)
        if(code==visionRequestCode){
            val ticket=visionTicket;visionTicket=-1L
            if(result==RESULT_CANCELED&&VisionCapture.active(ticket))
                HeadsetAcceptance.note(HeadsetAcceptance.Signal.VISION_DENIED)
            if(result!=RESULT_OK||data==null||!VisionCapture.takeConsent(ticket)){
                clearVision();session.report("Screen-sharing authorization cancelled or expired.");return
            }
            try{
                startForegroundService(Intent(this,VisionCaptureService::class.java).setAction(VisionCaptureService.ACTION_CAPTURE)
                    .putExtra(VisionCaptureService.EXTRA_TICKET,ticket).putExtra(VisionCaptureService.EXTRA_CONSENT,data))
                session.report("Capturing one local screen image. Review it using Vision.")
            }catch(_:Exception){clearVision();session.report("Horizon OS rejected the screen capture service.")}
            return
        }
        if(code!=44)return
        val text=exportText;exportText=null
        if(result==RESULT_OK&&text!=null)data?.data?.let{uri->
            try{requireNotNull(contentResolver.openOutputStream(uri,"w")).use{it.write(text.toByteArray(Charsets.UTF_8))};session.report("Saved to selected file.")}
            catch(_:Exception){session.report("File could not be saved.")}
        }
    }
}
