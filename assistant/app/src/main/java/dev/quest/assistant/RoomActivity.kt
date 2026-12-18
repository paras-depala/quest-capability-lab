package dev.quest.assistant

import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.widget.Button
import android.widget.TextView
import com.meta.spatial.core.Color4
import com.meta.spatial.core.Entity
import com.meta.spatial.core.Pose
import com.meta.spatial.core.SpatialFeature
import com.meta.spatial.core.SystemBase
import com.meta.spatial.core.Vector3
import com.meta.spatial.core.Quaternion
import com.meta.spatial.mruk.MRUKAnchor
import com.meta.spatial.mruk.MRUKFeature
import com.meta.spatial.mruk.MRUKLoadDeviceResult
import com.meta.spatial.mruk.SurfaceType
import com.meta.spatial.mruk.getLabelsAsList
import com.meta.spatial.runtime.HitInfo
import com.meta.spatial.runtime.InputListener
import com.meta.spatial.runtime.LayerConfig
import com.meta.spatial.runtime.ReferenceSpace
import com.meta.spatial.runtime.SceneObject
import com.meta.spatial.runtime.SessionState
import com.meta.spatial.toolkit.*
import com.meta.spatial.vr.LocomotionSystem
import com.meta.spatial.vr.VRFeature
import kotlin.math.sin

/** Real native MR room, based on the validated Capability Lab renderer. */
class RoomActivity : AppSystemActivity() {
    internal companion object {
        private var resumedRoom=java.lang.ref.WeakReference<RoomActivity>(null)

        // A background probe can run while the focused Room owns the mic.
        // Apply the same narrow mixer exemption as that Room, never globally.
        fun focusedMixerOnly() = resumedRoom.get()?.sceneMixerOnly() == true

        // Spatial SDK panels live on a separate display. Read the attached
        // control tree's own ID, since accessibility can rebind mid-session.
        fun livePanel():YouTubeWindowAccess.RoomPanel? {
            if(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper())return null
            val room=resumedRoom.get()?.takeIf{it.inputReady()&&!it.isFinishing&&!it.isDestroyed}?:return null
            val view=room.controls?.takeIf{it.isAttachedToWindow&&it.isShown}?:return null
            val display=view.display?.takeIf{it.isValid&&it.displayId>0}?:return null
            val window=view.createAccessibilityNodeInfo().windowId
            return YouTubeWindowAccess.RoomPanel(display.displayId,window)
        }
    }
    private lateinit var mruk: MRUKFeature
    private lateinit var roomAudio: RoomAudio
    override fun audioPauseMode() = com.meta.spatial.runtime.AudioPauseMode.MANUAL

    internal fun sceneMixerOnly() = roomAudio.matches(inputReady())
    internal fun mediaPlaying() = ContinuousVoice.playing(this) && !sceneMixerOnly()

    private lateinit var avatars: AvatarSystem
    private val session=AssistantSession
    internal lateinit var voice:RoomVoice
        private set
    private var listenButton:Button?=null
    private var repliesButton:Button?=null
    private var controls:android.view.View?=null
    private var statusView:TextView?=null
    private var roomPanel:Entity?=null
    private var requestedLoad=false
    private val scenePermission="com.oculus.permission.USE_SCENE"
    @Volatile private var sceneReady=false
    @Volatile private var active=false
    @Volatile private var roomLoaded=false
    @Volatile private var roomDescription="Room not loaded"
    @Volatile private var movementRoom:String?=null
    private val selection=RoomSelection()
    @Volatile private var xrFocus=false
    private var conversation:RoomConversation?=null
    private fun syncVoice(){
        if(::voice.isInitialized){voice.sync();refreshListeningButton();updateStatus()}
    }

    override fun registerFeatures():List<SpatialFeature>{
        mruk=MRUKFeature(this,systemManager)
        return listOf(VRFeature(this),mruk)
    }
    override fun onCreate(savedInstanceState:Bundle?){
        // Take the comparison sample before the SDK initializes its OpenSL player.
        roomAudio = RoomAudio(applicationContext)
        super.onCreate(savedInstanceState)
        runCatching { scene.setAudioEnabled(false) }
        session.init(this)
        session.ensurePanelDefaults()
        voice=RoomVoice(this,{controls},::inputReady,selection::ticket,::roomVoice,
            {conversation?.showControls(false)},{refreshListeningButton();updateStatus()})
        scene.enablePassthrough(true)
        systemManager.findSystem<LocomotionSystem>().enableLocomotion(false)
        avatars=AvatarSystem(this)
        systemManager.registerSystem(avatars)
    }
    override fun onSceneReady(){
        super.onSceneReady()
        // No spatial audio sources in this room. Android AudioTrack owns Rosie.
        val disabled = runCatching { scene.setAudioEnabled(false) }
            .onSuccess { android.util.Log.i("QuestRoom","scene_audio_disabled") }
            .onFailure { android.util.Log.w("QuestRoom","scene_audio_unchanged") }.isSuccess
        roomAudio.ready(disabled)
        scene.setReferenceSpace(ReferenceSpace.LOCAL_FLOOR)
        scene.setLightingEnvironment(ambientColor=Vector3(.5f),sunColor=Vector3(2f),sunDirection=-Vector3(1f,3f,-2f),environmentIntensity=.3f)
        scene.enablePassthrough(true)
        sceneReady=true
        selection.focus(inputReady())
        roomPanel=Entity.createPanelEntity(2,R.layout.room_controls,Transform(),Visible(false))
        runOnUiThread{syncVoice();scheduleCheck()}
    }
    override fun onSessionStateChanged(state:SessionState){
        super.onSessionStateChanged(state)
        xrFocus=state==SessionState.FOCUSED
        android.util.Log.i("QuestRoom","xr_focus="+xrFocus)
        selection.focus(inputReady())
        runOnUiThread{syncVoice();scheduleCheck()}
    }
    override fun onResume(){
        super.onResume()
        active=true
        resumedRoom=java.lang.ref.WeakReference(this)
        selection.focus(inputReady())
        voice.attach()
        scheduleCheck()
    }
    private fun detach(){
        if(resumedRoom.get()===this)resumedRoom.clear()
        RoomPanelCheck.cancel()
        selection.focus(false)
        if(::voice.isInitialized)voice.detach()
    }
    override fun onPause(){active=false;detach();super.onPause()}
    override fun onDestroy(){active=false;detach();if(::voice.isInitialized)voice.destroy();super.onDestroy()}
    override fun onSpatialShutdown(){
        sceneReady=false;xrFocus=false;roomLoaded=false;detach()
        conversation=null;controls=null;statusView=null;listenButton=null;repliesButton=null
        super.onSpatialShutdown()
    }
    internal fun ready()=sceneReady&&active
    internal fun inputReady()=ready()&&xrFocus
    private fun scheduleCheck(){
        if(!RoomPanelCheck.pending()||!inputReady())return
        val view=controls?:return
        view.postDelayed({
            if(view===controls&&inputReady())RoomPanelCheck.run(view,::inputReady)
        },600L)
    }
    internal fun choose(name:String){
        val ticket=selection.ticket()?:return
        runOnUiThread{
            if(!inputReady()||!selection.choose(ticket,name,SystemClock.elapsedRealtime(),session.cooldownMs))return@runOnUiThread
            conversation?.showControls(false)
            session.selectMode(name)
            android.util.Log.i("QuestRoom","selection="+name)
        }
    }
    internal fun positionPanel(pose:Pose){
        roomPanel?.setComponent(Transform(pose));roomPanel?.setComponent(Visible(true))
    }
    private fun updateStatus(){
        runOnUiThread{
            if(!session.roomAllowed&&roomLoaded){roomLoaded=false;movementRoom=null;runCatching{mruk.clearRooms()};roomDescription="Room access disabled"}
            conversation?.render(voice.feedback())
            repliesButton?.apply {
                val label="Replies · "+session.speechMode.label
                if(text!=label)text=label
            }
            val status="Selected: "+session.mode+"\nMotion: "+session.movement+
                (if(session.movement!="Stationary"&&(!roomLoaded||!session.roomAllowed))" (waiting for room permission/data)" else "")+
                "\n"+roomDescription+"\n"+(if(session.account?.enabled==true)"ChatGPT account connected" else "Open assistant to connect ChatGPT")
            if(statusView?.text!=status)statusView?.text=status
        }
    }
    private fun requestRoom(){
        if(requestedLoad)return
        if(!session.roomAllowed){roomDescription="Enable room access in Permissions first.";updateStatus();return}
        if(checkSelfPermission(scenePermission)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(scenePermission),31)
        else loadRealRoom()
    }
    private fun loadRealRoom(){
        if(requestedLoad||!session.roomAllowed||checkSelfPermission(scenePermission)!=PackageManager.PERMISSION_GRANTED)return
        requestedLoad=true;roomLoaded=false;roomDescription="Loading real room data…";updateStatus()
        mruk.loadSceneFromDevice().whenComplete{result,error->
            requestedLoad=false
            if(!session.roomAllowed){roomLoaded=false;roomDescription="Room permission disabled"}
            else if(error!=null||result!=MRUKLoadDeviceResult.SUCCESS){
                roomLoaded=false;roomDescription="No usable room scene. Open room setup."
            }else{
                try{
                    val counts=mutableMapOf<String,Int>();var anchors=0
                    for(room in mruk.rooms)for(entity in room.anchors){
                        anchors++
                        for(label in entity.getComponent<MRUKAnchor>().getLabelsAsList())
                            counts[label.toString()]=(counts[label.toString()]?:0)+1
                    }
                    roomLoaded=mruk.rooms.isNotEmpty()&&anchors>0
                    resetMovementRoom()
                    roomDescription="Rooms: "+mruk.rooms.size+" · anchors: "+anchors+" · "+counts.entries.sortedBy{it.key}.joinToString{it.key+":"+it.value}
                }catch(_:Exception){roomLoaded=false;roomDescription="Room loaded but could not inspect geometry."}
            }
            updateStatus()
        }
    }
    override fun onRequestPermissionsResult(code:Int,permissions:Array<out String>,results:IntArray){
        super.onRequestPermissionsResult(code,permissions,results)
        if(code==34){
            voice.permissionResult()
            return
        }
        if(code==31){
            if(results.firstOrNull()==PackageManager.PERMISSION_GRANTED&&session.roomAllowed)loadRealRoom()
            else{roomLoaded=false;roomDescription="Room permission denied";updateStatus()}
        }
    }
    internal fun resetMovementRoom(){
        movementRoom=if(roomLoaded&&session.roomAllowed)runCatching{mruk.getCurrentRoom()?.anchor?.uuid?.toString()}.getOrNull() else null
    }
    internal fun movementReady():Boolean {
        if(!inputReady()||!roomLoaded||!session.roomAllowed||checkSelfPermission(scenePermission)!=PackageManager.PERMISSION_GRANTED)return false
        return runCatching {val now=mruk.getCurrentRoom()?.anchor?.uuid?.toString();now!=null&&now==movementRoom}.getOrDefault(false)
    }
    private val widthSamples=floatArrayOf(-.20f,0f,.20f)
    private val heightSamples=floatArrayOf(-.26f,0f,.29f)
    internal fun clearStep(from:Vector3,next:Vector3,direction:Vector3):Boolean {
        if(!movementReady())return false
        return runCatching{
            val room=mruk.getCurrentRoom() ?: return@runCatching false
            // Require floor-like support close to the local floor reference.
            val floor=mruk.raycastRoom(room.anchor.uuid,Vector3(next.x,maxOf(next.y,1f),next.z),Vector3(0f,-1f,0f),3f,SurfaceType.PLANE_VOLUME)
                ?:return@runCatching false
            if(floor.hitNormal.y<.65f||kotlin.math.abs(floor.hitPosition.y)>.25f)return@runCatching false
            val side=Vector3(-direction.z,0f,direction.x)
            for(width in widthSamples)for(height in heightSamples){
                val origin=from+side*width+Vector3(0f,height,0f)
                if(mruk.raycastRoom(room.anchor.uuid,origin,direction,.28f,SurfaceType.PLANE_VOLUME)!=null)return@runCatching false
            }
            true
        }.getOrDefault(false)
    }
    private fun refreshListeningButton(){
        if(!::voice.isInitialized)return
        val label=if(voice.canStop)"Stop listening" else "Start listening"
        if(listenButton?.text!=label)listenButton?.text=label
    }
    internal fun draftRevision()=conversation?.revision ?: 0L
    private fun roomVoice(c:UiSpeech,modal:Boolean):Boolean{
        when(c.verb){
            "mute"->{voice.stopListening();return true}
            "stop"->{voice.stop();return true}
        }
        if(modal)return false
        if(!inputReady()||VoiceNavigation.panelInFront()||session.busy||session.policy==null)return false
        PanelRoute.from(c)?.let{return openOverlay(it)}
        when(c.verb){
            "help"->{
                session.reportLocalReply("Say Open history, Open tools, Open menu, Show conversation, or Show room controls. To compose, say Assistant draft, then your message. Review it and say Assistant send.")
                return true
            }
            "speak"->{conversation?.showControls(false);return true}
            "ask","dictate"->{voice.submit(c.target,true);return true}
            "draft"->{if(session.microphoneAllowed)conversation?.edit(c.target);return true}
            "type"->{
                val target=VoiceUiWords.key(c.target)
                val avatar=if(session.mode=="Work")"work" else "rosie"
                if(session.microphoneAllowed&&target in setOf("message","message $avatar","draft")){
                    conversation?.edit(c.value)
                }
                return true
            }
            "send","clear"->{
                val chat=conversation?:return true
                if(!chat.visible()) {
                    chat.showControls(false)
                    session.reportLocalReply("Review your draft, then say Assistant send or Assistant clear draft.")
                }else if(c.verb=="send")chat.submit() else chat.edit("")
                return true
            }
            "read"->{voice.repeat();return true}
            "local status"->{
                session.reportLocalReply(if(session.nativeToolsAllowed)QuestStatus.read(this,QuestCommand.Info.BATTERY)
                    else "Device tools are off in Permissions.")
                return true
            }
            "open media"->{MediaApp.entries.firstOrNull{it.name==c.target}?.let{voice.launch(MediaLaunch(it,c.value=="2d"))};return true}
            "playback help"->{session.reportLocalReply("Focus a supported player with background listening enabled.");return true}
        }
        if(c.verb=="click")when(VoiceUiWords.key(c.target)){
            "replies","reply mode"->{session.setSpeechMode(session.speechMode.next());return true}
            "bring avatars into view"->{avatars.reposition=true;return true}
            "stop avatar movement"->{session.setMotion("Stationary");return true}
            "chat","chat avatar"->{choose("Chat");return true}
            "work","work avatar"->{choose("Work");return true}
            "conversation"->{conversation?.showControls(false);return true}
            "room controls"->{conversation?.showControls(true);return true}
            "load room geometry"->{requestRoom();return true}
            "room setup","open room setup"->{captureScene();return true}
            "new chat","new conversation"->{
                conversation?.showControls(false)
                if(conversation?.hasDraft()==true)session.reportLocalReply("Send or clear the draft before starting a new chat.")
                else session.newConversation()
                return true
            }
            "back to avatars","return to avatars","room"->{conversation?.showControls(true);return true}
            "windowed mode","return panel","switch to windowed mode"->{returnHome();return true}
            "send"->return roomVoice(UiSpeech("send"),false)
            "stop"->{voice.stop();return true}
            "stop listening"->{voice.stopListening();return true}
            else->{session.reportLocalReply("No matching room control. Say Help for options.");return true}
        }
        return false
    }
    private fun openOverlay(route:PanelRoute=PanelRoute.HOME):Boolean{
        if(!inputReady()||VoiceNavigation.panelInFront())return false
        if(RoomPanelHandoff.open(this,route))return true
        roomDescription="Assistant panel could not open"
        updateStatus()
        return false
    }
    private fun captureScene(){
        if(!session.roomAllowed||checkSelfPermission(scenePermission)!=PackageManager.PERMISSION_GRANTED)requestRoom()
        else mruk.requestSceneCapture().whenComplete{_,_->runOnUiThread{loadRealRoom()}}
    }
    private fun returnHome(){
        if(conversation?.hasDraft()==true){
            conversation?.showControls(false)
            session.reportLocalReply("Send or clear your draft before switching to windowed mode.")
            return
        }
        RoomPanelHandoff.cancel()
        val target=Intent(applicationContext,PanelActivity::class.java).apply{action=Intent.ACTION_MAIN;addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)}
        val pending=PendingIntent.getActivity(applicationContext,4,target,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("extra_launch_in_home_pending_intent",pending))
        finish()
    }
    override fun registerPanels():List<PanelRegistration> = listOf(
        PanelRegistration(R.layout.room_controls){
            config{
                width=.72f;height=.76f;fractionOfScreen=1f;layoutDpi=500
                layerConfig=LayerConfig()
            }
            panel{
                val root=requireNotNull(rootView)
                controls=root
                conversation=RoomConversation(root,::inputReady,::choose,{voice.submit(it,false)},voice::captureKey,voice::stop)
                statusView=root.findViewById(R.id.room_status)
                listenButton=root.findViewById<Button>(R.id.toggle_listening).apply{setOnClickListener{voice.toggle()}}
                refreshListeningButton()
                root.findViewById<Button>(R.id.recenter).setOnClickListener{avatars.reposition=true}
                root.findViewById<Button>(R.id.load_scene).setOnClickListener{requestRoom()}
                root.findViewById<Button>(R.id.capture_scene).setOnClickListener{captureScene()}
                repliesButton=root.findViewById<Button>(R.id.room_replies).apply {
                    setOnClickListener{session.setSpeechMode(session.speechMode.next())}
                }
                root.findViewById<Button>(R.id.room_permissions).setOnClickListener{openOverlay(PanelRoute.PERMISSIONS)}
                root.findViewById<Button>(R.id.room_menu).setOnClickListener{openOverlay(PanelRoute.MENU)}
                root.findViewById<Button>(R.id.overlay).setOnClickListener{openOverlay()}
                root.findViewById<Button>(R.id.stop_motion).setOnClickListener{session.setMotion("Stationary")}
                root.findViewById<Button>(R.id.return_panel).setOnClickListener{returnHome()}
                android.util.Log.i("QuestRoom","panel_ready")
                scheduleCheck()
                syncVoice()
            }
        }
    )
    private class AvatarSystem(private val activity:RoomActivity) : SystemBase() {
        private data class Part(val entity:Entity,val offset:Vector3,val arm:Boolean,val interact:Boolean,var listener:Boolean=false)
        private class Robot(val name:String,val parts:List<Part>,var center:Vector3,var rotation:Quaternion){
            val torso=parts.first().entity
            val arm=parts.single{it.arm}
            var origin=Vector3(0f)
            var patrol=0
            var waving=false
            var shown=false
        }
        private val robots=mutableListOf<Robot>()
        @Volatile var reposition=true
        private val bound=java.util.concurrent.atomic.AtomicInteger()
        private val clock=RoomAnimationClock()
        private val start=SystemClock.elapsedRealtime()
        private val patrolOffsets=listOf(Vector3(.30f,0f,0f),Vector3(.30f,0f,.30f),Vector3(0f,0f,.30f),Vector3(0f))
        private var listenersPending=true

        private fun part(offset:Vector3,size:Vector3,color:Color4,arm:Boolean=false,interactive:Boolean=true,sphere:Boolean=false):Part {
            val mat=Material().apply{baseColor=color;unlit=true}
            val collision=if(interactive)MeshCollision.LineTest else MeshCollision.NoCollision
            val entity=if(sphere)Entity.create(listOf(Mesh(Uri.parse("mesh://sphere"),hittable=collision),Sphere(size.x/2f),mat,Transform(),Visible(false)))
            else Entity.create(listOf(Mesh(Uri.parse("mesh://box"),hittable=collision),Box(Vector3(-size.x/2,-size.y/2,-size.z/2),Vector3(size.x/2,size.y/2,size.z/2)),mat,Transform(),Visible(false)))
            return Part(entity,offset,arm,interactive)
        }
        private fun make(name:String,color:Color4):Robot {
            val dark=Color4(.08f,.12f,.18f,1f)
            val white=Color4(.92f,.95f,1f,1f)
            val parts=listOf(
                part(Vector3(0f,0f,0f),Vector3(.25f,.32f,.18f),color,interactive=true),
                part(Vector3(0f,.265f,0f),Vector3(.24f),color,interactive=true,sphere=true),
                part(Vector3(-.045f,.28f,-.103f),Vector3(.035f),white,interactive=false,sphere=true),
                part(Vector3(.045f,.28f,-.103f),Vector3(.035f),white,interactive=false,sphere=true),
                part(Vector3(-.18f,0f,0f),Vector3(.075f,.25f,.08f),color),
                part(Vector3(.18f,0f,0f),Vector3(.075f,.25f,.08f),color,arm=true),
                part(Vector3(-.065f,-.25f,0f),Vector3(.085f,.19f,.09f),dark),
                part(Vector3(.065f,-.25f,0f),Vector3(.085f,.19f,.09f),dark)
            )
            // All offsets are relative to the torso. The scene graph propagates
            // its pose, including idle motion, to each mesh and its hit target.
            val robot=Robot(name,parts,Vector3(0f),Quaternion.lookRotation(Vector3(0f,0f,1f)))
            for(child in parts.drop(1)){
                child.entity.setComponent(TransformParent(robot.torso))
                child.entity.setComponent(Transform(Pose(child.offset,Pose().q)))
            }
            return robot
        }

        // Experimental short-step motion, never a promise of collision-free navigation.
        // Query live MRUK room planes/volumes for each proposed step. No geometry is persisted.
        private fun moveRobots(head:Pose){
            if(!activity.movementReady())return
            var forward=head.q*Vector3(0f,0f,1f);forward.y=0f
            if(forward.x*forward.x+forward.z*forward.z<.01f)return
            forward=forward.normalize()
            val facing=Quaternion.lookRotation(forward)
            val right=facing*Vector3(1f,0f,0f)
            robots.forEachIndexed { i,r ->
                val target=if(AssistantSession.movement=="Follow"){
                    val p=head.t+forward*1.65f+right*(if(i==0)-.39f else .39f)
                    Vector3(p.x,r.center.y,p.z)
                }else {
                    r.origin+patrolOffsets[r.patrol%patrolOffsets.size]
                }
                val dx=target.x-r.center.x;val dz=target.z-r.center.z
                val distance=kotlin.math.sqrt(dx*dx+dz*dz)
                if(distance<.08f){
                    if(AssistantSession.movement=="Patrol")r.patrol=(r.patrol+1)%4
                    return@forEachIndexed
                }
                val direction=Vector3(dx/distance,0f,dz/distance)
                val step=minOf(distance,.009f)
                val next=r.center+direction*step
                val ux=next.x-head.t.x;val uz=next.z-head.t.z
                if(ux*ux+uz*uz<1.0f)return@forEachIndexed
                if(robots.any{other->other!==r&&((other.center.x-next.x)*(other.center.x-next.x)+(other.center.z-next.z)*(other.center.z-next.z))<.32f*.32f})return@forEachIndexed
                if(activity.clearStep(r.center,next,direction)){
                    r.center=next
                    r.rotation=facing
                }else if(AssistantSession.movement=="Patrol")r.patrol=(r.patrol+1)%4
            }
        }

        override fun execute() {
            if(!activity.ready())return
            val now=SystemClock.elapsedRealtime()
            val focused=activity.inputReady()
            val place=reposition
            if(!clock.update(now,focused,place))return
            // In stationary mode the pose only matters on placement/recenter.
            if(place||focused&&AssistantSession.movement!="Stationary"){
                val head=activity.systemManager.tryFindSystem<PlayerBodyAttachmentSystem>()
                    ?.tryGetLocalPlayerAvatarBody()?.head?.tryGetComponent<Transform>()?.transform ?: return
                if(head==Pose())return
                if(place&&!placeRobots(head))return
                if(focused&&AssistantSession.movement!="Stationary")moveRobots(head)
            }
            val reaction=AssistantSession.reaction
            robots.forEachIndexed { i,r ->
                val bob=if(focused).012f*sin((now-start)/450.0+i).toFloat() else 0f
                val elapsed=activity.selection.reactionAt(r.name)?.let{now-it}?:-1L
                val reacting=focused&&elapsed in 0L..899L
                val pulse=if(reacting&&reaction=="Pulse") .035f*sin(elapsed/75.0).toFloat() else 0f
                r.torso.setComponent(Transform(Pose(r.center+Vector3(0f,bob+pulse,0f),r.rotation)))
                val wave=reacting&&reaction=="Wave"
                if(wave!=r.waving){
                    val arm=r.arm
                    val offset=if(wave)arm.offset+Vector3(0f,.14f,0f) else arm.offset
                    arm.entity.setComponent(Transform(Pose(offset,Pose().q)))
                    r.waving=wave
                }
                if(!r.shown){
                    for(part in r.parts)part.entity.setComponent(Visible(true))
                    r.shown=true
                }
            }
            if(listenersPending)bindListeners()
        }

        private fun placeRobots(head:Pose):Boolean {
            if(robots.isEmpty()) {
                robots.add(make("Chat",Color4(.08f,.58f,.95f,1f)))
                robots.add(make("Work",Color4(.98f,.45f,.09f,1f)))
            }
            var forward=head.q*Vector3(0f,0f,1f); forward.y=0f
            if(forward.x*forward.x+forward.z*forward.z<.01f)return false
            forward=forward.normalize()
            val rotation=Quaternion.lookRotation(forward)
            val right=rotation*Vector3(1f,0f,0f)
            robots.forEachIndexed { i,r ->
                val p=head.t+forward*1.65f+right*(if(i==0)-.39f else .39f)
                r.center=Vector3(p.x,maxOf(.40f,head.t.y-.35f),p.z); r.origin=r.center; r.rotation=rotation; r.patrol=0
            }
            val p=head.t+forward*1.25f+right*.88f
            activity.positionPanel(Pose(Vector3(p.x,maxOf(.50f,head.t.y-.13f),p.z),rotation))
            reposition=false
            activity.resetMovementRoom()
            return true
        }

        private fun bindListeners(){
            listenersPending=false
            for(r in robots)for(p in r.parts){
                if(p.interact&&!p.listener) {
                    val future=activity.systemManager.findSystem<SceneObjectSystem>().getSceneObject(p.entity)
                    if(future==null)listenersPending=true
                    else {
                        p.listener=true
                        future.thenAccept { so ->
                            so.addInputListener(object:InputListener {
                                override fun onClick(receiver:SceneObject,hitInfo:HitInfo,sourceOfInput:Entity) {
                                    activity.choose(r.name)
                                }
                            })
                            if(bound.incrementAndGet()==12)android.util.Log.i("QuestRoom","avatar_listeners_ready")
                        }
                    }
                }
            }
        }
    }
}
