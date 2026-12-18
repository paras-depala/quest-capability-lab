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
        internal const val FROM_ROOM = "dev.quest.assistant.FROM_ROOM"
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
            lastSubmittedPrompt=""
            session.interruptNarration(token)
        }
    }
    private var replySpeaking=false
    private var replyWords=""
    private var echoUntil=0L
    private val requests by lazy {
        ForegroundRequests(this,localActions,shellControl,
            focused={foreground&&hasWindowFocus()},
            blocked={voicePractice!=null||submitDialog!=null||voiceApprovals.isActive()||bridge.hasPendingApproval()},
            quiet={voiceNav.suspendAudio();stopReplySpeech()},
            navigate={handleVoiceCommand(it,false)},
            prepareOpening={speech.prepareOpening(it)})
    }
    private var replyTicket=0L
    private var replyInPlayback=0L
    private lateinit var shellControl:PrivilegedAppControl
    private lateinit var home:RosiePanel
    private var bridgeStatus="Off"
    private var hadDeviceControl=false
    private var pendingPanelAction:(()->Unit)?=null
    private var visionTicket=-1L
    private var visionDialog:AlertDialog?=null
    private val visionRequestCode=71
    private var shellStatusView:TextView?=null
    private var shellDialog:AlertDialog?=null
    private var submitDialog:AlertDialog?=null
    private var enteringRoom=false
    private var voiceState="Off"
    private var voiceMeter=""
    private var voiceDetail=""
    private lateinit var messages:LinearLayout
    private var navDialog:AlertDialog?=null
    private var navList:LinearLayout?=null
    private var navSearch=""
    private var renderedMessages:List<AssistantSession.ChatMessage> = emptyList()
    private var renderedThread=""
    private var renderedNav=""
    private var lastSubmittedPrompt=""
    private lateinit var scroll:ScrollView
    private val playerSend=TypedPlayerSend()
    private var composerRevision=0L
    private lateinit var composer:EditText
    private var voicePractice:PracticeSession?=null
    private val speech by lazy { OfflineSpeech(this) }
    private var foreground=false
    private val voiceStart=VoiceStartController(this,23,{ foreground&&hasWindowFocus() },
        { voiceNav.enable() },session::report,::updateVoiceLine)
    private var observedReply=0L
    private var exportText:String?=null
    private var sessionDialog:AlertDialog?=null
    private var acceptanceDialog:AlertDialog?=null
    private var mediaSetupFeedback:String?=null
    private var refreshAcceptanceDialog:(()->Unit)?=null
    private var pendingAcceptanceResults=false
    private val watcher:()->Unit={render()}

    private val surface=Color.rgb(40,40,64)
    private val soft=Color.rgb(196,195,219)
    private val side=Color.rgb(21,21,38)
    private val accent=Color.rgb(195,182,255)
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
    private fun details(){
        val model=session.models.firstOrNull{it.id==session.selectedModel}?.title.orEmpty()
        val audio=VoiceIndicator.line(session.voiceModeActive,voiceState,voiceMeter,
            BackgroundVoiceService.enabled(),BackgroundVoiceService.panelDetail())
        val detail=listOf(session.activeTitle(),listOf(model,session.effort).filter{it.isNotBlank()}.joinToString(" · "),
            session.status,session.connectionError,audio,voiceDetail,
            "Start Rosie enables hands-free requests without a wake word. Permissions controls listening in other apps. Nearby speech can trigger actions. Rosie mutes headset media while you speak over supported players. Say Stop listening to turn off the mic.",
            "Speech recognition runs locally. Your requests and recent context can go to ChatGPT. You can turn off room, device and app control in Permissions. Force-stop can discard unsaved work.")
            .filter{it.isNotBlank()}.distinct().joinToString("\n\n")
        owned(AlertDialog.Builder(this).setTitle("Session details").setMessage(detail).setNegativeButton("Close",null).create())
    }
    private fun previewVoice(){
        if(!session.busy&&voicePractice==null&&!voiceApprovals.isActive()){
            voiceNav.suspendAudio()
            speak(RosieEnglish.PREVIEW,explicit=true)
        }
    }
    private fun endSession(){
        stopEverything()
        shellControl.disconnect()
        voiceDetail="";voiceState="Off";voiceMeter=""
        session.endRosieSession()
    }
    private fun panelMenu(tools:Boolean=false){
        val content=column()
        val dialog=AlertDialog.Builder(this).setTitle(if(tools)"Tools" else "Menu")
            .setView(ScrollView(this).apply{addView(content)}).setNegativeButton("Close",null).create()
        fun section(name:String){
            content.addView(label(name,14f,accent).apply{setPadding(dp(8),dp(14),0,dp(8))})
        }
        fun item(name:String,icon:RosieIcon,enabled:Boolean=true,action:()->Unit){
            val b=navButton(name){
                // A calibration, export or approval must start from the focused panel.
                pendingPanelAction=action
                dialog.dismiss()
                home.post{runPanelAction()}
            }
            b.isEnabled=enabled;b.alpha=if(enabled)1f else .50f
            b.backgroundTintList=null
            b.background=android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x38ffffff),shape(surface,14),null)
            b.compoundDrawablePadding=dp(12)
            b.setCompoundDrawablesWithIntrinsicBounds(RosieGlyph(icon,accent,dp(21)),null,null,null)
            content.addView(b,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(4)})
        }
        if(tools){
            val vision=when{
                VisionCapture.frame()!=null -> "Review image"
                VisionCapture.capturing() -> "Cancel capture"
                else -> "Vision"
            }
            item(vision,RosieIcon.EYE,!session.busy){openVision()}
            item("Enter room",RosieIcon.ROOM,!session.busy){enterRoom()}
            item("Hear Rosie",RosieIcon.WAVE,!session.busy){previewVoice()}
            section("Latest reply")
            item("Save reply",RosieIcon.EXPORT,session.lastReply.isNotBlank()){saveAnswer()}
            item("Save reply to Downloads",RosieIcon.EXPORT,session.lastReply.isNotBlank()){saveToDownloads()}
        }else{
            section("General")
            item("Permissions",RosieIcon.CHECK,!session.busy){sessionSettings()}
            item("Headset controls",RosieIcon.GEAR,!session.busy){headsetMenu()}
            item("Session details",RosieIcon.CHAT){details()}
            if(session.roomAllowed||session.shellToolsAllowed||session.voiceModeActive||session.customAccess)
                item("End session",RosieIcon.STOP){endSession()}
            section("Voice")
            item("Spoken replies · "+session.speechMode.label,RosieIcon.WAVE){speechSettings()}
            item("Voice setup",RosieIcon.MIC,!session.busy){calibrateVoice()}
            item("Mic test",RosieIcon.WAVE,!session.busy){calibrateVoice(levels=true)}
            section("Avatar and room")
            item("Avatar settings",RosieIcon.GEAR,!session.busy){settings()}
            item("Enter room",RosieIcon.ROOM,!session.busy){enterRoom()}
            section("Media")
            item("Media navigation",RosieIcon.PLAY,!session.busy){showMediaSetup()}
            item("Stremio add-ons",RosieIcon.VIDEO,!session.busy){stremioSetup.open()}
            section("Account and model")
            item("Account and model",RosieIcon.ACCOUNT){accounts()}
            item("Performance and battery",RosieIcon.GEAR){performance()}
            item("Developer tools",RosieIcon.WORK){developerTools()}
        }
        owned(dialog)
    }

    private fun speechSettings(){
        val content=column()
        val d=AlertDialog.Builder(this).setTitle("Spoken replies")
            .setView(ScrollView(this).apply{addView(content)}).setNegativeButton("Close",null).create()
        SpeechMode.entries.forEach{mode->
            content.addView(action(mode.label+if(mode==session.speechMode)"  ✓" else ""){
                d.dismiss();session.setSpeechMode(mode)
            })
            content.addView(label(mode.description,14f,soft))
        }
        content.addView(label("Use the reply button beside the mic to switch modes. Permissions controls when Rosie may speak automatically.",14f,soft))
        owned(d)
    }

    private fun developerTools(){
        val content=column()
        val d=AlertDialog.Builder(this).setTitle("Developer tools")
            .setView(ScrollView(this).apply{addView(content)}).setNegativeButton("Close",null).create()
        fun entry(text:String,open:()->Unit){content.addView(action(text){
            pendingPanelAction=open;d.dismiss();home.post{runPanelAction()}
        })}
        entry("Quest bridge · "+bridgeStatus){bridge.showSetup()}
        entry(HeadsetAcceptance.TITLE){showAcceptance()}
        entry("Session details"){details()}
        owned(d)
    }

    private fun performance(){
        val manager=getSystemService(android.os.BatteryManager::class.java)
        val level=manager.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val content=column()
        val d=AlertDialog.Builder(this).setTitle("Performance and battery")
            .setView(ScrollView(this).apply{addView(content)}).setNegativeButton("Close",null).create()
        content.addView(label(if(level in 0..100)"Battery · $level%" else "Battery level unavailable",18f,accent))
        content.addView(label("Microphone · "+if(session.voiceModeActive)"listening enabled" else "paused"))
        content.addView(label("Listening in other apps · "+if(BackgroundVoiceService.enabled())"enabled" else "inactive"))
        content.addView(label("Replies · "+session.speechMode.label))
        content.addView(label("Pause listening when you only need text. Silent replies turn off automatic speech. You can still ask Rosie to read the last response.",14f,soft))
        content.addView(action("Spoken replies"){d.dismiss();speechSettings()})
        content.addView(action("Permissions"){d.dismiss();sessionSettings()})
        owned(d)
    }
    private fun runPanelAction(){
        if(!foreground||isFinishing||!hasWindowFocus())return
        val task=pendingPanelAction ?: return
        pendingPanelAction=null
        task()
    }
    private fun buildNavigation():LinearLayout{
        val layout=column().apply{setBackgroundColor(side);setPadding(dp(10),dp(10),dp(10),dp(10))}
        layout.addView(navButton("+  New chat"){session.newConversation();navDialog?.dismiss()})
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
        if(navDialog?.isShowing==true)return
        val panel=buildNavigation()
        val d=AlertDialog.Builder(this).setTitle("Chat history").setView(ScrollView(this).apply{addView(panel)})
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
            if(item.id==session.activeThreadId())b.backgroundTintList=android.content.res.ColorStateList.valueOf(Color.rgb(71,62,120))
            list.addView(b)
        }
        list.addView(label("Long press a local chat to rename or delete.",11f,soft))
    }
    private var historyLimit=80
    private var earlierButton:Button?=null
    private fun renderMessages(expanding:Boolean=false){
        val thread=session.activeThreadId()
        if(thread!=renderedThread)historyLimit=80
        val data=session.messages(historyLimit)
        val more=session.messageCount()>data.size
        val oldHeight=messages.height
        val oldY=scroll.scrollY
        if(data==renderedMessages&&thread==renderedThread&&messages.childCount>0)return
        val offset=if(more)1 else 0
        val previous=renderedMessages
        val sameThread=thread==renderedThread
        renderedMessages=data;renderedThread=thread
        // Reuse the unchanged bubbles when a prompt and streaming reply are
        // appended. Never carry views across threads or reuse empty-state labels.
        var shared=0
        if(sameThread&&previous.isNotEmpty()&&data.isNotEmpty()&&messages.childCount==previous.size+offset&&more==(earlierButton!=null)){
            val limit=minOf(previous.size,data.size)
            while(shared<limit&&previous[shared]==data[shared])shared++
        }
        val incremental=shared==data.lastIndex&&data.size==previous.size&&sameThread
        if(shared==0){
            messages.removeAllViews()
            earlierButton=null
            if(more){
                earlierButton=action("Show earlier messages"){
                    historyLimit+=80
                    renderMessages(expanding=true)
                }
                messages.addView(earlierButton)
            }
        }else if(messages.childCount>shared+offset)messages.removeViews(shared+offset,messages.childCount-shared-offset)
        if(data.isEmpty()){
            home.empty()
            scroll.post{scroll.scrollTo(0,0)}
            return
        }
        messages.gravity=Gravity.TOP
        for(index in shared until data.size){
            val message=data[index]
            val user=message.role=="user"
            val container=LinearLayout(this).apply{
                orientation=LinearLayout.VERTICAL
                gravity=if(user)Gravity.END else Gravity.START
                setPadding(dp(8),dp(8),dp(8),dp(8))
            }
            val speaker=if(!user&&message.name=="Chat")"Rosie" else message.name
            container.addView(label(speaker,14f,if(user)soft else accent).apply{typeface=Typeface.DEFAULT_BOLD})
            val bubble=label(message.content,17f).apply{
                setTextIsSelectable(true)
                setPadding(dp(14),dp(10),dp(14),dp(10))
                setLineSpacing(dp(3).toFloat(),1f)
                if(user)background=shape(Color.rgb(60,54,101),20)
            }
            val bubbleWidth=if(user)ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
            container.addView(bubble,LinearLayout.LayoutParams(bubbleWidth,-2))
            messages.addView(container,LinearLayout.LayoutParams(-1,-2))
        }
        if(expanding)scroll.post{scroll.scrollTo(0,(oldY+messages.height-oldHeight).coerceAtLeast(0))}
        else if(!sameThread||!incremental||scroll.scrollY+scroll.height>=messages.height-dp(120))scroll.post{scroll.fullScroll(View.FOCUS_DOWN)}
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState);session.init(this);observedReply=session.replySerial
        if(intent.action==SHOW_ACCEPTANCE_RESULTS)pendingAcceptanceResults=HeadsetAcceptance.consumeResultsDisplay()
        session.ensurePanelDefaults()
        home=RosiePanel(this)
        scroll=home.scroll;messages=home.messages;composer=home.composer
        composer.addTextChangedListener(object:android.text.TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){composerRevision++}
            override fun afterTextChanged(s:android.text.Editable?){}
        })
        voiceNav=VoiceNavigation(this,{session.voiceModeActive&&session.microphoneAllowed},{false},
            {voicePractice!=null||(::voiceApprovals.isInitialized&&voiceApprovals.isActive())},
            {message->voiceDetail=message;updateVoiceLine()},::handleVoiceCommand,
            conversation=::submitVoicePrompt,canConverse={session.policy!=null},
            media={text,request,review->requests.submit(text,true,request,review)},
            busy={session.busy&&!streamingStory()},contextKey={voiceContextKey()},
            state={message->
                if(message=="Hearing speech…")voiceDetail=""
                voiceState=message;voiceMeter="";updateVoiceLine()
            },
            audioLevel={rms,threshold->voiceMeter=" · mic "+rms+" / threshold "+threshold;updateVoiceLine()},
            interruptOnly={restrictedTurn()},playback={replySpeaking},
            spokenText={if(replySpeaking||android.os.SystemClock.elapsedRealtime()<echoUntil)replyWords else ""},holdReply={speech.hold(it)},cutReply={interruptReply()})
        voiceApprovals=VoiceApprovals(this,{foreground},{session.voiceModeActive&&session.voiceApprovalAllowed&&session.microphoneAllowed},{false},
            {voiceNav.suspendAudio();stopReplySpeech()},{message->voiceDetail=message;updateVoiceLine()},
            {message->voiceState=message;voiceMeter="";updateVoiceLine()},
            {voiceNav.register(it)},{stopEverything()})
        shellControl=PrivilegedAppControl { foreground&&session.shellToolsAllowed&&session.closeAppsAllowed }
        headsetActions=HeadsetActions(this){voiceNav.register(it)}
        localActions=LocalActionController(this,headsetActions,voiceApprovals,shellControl)
        bridge=QuestBridge(this,{status->bridgeStatus=status},headsetActions,voiceApprovals,
            {!session.busy&&submitDialog==null&&sessionDialog?.isShowing!=true&&!replySpeaking},{voiceNav.register(it)})
        home.history.setOnClickListener{navigationDialog()}
        home.menu.setOnClickListener{panelMenu()}
        home.tools.setOnClickListener{panelMenu(tools=true)}
        home.backToRoom.visibility=View.GONE
        receiveRoomRequest(intent)
        home.backToRoom.setOnClickListener{enterRoom()}
        home.newChat.setOnClickListener{session.newConversation()}
        home.chat.setOnClickListener{session.selectMode("Chat")}
        home.work.setOnClickListener{session.selectMode("Work")}
        home.talk.setOnClickListener{toggleVoiceMode()}
        home.send.setOnClickListener{requestSend()}
        home.stop.setOnClickListener{stopEverything()}
        home.replies.setOnClickListener{session.setSpeechMode(session.speechMode.next())}
        home.account.setOnClickListener{accounts()}
        home.caption.setOnClickListener{details()}
        home.status.setOnClickListener{details()}
        setContentView(home)
        render()
    }
    private fun refreshShellStatus(){
        if(!::shellControl.isInitialized)return
        shellStatusView?.text=shellControl.status()+
            if(!session.shellToolsAllowed)"\nSession device-control permission is OFF." else
                if(session.allActionsPreauthorized)"\nForce-stop pre-authorized for this session." else "\nIndividual force-stop approval required."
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
                failure("Android Settings App Info is not exposed on this firmware.")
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
        if(!session.shellToolsAllowed){shellDialog?.dismiss();sessionSettings();return}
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
        content.addView(label("Automatic local port discovery and connection without another app. Open the Android pairing-code dialog and enter its six digits; manual ports remain available if discovery fails. Pairing lasts for this session. Closing YouTube or Stremio can end the whole player and discard unsaved activity.",13f,soft))
        content.addView(action("Disconnect wireless ADB"){LocalWirelessAdb.disconnect();session.report("Wireless authorization forgotten. Remove the paired device in Android Settings to revoke its OS-side key.");refreshShellStatus()})
        content.addView(label("Try “Set brightness to 40 percent” or “Make Stremio 50% bigger”. Rosie checks the result. Volume and status work without this connection. Force-stop can discard unsaved work.",13f,soft))
        content.addView(action("Open Android Settings App Info"){openAndroidSettingsAppInfo()})
        content.addView(label("If Developer Options says Please enable Developer, open Settings App Info, choose Open, then look for About Headset and Build number. Android's Developer Options must be enabled by you. This does not change settings or request root.",13f,soft))
        content.addView(action("Open Android Developer Options"){openAndroidDeveloperOptions()})
        content.addView(label("If Wireless Debugging is missing from Quest settings, try this shortcut. It opens Android's own settings, if exposed by Horizon OS. You must enable and pair debugging yourself.",13f,soft))
        val d=AlertDialog.Builder(this).setTitle("Device control").setView(ScrollView(this).apply{addView(content)})
            .setNegativeButton("Close",null).create()
        content.addView(action("Permissions"){d.dismiss();sessionSettings()})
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
        session.ensurePanelDefaults()
        voiceStart.sync()
        refreshShellStatus()
        onMediaSetupFocusReturned()
        runRoomRequest()
    }
    override fun onPause(){
        playerSend.cancel()
        discardRoomRequest()
        voicePractice?.close()
        visionDialog?.dismiss()
        pendingPanelAction=null
        foreground=false;speech.discardOpening();if(::voiceNav.isInitialized)voiceNav.pause();if(::voiceApprovals.isInitialized)voiceApprovals.stopAll();submitDialog?.dismiss();submitDialog=null;if(::localActions.isInitialized)localActions.onPause();if(::shellControl.isInitialized)shellControl.onPause();session.unsubscribe(watcher);stopReplySpeech();super.onPause()
    }
    override fun onDestroy(){
        voiceStart.destroy()
        clearVision()
        if(::voiceNav.isInitialized)voiceNav.destroy();if(::voiceApprovals.isInitialized)voiceApprovals.destroy();if(::localActions.isInitialized)localActions.onPause();if(::shellControl.isInitialized)shellControl.destroy();if(::headsetActions.isInitialized)headsetActions.dismissMessage();if(::bridge.isInitialized)bridge.onDestroy();session.unsubscribe(watcher);speech.shutdown()
        if(isFinishing&&!enteringRoom&&home.backToRoom.visibility!=View.VISIBLE&&
            !BackgroundVoiceService.panelRemoved())session.endOperationalSession()
        QuestRouteCheck.stop()
        super.onDestroy()
    }
    override fun onWindowFocusChanged(hasFocus:Boolean){
        super.onWindowFocusChanged(hasFocus)
        if(!hasFocus)playerSend.cancel()
        if(hasFocus)QuestRouteCheck.stop()
        if(hasFocus&&::voiceNav.isInitialized){
            voiceNav.focusChanged()
            runPanelAction()
            voiceStart.sync()
            onMediaSetupFocusReturned()
            maybeShowAcceptanceResults()
            runRoomRequest()
        }
        if(!hasFocus&&::voiceNav.isInitialized){
            discardRoomRequest()
            if(!VoiceNavigation.panelInFront())stopReplySpeech()
            voiceNav.focusChanged()
        }
    }
    override fun onNewIntent(intent:Intent){
        super.onNewIntent(intent)
        receiveRoomRequest(intent)
        runRoomRequest()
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
        if(!::home.isInitialized)return
        if(!session.shellToolsAllowed&&hadDeviceControl)shellControl.disconnect()
        if(!session.shouldSpeakReplies&&replySpeaking&&replyInPlayback!=0L)stopReplySpeech()
        hadDeviceControl=session.shellToolsAllowed
        refreshShellStatus()
        home.showMode(session.mode)
        if(home.replies.tag!=session.speechMode){
            home.replies.tag=session.speechMode
            home.replies.text=session.speechMode.label
            home.replies.contentDescription="Spoken replies · "+session.speechMode.label
            home.replies.tooltipText=session.speechMode.description
        }
        home.mediaReady(session.mediaPreauthorized)
        home.account.visibility=if(!session.canChat()&&!session.busy)View.VISIBLE else View.GONE
        home.account.text=if(session.account==null)"Connect ChatGPT" else session.connectionStep()
        val info=when{
            session.connectionError.isNotBlank() -> session.connectionError
            session.status.startsWith("Ready. Send")||session.status.startsWith("Account restored.")||
                session.status=="Connect your ChatGPT account to begin." -> ""
            session.status.startsWith("Discovering models") -> "Connecting to ChatGPT…"
            session.status.startsWith("Native agent is reasoning") -> "Thinking…"
            else -> session.status
        }
        home.status.text=info
        home.status.visibility=if(info.isBlank())View.GONE else View.VISIBLE
        home.newChat.isEnabled=!session.busy
        composer.isEnabled=!session.busy
        home.send.isEnabled=!session.busy
        home.send.alpha=if(session.busy).45f else 1f
        updateVoiceLine()
        refreshAcceptanceDialog?.invoke()
        if(session.waitingForAcceptanceMedia&&MediaNavigation.available())window.decorView.post{onMediaSetupFocusReturned()}
        val canRead=foreground&&VoiceNavigation.panelInFront()&&
            voicePractice==null&&!voiceApprovals.isActive()&&session.shouldSpeakReplies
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
        if(session.busy||bridge.hasPendingApproval()||submitDialog!=null||voiceApprovals.isActive())return
        if(composer.text.isNotBlank()){
            session.report("Send or clear your draft before returning to the room.")
            return
        }
        if(session.policy==null){session.ensurePanelDefaults();if(session.policy==null||session.busy)return}
        try{
            enteringRoom=true
            startActivity(Intent(this,RoomActivity::class.java).apply{action=Intent.ACTION_MAIN;addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)})
            finishAndRemoveTask()
        }catch(_:Exception){RoomPanelCheck.cancel();enteringRoom=false;session.report("Could not start the immersive room.")}
    }
    private fun clearVision(){
        visionTicket=-1L;visionDialog?.dismiss();visionDialog=null
        VisionCapture.clear()
        stopService(Intent(this,VisionCaptureService::class.java))
    }
    private fun openVision(){
        if(!foreground||session.busy)return
        if(session.policy==null){session.ensurePanelDefaults();if(session.policy==null||session.busy)return}
        if(bridge.hasPendingApproval()){session.report("Resolve the pending MCP approval first.");return}
        if(VisionCapture.capturing()){
            clearVision();session.report("Screen capture cancelled.");return
        }
        if(!session.visionAllowed){session.report("Enable Vision in Permissions to review an image.");sessionSettings();return}
        val jpeg=VisionCapture.frame()
        if(jpeg!=null){reviewVision(jpeg);return}
        stopListening()
        val d=AlertDialog.Builder(this).setTitle("Capture a screen image?")
            .setMessage("Choose a screen or application in Android's screen-sharing prompt. One still image will be captured locally after a short delay. You can review or discard it before anything is sent. Avoid passwords, payment screens and private information. Protected content may be blank.")
            .setNegativeButton("Cancel",null).setPositiveButton("Choose screen"){_,_->
                if(foreground&&!session.busy&&session.visionAllowed){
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
        if(session.policy==null){session.ensurePanelDefaults();if(session.policy==null||session.busy)return null}
        if(!session.nativeToolsAllowed||!session.installedAppsAllowed){
            session.report("Check device and app access in Permissions.");sessionSettings();return null
        }
        val apps=InstalledApps(this)
        val launcher=apps.mediaLauncher(app,stremio2DOnly)
        val target=launcher.target
        if(target==null){localVoiceResult(launcher.detail);return null}
        return apps to target
    }
    private fun localVoiceResult(detail:String){
        session.report(detail)
        if(session.voiceModeActive&&session.shouldSpeakReplies)speak(detail)
    }
    private fun requestMediaLaunch(app:MediaApp,stremio2DOnly:Boolean){
        requests.launch(MediaLaunch(app,stremio2DOnly))
    }
    // Only the diagnostics button previews and confirms this fixed sample.
    private fun sampleEpisode(text:String,request:MediaRequest){
        val episode=request.episode as? EpisodeSelection.Exact ?: return
        val (apps,target)=mediaTarget(request.app,request.stremio2DOnly)?:return
        if(!session.mediaPreauthorized){session.report("Enable media actions in Permissions.");sessionSettings();return}
        if(!MediaNavigation.available()){showMediaSetup();return}
        val submit={spokenDecision:Boolean->
            voiceNav.suspendAudio();stopReplySpeech()
            lastSubmittedPrompt=text.takeIf{it==composer.text.toString().trim()}.orEmpty()
            if(!session.startMedia(text,request,target,spokenApproval=spokenDecision){apps.launch(target)})lastSubmittedPrompt=""
        }
        val summary="Play "+request.query+" "+episode.number.label+" in Stremio?"
        val epoch=session.nativePermissionEpoch
        val thread=session.activeThreadId()
        val allowed={foreground&&!session.busy&&session.mediaPreauthorized&&session.nativePermissionEpoch==epoch&&
            session.activeThreadId()==thread&&!bridge.hasPendingApproval()}
        var spokenDecision=false
        val decisionStatus=label("Use the buttons to decide.",16f).apply{
            setPadding(dp(22),dp(8),dp(22),dp(8))
        }
        val dialog=AlertDialog.Builder(this).setTitle("Run the sample episode check?").setView(decisionStatus)
            .setMessage(summary)
            .setNegativeButton("Deny",null).setPositiveButton("Approve"){_,_->
                voiceApprovals.stopFor(submitDialog)
                if(allowed())submit(spokenDecision)
            }.create()
        submitDialog=dialog
        dialog.setOnDismissListener{voiceApprovals.stopFor(dialog);if(submitDialog===dialog)submitDialog=null}
        voiceApprovals.show(dialog,summary,allowed,{dialog.dismiss()},speakFirst=true,
            markSpoken={spokenDecision=true},display={decisionStatus.text=it})
    }
    private fun headsetMenu(){
        if(!session.nativeToolsAllowed){session.report("Device tools are off in Permissions.");return}
        val content=column()
        val dialog=AlertDialog.Builder(this).setTitle("Headset controls")
            .setView(ScrollView(this).apply{addView(content)}).setNegativeButton("Close",null).create()
        fun button(title:String,command:QuestCommand)=action(title){
            pendingPanelAction={requests.device(command)}
            dialog.dismiss()
            home.post{runPanelAction()}
        }
        content.addView(label(QuestStatus.read(this,QuestCommand.Info.SUMMARY),16f))
        content.addView(label("Media volume",15f,accent))
        row(content,button("Quieter",QuestCommand.Volume(LevelChange.Adjust(null,false))),
            button("Volume",QuestCommand.Volume(LevelChange.Read)),
            button("Louder",QuestCommand.Volume(LevelChange.Adjust(null,true))))
        row(content,button("Mute sound",QuestCommand.Volume(LevelChange.Mute(true))),
            button("Unmute",QuestCommand.Volume(LevelChange.Mute(false))))
        content.addView(label("Display",15f,accent))
        row(content,button("Dimmer",QuestCommand.Brightness(LevelChange.Adjust(null,false))),
            button("Brightness",QuestCommand.Brightness(LevelChange.Read)),
            button("Brighter",QuestCommand.Brightness(LevelChange.Adjust(null,true))))
        content.addView(label("Try “Set volume to 40 percent”. Brightness changes need a Device control connection.",14f,soft))
        content.addView(label("Shortcuts",15f,accent))
        row(content,button("Wi-Fi",QuestCommand.Open.WIFI),button("Bluetooth",QuestCommand.Open.BLUETOOTH),
            button("Quest settings",QuestCommand.Open.SETTINGS))
        row(content,button("Display",QuestCommand.Open.DISPLAY),button("Files",QuestCommand.Open.FILES),
            button("Downloads",QuestCommand.Open.DOWNLOADS))
        owned(dialog)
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
        if(session.policy==null){session.ensurePanelDefaults();if(session.policy==null||session.busy)return}
        if(text==RoomPanelCheck.REQUEST){
            if(foreground&&!voiceApprovals.isActive()&&RoomPanelCheck.arm(this)){
                composer.setText("")
                enterRoom()
            }else session.report("Room check needs an idle session with stationary avatars.")
            return
        }
        if(text==QuestRouteCheck.REQUEST){
            if(foreground&&hasWindowFocus()&&!session.voiceModeActive){
                composer.setText("")
                QuestRouteCheck.start(this){
                    !bridge.hasPendingApproval()&&submitDialog==null&&!voiceApprovals.isActive()
                }
            }
            return
        }
        if(playerSend.defer(composer,{
            listOf(voiceContextKey(),composerRevision,replyTicket,session.replySerial).joinToString("|")
        }){if(foreground&&hasWindowFocus())requestSend()})return
        when(requests.submit(text,false)){
            ForegroundRequests.Result.HANDLED -> {
                if(composer.text.toString().trim()==text)composer.setText("")
                lastSubmittedPrompt=""
            }
            ForegroundRequests.Result.PENDING -> {
                if(session.busy)lastSubmittedPrompt=text
                else if(composer.text.toString().trim()==text)composer.setText("")
            }
            ForegroundRequests.Result.DECLINED -> lastSubmittedPrompt=""
        }
    }
    private fun accounts(){
        val content=column()
        val p=session.account
        content.addView(label(p?.label ?: "No connected ChatGPT account",18f))
        content.addView(label("Connection: "+session.connectionStep(),16f))
        content.addView(label(session.status,14f,soft))
        if(session.connectionError.isNotBlank())content.addView(label(session.connectionError,14f,Color.rgb(255,176,150)))
        content.addView(label("1. Connect and grant plan access in the browser. 2. Check app credit settings and confirm in Permissions. 3. Models load automatically; pick one if desired. Return to the composer and press Send."))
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
        if(!session.busy)add("Permissions · included usage"){sessionSettings(usageFirst=true)}
        add("Open ChatGPT ↗"){official()}
        add("GPTs ↗"){openBrowser(Uri.parse("https://chatgpt.com/gpts"))}
        add("Images ↗"){openBrowser(Uri.parse("https://chatgpt.com/images"))}
        add("Codex ↗"){openBrowser(Uri.parse("https://chatgpt.com/codex"))}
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
        content.addView(label("Movement (room geometry required for Follow or Patrol)"))
        val moves=listOf("Stationary","Follow","Patrol")
        val motion=Spinner(this).apply{contentDescription="Movement";adapter=ArrayAdapter(this@PanelActivity,android.R.layout.simple_spinner_dropdown_item,moves);setSelection(moves.indexOf(session.preferredMovement).coerceAtLeast(0))}
        content.addView(motion)
        content.addView(label("Avatar reaction"))
        val reactions=listOf("Wave","Pulse","None")
        val reaction=Spinner(this).apply{contentDescription="Reaction";adapter=ArrayAdapter(this@PanelActivity,android.R.layout.simple_spinner_dropdown_item,reactions);setSelection(reactions.indexOf(session.reaction).coerceAtLeast(0))}
        content.addView(reaction)
        content.addView(label("Reaction cooldown (milliseconds, 0–180000)"))
        val cooldown=EditText(this).apply{contentDescription="Cooldown";inputType=android.text.InputType.TYPE_CLASS_NUMBER;setText(session.cooldownMs.toString())}
        content.addView(cooldown)
        content.addView(label("Manage voice, device, app and room permissions in Permissions. Payments and subscriptions are unavailable."))
        val d=AlertDialog.Builder(this).setTitle("Settings").setView(ScrollView(this).apply{addView(content)}).setNegativeButton("Cancel",null)
            .setPositiveButton("Save",null).setNeutralButton("Permissions"){_,_->sessionSettings()}.create()
        d.setOnShowListener{d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val n=cooldown.text.toString().toLongOrNull()
            if(n==null||n !in 0L..180_000L){cooldown.error="Enter 0–180000";return@setOnClickListener}
            session.setMotion(moves[motion.selectedItemPosition]);session.setReaction(reactions[reaction.selectedItemPosition],n);d.dismiss()
        }}
        owned(d)
    }
    private fun sessionSettings(usageFirst:Boolean=false){
        if(sessionDialog?.isShowing==true)return
        if(session.busy){session.report("Finish the current request before changing permissions.");return}
        val content=column()
        val access=session.accessPreferences
        val owner=session.account?.id
        val epoch=session.nativePermissionEpoch
        val sheet=ScrollView(this).apply{addView(content)}
        val d=AlertDialog.Builder(this).setTitle("Permissions").setView(sheet)
            .setPositiveButton("Apply",null).setNegativeButton("Cancel",null).create()
        val routine=mutableListOf<CheckBox>()
        val refresh=mutableListOf<()->Unit>()
        fun section(title:String)=label(title,18f,accent).apply{
            setPadding(dp(6),dp(18),dp(6),dp(4));content.addView(this)
        }
        fun note(value:String){content.addView(label(value,13f,soft))}
        fun check(title:String,selected:Boolean,name:String,ordinary:Boolean=true,
                  status:()->String={"Enabled"})=CheckBox(this).apply{
            contentDescription=name;isChecked=selected;content.addView(this)
            if(ordinary)routine.add(this)
            refresh.add {
                val state=when{
                    !isEnabled->"Unavailable"
                    !isChecked->"Off"
                    else->status()
                }
                text="$title  ·  $state"
            }
        }
        val microphone=voiceStart.granted()
        val notifications=checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED
        val scene=checkSelfPermission("com.oculus.permission.USE_SCENE")==PackageManager.PERMISSION_GRANTED
        val connected=MediaNavigation.available()
        val wireless=LocalWirelessAdb.ready(epoch)
        val all=action("Enable all routine permissions"){}
        val reset=action("Restore defaults"){}
        row(content,all,reset)
        note("Apply saves your choices. Android prompts, pairing and account confirmation stay separate.")
        section("Voice")
        val voice=check("Microphone",access.voice,"Voice Mode"){
            if(!microphone)"Needs Android permission" else if(session.voiceModeActive)"Active" else "Ready on Start Rosie"
        }
        val background=check("Listen in other apps",access.background,"Background voice"){
            if(!microphone)"Needs microphone" else if(BackgroundVoiceService.enabled())"Active" else "Ready on Start Rosie"
        }
        note("Notifications are "+(if(notifications)"allowed." else "off in Android.")+" Nearby speech can trigger commands without a wake word. Say Stop listening to pause.")
        val reply=check("Speak replies with the mic on",access.voiceReplies,"Spoken replies")
        val speak=check("Speak replies with the mic off",access.speak,"Read replies aloud")
        val approvals=check("Spoken approvals",access.voiceApproval,"Spoken approvals"){
            if(session.speechMode==SpeechMode.SILENT)"Paused in Silent" else "Enabled"
        }
        note("Reply mode · "+session.speechMode.label+". "+session.speechMode.description)
        val appInfo=action("Android microphone and notification settings"){}
        content.addView(appInfo)

        section("Apps and media")
        val native=check("Device tools, status and volume",access.nativeTools,"Native tools")
        val apps=check("Find and open apps",access.appTools,"Installed apps")
        val closeApps=check("Close apps",access.closeApps,"Close apps"){
            if(!connected&&!wireless)"Needs setup" else "Enabled"
        }
        val media=check("Navigate media and control playback",access.media,"Media actions"){
            if(connected)"Connected" else "Needs accessibility"
        }
        val ads=check("Skip YouTube ads automatically",access.skipAds,"Auto skip ads"){
            if(connected)"Enabled" else "Needs accessibility"
        }
        note("Only a visible, actionable Skip control is used. You can still say Skip ad with automatic skipping off.")
        val mediaSetup=action("Media accessibility settings"){}
        content.addView(mediaSetup)

        section("Advanced device control")
        val shell=check("Brightness, resizing and task control",access.shellTools,"Shell tools"){
            if(wireless)"Connected" else "Needs Wireless ADB"
        }
        val close=check("Allow force-stop without asking this session",session.allActionsPreauthorized,"Allow force-stop",false)
        note("Force-stop can discard unsaved work. Closing a hidden window may require pairing. System and remote requests keep their own approval steps.")
        val device=action("Device control and wireless pairing"){}
        content.addView(device)

        section("Avatar and room")
        val room=check("Room geometry",access.room,"Room access"){
            if(scene)"Android permission granted" else "Needs Quest permission"
        }
        val motion=check("Follow and patrol",access.motion,"Avatar movement"){
            if(scene)"Enabled" else "Needs room geometry"
        }
        note("Choose Load room geometry in Room controls to grant access and load your room.")
        val roomSetup=action("Enter room"){}
        content.addView(roomSetup)

        section("Privacy")
        val vision=check("Vision",access.vision,"Vision access"){"Ask for each capture"}
        val remember=check("Save encrypted chat history",access.remember,"Save chat history",false)
        note("Turning saving off keeps existing chats. New messages stay in memory for this session. Speech recognition runs locally. Prompts, relevant app names and recent context can go to ChatGPT.")

        val usage=section("Account and payments")
        val credit=check("I have disabled paid-credit use for this app",session.creditsVerified,"Confirm paid credits disabled",false){"Confirmed"}
        credit.isEnabled=session.account?.enabled==true
        note((session.account?.label?:"Connect an account first")+". Disable paid credits in ChatGPT Settings → Usage → App limits before confirming. Rosie cannot verify this setting. Uncheck before changing limits. Payments, purchases and subscriptions are unavailable.")
        content.addView(action("Manage plan usage and credits"){openBrowser(Uri.parse("https://chatgpt.com/settings/usage"))})

        fun dependencies(){
            background.isEnabled=voice.isChecked
            reply.isEnabled=voice.isChecked
            approvals.isEnabled=voice.isChecked&&reply.isChecked
            apps.isEnabled=native.isChecked
            media.isEnabled=native.isChecked&&apps.isChecked
            closeApps.isEnabled=media.isEnabled
            ads.isEnabled=media.isEnabled&&media.isChecked
            shell.isEnabled=media.isEnabled
            close.isEnabled=shell.isEnabled&&shell.isChecked&&closeApps.isChecked
            if(!close.isEnabled)close.isChecked=false
            motion.isEnabled=room.isChecked
            refresh.forEach{it()}
        }
        (routine+listOf(remember,close,credit)).forEach{it.setOnCheckedChangeListener{_,_->dependencies()}}
        dependencies()
        all.setOnClickListener{routine.forEach{it.isChecked=true}}
        reset.setOnClickListener{
            routine.forEach{it.isChecked=true}
            remember.isChecked=RosieAccess().remember
            close.isChecked=false
        }

        fun choices()=RosieAccess(voice=voice.isChecked,background=background.isChecked,voiceReplies=reply.isChecked,
                speak=speak.isChecked,voiceApproval=approvals.isChecked,nativeTools=native.isChecked,
                appTools=apps.isChecked,media=media.isChecked,room=room.isChecked,shellTools=shell.isChecked,
                remember=remember.isChecked,skipAds=ads.isChecked,closeApps=closeApps.isChecked,
                vision=vision.isChecked,motion=motion.isChecked)
        fun applyChoices(after:(()->Unit)?=null){
            if(session.busy||owner!=session.account?.id||epoch!=session.nativePermissionEpoch){
                d.dismiss();session.report("Session changed. Reopen Permissions to review the current settings.");return
            }
            val next=choices()
            val enableBackground=session.voiceModeActive&&next.backgroundAllowed&&
                !access.background&&!BackgroundVoiceService.enabled()
            if(next!=access||close.isChecked!=session.allActionsPreauthorized){
                voiceApprovals.useManual();localActions.cancelPending("Permissions changed.")
                if(!next.voice)voiceNav.suspendAudio()
                session.saveAccess(next,close.isChecked)
                if(!session.shouldSpeakReplies)stopReplySpeech()
                if(!session.shellToolsAllowed)shellControl.disconnect()
            }
            if(credit.isEnabled&&credit.isChecked!=session.creditsVerified)session.allowIncludedUsage(credit.isChecked)
            d.dismiss()
            if(enableBackground)voiceStart.enableBackground()
            if(after!=null){pendingPanelAction=after;home.post{runPanelAction()}}
        }
        fun setup(button:Button,open:()->Unit){
            button.setOnClickListener{
                if(choices()!=access||close.isChecked!=session.allActionsPreauthorized||
                    credit.isChecked!=session.creditsVerified){
                    owned(AlertDialog.Builder(this).setTitle("Apply your permission changes first?")
                        .setNegativeButton("Keep editing",null)
                        .setPositiveButton("Apply and continue"){_,_->applyChoices(open)}.create())
                }else{
                    d.dismiss();pendingPanelAction=open;home.post{runPanelAction()}
                }
            }
        }
        setup(appInfo){openMediaSystemSettings(MediaAccessibility.SettingsPage.APP_INFO)}
        setup(mediaSetup){openMediaSystemSettings(MediaAccessibility.SettingsPage.ACCESSIBILITY)}
        setup(device){showShellControl()}
        setup(roomSetup){enterRoom()}
        d.setOnShowListener{
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{applyChoices()}
            if(usageFirst)sheet.post{sheet.scrollTo(0,usage.top)}
        }
        sessionDialog=d;owned(d)
    }
    private fun interrupting()=replySpeaking||restrictedTurn()
    private fun restrictedTurn()=session.busy&&!streamingStory()||submitDialog!=null||
        (::localActions.isInitialized&&localActions.hasPendingAction())||
        (::bridge.isInitialized&&bridge.hasPendingApproval())
    private fun voiceContextKey():String {
        if(!::composer.isInitialized)return ""
        val base=session.activeThreadId()+"|"+session.account?.id+"|"+session.mode+"|"+session.nativePermissionEpoch+"|"+session.operationToken()
        return if(restrictedTurn())base+"|stop-only" else base+"|"+replyTicket+"|"+(if(replySpeaking)0L else composerRevision)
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
                if(state!=MediaAccessState.CONNECTED&&session.mediaAllowed){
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
                MediaRules.parse(phrase)?.let{sampleEpisode(phrase,it)}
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
            start.text=if(guide&&session.mediaAllowed)"Set up and run checks" else "Run automatic checks"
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
        if(!::home.isInitialized||!::voiceApprovals.isInitialized)return
        val active=session.voiceModeActive&&!voiceNav.needsRestart()
        val bg=BackgroundVoiceService.enabled()
        val detail=VoiceIndicator.line(active,voiceState,"",bg,BackgroundVoiceService.panelDetail())
            .removePrefix("Voice Mode: ").removePrefix("Background voice: ")
            .replace("Background voice enabled","Across apps")
        // Preserve feedback about misses. Keep the live meter in Details, out of the reading area.
        val feedback=when{
            replySpeaking -> "Speaking"
            voiceDetail.isNotBlank()&&active -> voiceDetail.take(150)
            else -> detail
        }
        home.voice(active,feedback,session.backgroundAllowed,session.voiceEnabled)
        home.talk.isEnabled=active||(!session.busy&&!voiceStart.promptOpen)
        home.talk.alpha=if(home.talk.isEnabled)1f else .55f
        home.stop.visibility=if(session.busy||session.waitingForAcceptanceMedia||replySpeaking||
            voiceApprovals.isActive()||voicePractice!=null||VisionCapture.capturing())View.VISIBLE else View.GONE
    }
    private fun calibrateVoice(levels:Boolean=false){
        if(voicePractice!=null||!foreground||!hasWindowFocus()||interrupting()||voiceApprovals.isActive())return
        fun permitted()=foreground&&session.voiceModeActive&&session.microphoneAllowed&&
            !interrupting()&&!voiceApprovals.isActive()&&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED
        if(!permitted()){
            session.report("Choose Start Rosie before voice setup.")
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
        voiceStart.cancel()
        voiceApprovals.useManual()
        session.setVoiceMode(false)
        voiceNav.suspendAudio()
        voiceState="Off";voiceMeter="";voiceDetail="Microphone off. Start listening to resume."
        updateVoiceLine()
    }
    private fun toggleVoiceMode(){
        if(!foreground||!hasWindowFocus())return
        if(session.voiceModeActive&&!voiceNav.needsRestart()){
            stopListening();return
        }
        if(voiceStart.promptOpen||bridge.hasPendingApproval())return
        if(!session.voiceEnabled){sessionSettings();return}
        voiceDetail="";voiceState="Opening microphone…"
        voiceStart.start()
    }
    override fun onRequestPermissionsResult(code:Int,permissions:Array<out String>,results:IntArray){
        super.onRequestPermissionsResult(code,permissions,results)
        if(code==23)voiceStart.permissionResult()
    }
    private fun submitVoicePrompt(text:String){
        if(!foreground||!session.voiceModeActive||!session.microphoneAllowed||session.busy||
            !window.decorView.hasWindowFocus()||submitDialog!=null||bridge.hasPendingApproval()||
            voiceApprovals.isActive()||replySpeaking||session.policy==null)return
        if(composer.text.toString().isNotBlank()&&PlayerWindowRequest.parse(text)==null&&YouTubeBrowse.standalone(text)==null){
            voiceDetail="An unsent draft is present. Say Assistant clear draft first."
            updateVoiceLine();return
        }
        // Speech and the typed editor are independent. A failed voice turn can
        // never become a draft or activate a typed-only diagnostic command.
        voiceState="Submitting spoken prompt…";updateVoiceLine()
        requests.submit(text,true)
    }
    private fun stopReplySpeech(){
        replyInPlayback=0L
        narration=null;readingToken=-1L
        if(replySpeaking)echoUntil=android.os.SystemClock.elapsedRealtime()+1800L
        replyTicket++;replySpeaking=false;speech.stop()
    }
    private fun stopEverything(){
        voiceStart.cancel()
        voicePractice?.close()
        stremioSetup.stop()
        clearVision()
        voiceApprovals.stopAll();submitDialog?.dismiss();submitDialog=null
        voiceNav.suspendAudio();speech.discardOpening();stopReplySpeech();session.cancel();localActions.cancelPending()
        session.setMotion("Stationary")
        if(::bridge.isInitialized)bridge.abortPending()
        voiceDetail="Stopped. Voice Mode remains available.";updateVoiceLine()
    }
    private var roomRequest:String?=null
    private fun discardRoomRequest(){
        roomRequest?.let{RoomPanelHandoff.cancel(it)}
        roomRequest=null
    }
    private fun receiveRoomRequest(intent:Intent){
        val id=RoomPanelHandoff.claim(intent)?:return
        home.backToRoom.visibility=View.VISIBLE
        roomRequest=id
        if(roomRequestBlocked())discardRoomRequest()
    }
    private fun roomRequestBlocked()=isFinishing||isDestroyed||session.policy==null||session.busy||
        restrictedTurn()||voiceApprovals.isActive()||voicePractice!=null||voiceStart.promptOpen||
        voiceNav.hasDialog()||replySpeaking||pendingPanelAction!=null||pendingAcceptanceResults||
        visionTicket>=0||VisionCapture.capturing()||visionDialog?.isShowing==true||exportText!=null
    private fun runRoomRequest(){
        val id=roomRequest?:return
        if(roomRequestBlocked()){discardRoomRequest();return}
        if(!foreground||!hasWindowFocus())return
        roomRequest=null
        RoomPanelHandoff.take(id)?.let(::openPanelRoute)
    }
    private fun openPanelRoute(route:PanelRoute){
        when(route){
            PanelRoute.HOME->Unit
            PanelRoute.MENU->panelMenu()
            PanelRoute.TOOLS->panelMenu(tools=true)
            PanelRoute.HEADSET->headsetMenu()
            PanelRoute.HISTORY->navigationDialog()
            PanelRoute.VISION->openVision()
            PanelRoute.MICROPHONE->calibrateVoice(levels=true)
            PanelRoute.VOICE->calibrateVoice()
            PanelRoute.PREVIEW->previewVoice()
            PanelRoute.DETAILS->details()
            PanelRoute.BRIDGE->bridge.showSetup()
            PanelRoute.SETTINGS->settings()
            PanelRoute.PERMISSIONS->sessionSettings()
            PanelRoute.MEDIA->showMediaSetup()
            PanelRoute.CHECKS->showAcceptance()
            PanelRoute.ACCOUNT->accounts()
            PanelRoute.DEVICE->showShellControl()
            PanelRoute.SAVE->saveAnswer()
            PanelRoute.DOWNLOAD->saveToDownloads()
            PanelRoute.OFFICIAL->official()
            PanelRoute.GPTS,PanelRoute.IMAGES,PanelRoute.CODEX->
                openBrowser(Uri.parse("https://chatgpt.com/"+VoiceUiWords.key(route.label)))
        }
    }
    private fun handleVoiceCommand(c:UiSpeech,modal:Boolean):Boolean{
        if(c.verb=="mute"){
            stopListening();return true
        }
        if(c.verb=="stop"){stopEverything();return true}
        if(modal)return false
        if(session.policy==null){session.report("Open the Assistant panel first.");return true}
        PanelRoute.from(c)?.let{
            if(!foreground||!hasWindowFocus()||roomRequestBlocked())return false
            openPanelRoute(it)
            return true
        }
        if(c.verb in setOf("ask","dictate","draft","speak","send","clear")&&session.busy){session.report("Agent busy. Say Stop.");return true}
        when(c.verb){
            "open media"->{MediaApp.entries.firstOrNull{it.name==c.target}?.let{requestMediaLaunch(it,c.value=="2d")};return true}
            "local status"->{
                localVoiceResult(if(session.nativeToolsAllowed)QuestStatus.read(this,QuestCommand.Info.BATTERY)+" "+session.mode+" selected."
                    else "Device tools are off in Permissions.")
                return true
            }
            "playback help"->{
                localVoiceResult("For Pause and Resume, focus the supported media app with Background voice enabled.")
                return true
            }
            "speak"->{if(!session.voiceModeActive)toggleVoiceMode() else {voiceDetail="Listening. Speak your prompt naturally.";updateVoiceLine()};return true}
            "ask","dictate"->{submitVoicePrompt(c.target);return true}
            "draft"->{
                if(session.microphoneAllowed){
                    if(composer.text.isNotBlank())composer.append(" ")
                    composer.append(c.target)
                    composer.setSelection(composer.text.length)
                }
                return true
            }
            "send"->{requestSend();return true}
            "clear"->{composer.setText("");return true}
            "read"->{if(session.lastReply.isNotBlank())speak(session.lastReply,true);return true}
            "click"->when(VoiceUiWords.key(c.target)){
                "new chat","new conversation"->{session.newConversation();return true}
                "chat","chat avatar"->{session.selectMode("Chat");localVoiceResult("Chat selected.");return true}
                "work","work avatar"->{session.selectMode("Work");localVoiceResult("Work selected.");return true}
                "room","enter room","back to avatars","return to avatars"->{if(!session.busy)enterRoom();return true}
                "close assistant"->{if(!session.busy)finishAndRemoveTask();return true}
            }
        }
        return false
    }
    private fun speak(text:String,explicit:Boolean=false,serial:Long=0L,feed:Narration?=null){
        if(!foreground||(!explicit&&!session.shouldSpeakReplies)||voiceApprovals.isActive())return
        stopReplySpeech()
        if(feed!=null){readingToken=session.operationToken();narration=feed}
        replyInPlayback=serial;replySpeaking=true;replyWords=text;voiceState=if(session.voiceModeActive)"Speaking — interrupt at any time" else "Speaking";updateVoiceLine()
        val ticket=++replyTicket
        fun done(){if(ticket==replyTicket){voiceNav.suspendAudio();replyInPlayback=0L;replySpeaking=false;echoUntil=android.os.SystemClock.elapsedRealtime()+1800L;narration=null;readingToken=-1L;render()}}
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
