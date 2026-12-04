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
import com.meta.spatial.toolkit.*
import com.meta.spatial.vr.LocomotionSystem
import com.meta.spatial.vr.VRFeature
import kotlin.math.sin

/** Real native MR room, based on the validated Capability Lab renderer. */
class RoomActivity : AppSystemActivity() {
    private lateinit var mruk: MRUKFeature
    private lateinit var avatars: AvatarSystem
    private val session=AssistantSession
    private lateinit var voiceNav:VoiceNavigation
    private var listenButton:Button?=null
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
    private var lastOpen=0L
    private val watcher:()->Unit={updateStatus()}

    override fun registerFeatures():List<SpatialFeature>{
        mruk=MRUKFeature(this,systemManager)
        return listOf(VRFeature(this),mruk)
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        session.init(this)
        voiceNav=VoiceNavigation(this,{session.voiceModeActive&&session.microphoneAllowed},{false},{!active||!sceneReady},
            {message->roomDescription=message;updateStatus()},::roomVoice,rootOverride={controls},busy={session.busy},
            state={message->roomDescription=message;refreshListeningButton();updateStatus()})
        scene.enablePassthrough(true)
        systemManager.findSystem<LocomotionSystem>().enableLocomotion(false)
        avatars=AvatarSystem(this)
        systemManager.registerSystem(avatars)
    }
    override fun onSceneReady(){
        super.onSceneReady()
        scene.setReferenceSpace(ReferenceSpace.LOCAL_FLOOR)
        scene.setLightingEnvironment(ambientColor=Vector3(.5f),sunColor=Vector3(2f),sunDirection=-Vector3(1f,3f,-2f),environmentIntensity=.3f)
        scene.enablePassthrough(true)
        sceneReady=true
        roomPanel=Entity.createPanelEntity(2,R.layout.room_controls,Transform(),Visible(false))
    }
    override fun onResume(){super.onResume();active=true;session.subscribe(watcher);voiceNav.resume()}
    override fun onPause(){active=false;voiceNav.pause();session.unsubscribe(watcher);super.onPause()}
    override fun onDestroy(){if(::voiceNav.isInitialized)voiceNav.destroy();super.onDestroy()}
    override fun onSpatialShutdown(){sceneReady=false;roomLoaded=false;if(::voiceNav.isInitialized)voiceNav.pause();session.unsubscribe(watcher);super.onSpatialShutdown()}
    internal fun ready()=sceneReady&&active
    internal fun choose(name:String){
        runOnUiThread{
            if(!active)return@runOnUiThread
            session.selectMode(name);updateStatus()
            val now=SystemClock.elapsedRealtime()
            if(now-lastOpen>=900L){lastOpen=now;openOverlay()}
        }
    }
    internal fun positionPanel(pose:Pose){
        roomPanel?.setComponent(Transform(pose));roomPanel?.setComponent(Visible(true))
    }
    private fun updateStatus(){
        runOnUiThread{
            if(!session.roomAllowed&&roomLoaded){roomLoaded=false;movementRoom=null;runCatching{mruk.clearRooms()};roomDescription="Room access disabled"}
            statusView?.text="Selected: "+session.mode+"\nMotion: "+session.movement+
                (if(session.movement!="Stationary"&&(!roomLoaded||!session.roomAllowed))" (waiting for room permission/data)" else "")+
                "\n"+roomDescription+"\n"+(if(session.account?.enabled==true)"ChatGPT account connected" else "Open assistant to connect ChatGPT")
        }
    }
    private fun requestRoom(){
        if(requestedLoad)return
        if(!session.roomAllowed){roomDescription="Enable room access in assistant session permissions first.";updateStatus();return}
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
            if(results.firstOrNull()==PackageManager.PERMISSION_GRANTED&&session.voiceModeActive)voiceNav.enable()
            else session.setVoiceMode(false)
            refreshListeningButton()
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
        if(!ready()||!roomLoaded||!session.roomAllowed||checkSelfPermission(scenePermission)!=PackageManager.PERMISSION_GRANTED)return false
        return runCatching {val now=mruk.getCurrentRoom()?.anchor?.uuid?.toString();now!=null&&now==movementRoom}.getOrDefault(false)
    }
    internal fun clearStep(from:Vector3,next:Vector3,direction:Vector3):Boolean {
        if(!movementReady())return false
        return runCatching{
            val room=mruk.getCurrentRoom() ?: return@runCatching false
            // Require floor-like support close to the local floor reference.
            val floor=mruk.raycastRoom(room.anchor.uuid,Vector3(next.x,maxOf(next.y,1f),next.z),Vector3(0f,-1f,0f),3f,SurfaceType.PLANE_VOLUME)
                ?:return@runCatching false
            if(floor.hitNormal.y<.65f||kotlin.math.abs(floor.hitPosition.y)>.25f)return@runCatching false
            val side=Vector3(-direction.z,0f,direction.x)
            for(width in listOf(-.20f,0f,.20f))for(height in listOf(-.26f,0f,.29f)){
                val origin=from+side*width+Vector3(0f,height,0f)
                if(mruk.raycastRoom(room.anchor.uuid,origin,direction,.28f,SurfaceType.PLANE_VOLUME)!=null)return@runCatching false
            }
            true
        }.getOrDefault(false)
    }
    private fun refreshListeningButton(){
        val active=session.voiceModeActive&&!voiceNav.needsRestart()
        listenButton?.text=if(active)"Stop listening" else "Start listening"
        listenButton?.contentDescription=listenButton?.text
    }
    private fun toggleRoomListening(){
        if(session.voiceModeActive&&!voiceNav.needsRestart()){
            session.setVoiceMode(false);voiceNav.suspendAudio();refreshListeningButton();return
        }
        session.setVoiceMode(true);refreshListeningButton()
        if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO),34);return
        }
        voiceNav.enable()
    }
    private fun roomVoice(c:UiSpeech,modal:Boolean):Boolean{
        if(c.verb=="mute"){session.setVoiceMode(false);voiceNav.suspendAudio();refreshListeningButton();return true}
        if(c.verb=="stop"){session.cancel();session.setMotion("Stationary");return true}
        if(c.verb=="click")when(VoiceUiWords.key(c.target)){
            "chat","chat avatar"->{choose("Chat");return true}
            "work","work avatar"->{choose("Work");return true}
            "assistant","settings","permissions","shizuku","shizuku connection"->{openOverlay();return true}
            "windowed mode","return panel"->{returnHome();return true}
        }
        return false
    }
    private fun openOverlay(){
        try{startActivity(Intent(this,PanelActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}
        catch(_:Exception){roomDescription="Assistant panel could not open";updateStatus()}
    }
    private fun returnHome(){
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
                statusView=root.findViewById(R.id.room_status)
                listenButton=root.findViewById<Button>(R.id.toggle_listening).apply{setOnClickListener{toggleRoomListening()}}
                refreshListeningButton()
                root.findViewById<Button>(R.id.recenter).setOnClickListener{avatars.reposition=true}
                root.findViewById<Button>(R.id.load_scene).setOnClickListener{requestRoom()}
                root.findViewById<Button>(R.id.capture_scene).setOnClickListener{
                    if(!session.roomAllowed){requestRoom()}
                    else if(checkSelfPermission(scenePermission)!=PackageManager.PERMISSION_GRANTED)requestRoom()
                    else mruk.requestSceneCapture().whenComplete{_,_->runOnUiThread{loadRealRoom()}}
                }
                root.findViewById<Button>(R.id.overlay).setOnClickListener{openOverlay()}
                root.findViewById<Button>(R.id.stop_motion).setOnClickListener{session.setMotion("Stationary")}
                root.findViewById<Button>(R.id.return_panel).setOnClickListener{returnHome()}
                updateStatus()
            }
        }
    )
    private class AvatarSystem(private val activity:RoomActivity) : SystemBase() {
        private data class Part(val entity:Entity,val offset:Vector3,val arm:Boolean,val interact:Boolean,var listener:Boolean=false)
        private data class Robot(val name:String,val parts:List<Part>,var center:Vector3,var rotation:Quaternion,var reactedAt:Long=0,var origin:Vector3=Vector3(0f),var patrol:Int=0,var lastActivated:Long=-180001)
        private val robots=mutableListOf<Robot>()
        @Volatile var reposition=true
        @Volatile private var selected:String?=null
        private var lastTick=0L
        private var start=SystemClock.elapsedRealtime()

        private fun part(offset:Vector3,size:Vector3,color:Color4,arm:Boolean=false,interactive:Boolean=false,sphere:Boolean=false):Part {
            val mat=Material().apply{baseColor=color;unlit=true}
            val entity=if(sphere)Entity.create(listOf(Mesh(Uri.parse("mesh://sphere")),Sphere(size.x/2f),mat,Transform(),Visible(false)))
            else Entity.create(listOf(Mesh(Uri.parse("mesh://box"),hittable=if(interactive)MeshCollision.LineTest else MeshCollision.NoCollision),Box(Vector3(-size.x/2,-size.y/2,-size.z/2),Vector3(size.x/2,size.y/2,size.z/2)),mat,Transform(),Visible(false)))
            return Part(entity,offset,arm,interactive)
        }
        private fun make(name:String,color:Color4):Robot {
            val dark=Color4(.08f,.12f,.18f,1f)
            val white=Color4(.92f,.95f,1f,1f)
            val parts=listOf(
                part(Vector3(0f,0f,0f),Vector3(.25f,.32f,.18f),color,interactive=true),
                part(Vector3(0f,.265f,0f),Vector3(.24f),color,interactive=true,sphere=true),
                part(Vector3(-.045f,.28f,-.103f),Vector3(.035f),white,sphere=true),
                part(Vector3(.045f,.28f,-.103f),Vector3(.035f),white,sphere=true),
                part(Vector3(-.18f,0f,0f),Vector3(.075f,.25f,.08f),color),
                part(Vector3(.18f,0f,0f),Vector3(.075f,.25f,.08f),color,arm=true),
                part(Vector3(-.065f,-.25f,0f),Vector3(.085f,.19f,.09f),dark),
                part(Vector3(.065f,-.25f,0f),Vector3(.085f,.19f,.09f),dark)
            )
            return Robot(name,parts,Vector3(0f),Quaternion.lookRotation(Vector3(0f,0f,1f)))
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
                    val offsets=listOf(Vector3(.30f,0f,0f),Vector3(.30f,0f,.30f),Vector3(0f,0f,.30f),Vector3(0f))
                    r.origin+offsets[r.patrol%offsets.size]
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
            val head=activity.systemManager.tryFindSystem<PlayerBodyAttachmentSystem>()?.tryGetLocalPlayerAvatarBody()?.head?.tryGetComponent<Transform>()?.transform ?: return
            if(head==Pose())return
            if(robots.isEmpty()) {
                robots.add(make("Chat",Color4(.08f,.58f,.95f,1f)))
                robots.add(make("Work",Color4(.98f,.45f,.09f,1f)))
            }
            if(reposition) {
                var forward=head.q*Vector3(0f,0f,1f); forward.y=0f
                if(forward.x*forward.x+forward.z*forward.z<.01f)return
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
            }
            val request=selected
            if(request!=null) {
                selected=null
                val chosen=robots.find{it.name==request}
                if(chosen!=null&&now-chosen.lastActivated>=AssistantSession.cooldownMs){
                    chosen.lastActivated=now
                    chosen.reactedAt=now
                    activity.choose(request)
                }
            }
            if(now-lastTick<35)return
            lastTick=now
            if(AssistantSession.movement!="Stationary")moveRobots(head)
            robots.forEachIndexed { i,r ->
                val bob=.012f*sin((now-start)/450.0+i).toFloat()
                val reaction=(now-r.reactedAt)<900 && AssistantSession.reaction!="None"
                for(p in r.parts) {
                    val pulse=if(reaction&&AssistantSession.reaction=="Pulse") .035f*sin((now-r.reactedAt)/75.0).toFloat() else 0f
                    val off=Vector3(p.offset.x,p.offset.y+bob+pulse+(if(p.arm&&reaction&&AssistantSession.reaction=="Wave").14f else 0f),p.offset.z)
                    p.entity.setComponent(Transform(Pose(r.center+r.rotation*off,r.rotation)))
                    p.entity.setComponent(Visible(true))
                    if(p.interact&&!p.listener) {
                        val future=activity.systemManager.findSystem<SceneObjectSystem>().getSceneObject(p.entity)
                        if(future!=null) {
                            p.listener=true
                            future.thenAccept { so -> so.addInputListener(object:InputListener {
                                override fun onClick(receiver:SceneObject,hitInfo:HitInfo,sourceOfInput:Entity) { selected=r.name }
                            }) }
                        }
                    }
                }
            }
        }
    }
}
