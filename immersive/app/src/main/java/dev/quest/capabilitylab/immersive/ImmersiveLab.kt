package dev.quest.capabilitylab.immersive

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.*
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
import com.meta.spatial.mruk.getLabelsAsList
import com.meta.spatial.runtime.HitInfo
import com.meta.spatial.runtime.InputListener
import com.meta.spatial.runtime.LayerConfig
import com.meta.spatial.runtime.ReferenceSpace
import com.meta.spatial.runtime.SceneObject
import com.meta.spatial.toolkit.*
import com.meta.spatial.vr.LocomotionSystem
import com.meta.spatial.vr.VRFeature
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.sin

// No camera frames, audio, room coordinates, room identifiers or account data are stored.
private class Evidence(context: Context) {
    private val prefs = context.getSharedPreferences("immersive_evidence_v1", Context.MODE_PRIVATE)
    companion object { private val lock = Any() }
    fun event(type: String, details: JSONObject = JSONObject()) = synchronized(lock) {
        val old = JSONArray(prefs.getString("events", "[]") ?: "[]")
        val array = JSONArray()
        for (i in maxOf(0, old.length() - 399) until old.length()) array.put(old.getJSONObject(i))
        array.put(JSONObject().put("atEpochMs", System.currentTimeMillis()).put("event", type).put("detail", details))
        prefs.edit().putString("events", array.toString()).apply()
    }
    fun putState(name: String, value: String) { prefs.edit().putString(name, value).apply() }
    fun state(name: String, fallback: String, unused: Boolean = false): String = prefs.getString(name, fallback) ?: fallback
    fun outcomes(): JSONObject = synchronized(lock) { JSONObject(prefs.getString("results", "{}") ?: "{}") }
    fun result(id: String, status: String, note: String) = synchronized(lock) {
        val results = outcomes()
        if (results.optJSONObject(id)?.optString("state") in setOf("PASS","FAIL","RESTRICTED")) return@synchronized
        results.put(id, JSONObject().put("state", status).put("note", note.take(1500)).put("source", "headset operator").put("atEpochMs",System.currentTimeMillis()))
        prefs.edit().putString("results",results.toString()).apply()
        event("manual-result",JSONObject().put("id",id).put("state",status).put("note",note.take(1500)))
    }
    fun export(): String = synchronized(lock) {
        JSONObject().put("schemaVersion",1).put("build","0.4.0")
            .put("scope","Native Meta Spatial SDK 0.15.0 prototype; not ChatGPT integration")
            .put("exportedAtEpochMs",System.currentTimeMillis())
            .put("results",outcomes())
            .put("events",JSONArray(prefs.getString("events","[]") ?: "[]"))
            .put("lastSelectedAvatar",state("mode","none",true))
            .put("roomSummary",state("room","Not loaded",true))
            .put("deferred",JSONArray(listOf("MR05 full obstacle avoidance","MR08 persistent physical anchors","Real ChatGPT and Work integration")))
            .toString(2)
    }
}

private data class Check(val id: String, val name: String, val instruction: String)
private val checks = listOf(
    Check("MR01","Real 3D avatars in passthrough","Enter mixed reality. Stay seated or stationary. Verify the real room is visible and two freestanding characters appear. Blue = Chat; orange = Work. PASS only if both are visible in actual passthrough."),
    Check("MR02","World-relative tracking","While in the room, gently turn and translate your head. The characters should stay at the same place relative to your surroundings, apart from a small idle bob. Do not physically approach them. This does not establish persistent spatial anchors."),
    Check("MR03C","Controller interaction","Point at each avatar's torso or head and select with your controller trigger. It should raise an arm briefly and switch the selected mode. Check the diagnostic event summary after returning. PASS only if both react to actual controller input."),
    Check("MR03H","Hand interaction","Put down controllers safely, enable hand tracking through the Quest system if needed, point at each avatar and pinch. PASS only if both react to your tracked hands. The SDK uses generic click events; your observation establishes the input modality."),
    Check("MR04","Actual room geometry","In the immersive control panel choose Load real room data, grant scene permission, and inspect the room/anchor/label counts. Use Open room setup if there is no saved room. PASS only when real floor/wall and relevant furniture labels are returned. No bundled room or simulated geometry is used."),
    Check("MR06","Panel coexistence in our scene","From the immersive controls select Open diagnostic panel as overlay. Observe whether the avatars and the diagnostic panel are visible and interactive at the same time. Then close/dismiss the overlay with the system UI. PASS only if both coexist. This tests our own scene, not other apps."),
    Check("MR07","Cross-application 3D visibility","With avatars visible, use the Meta system interface to open Browser or another normal panel, then a genuinely separate immersive app or VR game. Do not return to our scene until you have checked whether the avatars themselves remain visible. Record each observation. PASS only if freestanding avatars remain visible with the separate immersive experience; RESTRICTED if the OS hides/suspends our scene; UNTESTED if you cannot establish the result."),
    Check("MR08","Recovery and state","Select an avatar, switch away, then reopen the Lab. Confirm selected mode and test evidence survive, and note whether the characters reappear. PASS for logical state recovery only; record actual physical position continuity separately. No persistent anchor restoration is implemented.")
)

class PanelActivity : Activity() {
    private lateinit var evidence: Evidence
    private lateinit var body: LinearLayout
    private var exportInProgress = false
    private var next = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        evidence = Evidence(this)
        evidence.event("panel-created")
        val scroll = ScrollView(this)
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24,24,24,24)
            setBackgroundColor(Color.rgb(16,24,37))
        }
        scroll.addView(body)
        setContentView(scroll)
    }
    override fun onResume() {
        super.onResume()
        evidence.event("panel-resumed")
        render()
    }
    override fun onPause() { evidence.event("panel-paused"); super.onPause() }
    private fun text(value: String, size: Float = 16f) {
        body.addView(TextView(this).apply { text=value; textSize=size; setTextColor(Color.WHITE); setPadding(0,8,0,8) })
    }
    private fun button(label: String, action: () -> Unit) {
        body.addView(Button(this).apply { text=label; isAllCaps=false; setOnClickListener { action() } }, ViewGroup.LayoutParams(-1,-2))
    }
    private fun launchRoom() {
        evidence.event("launch-room-requested")
        startActivity(Intent(this,RoomActivity::class.java).apply {
            action=Intent.ACTION_MAIN; addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        // Separate task affinities; do not destroy the immersive task.
        finishAndRemoveTask()
    }
    private fun render() {
        if (!::body.isInitialized) return
        body.removeAllViews()
        text("Capability Lab 0.4 / Immersive",24f)
        text("Native Meta Spatial SDK. Stay seated or stationary, use a clear space. No live AI requests or autonomous walking.")
        text("Last selected avatar: "+evidence.state("mode","none",true)+"\nRoom: "+evidence.state("room","Not loaded",true))
        button("Enter / resume mixed reality") { launchRoom() }
        button("Export evidence JSON") {
            if (!exportInProgress) {
                exportInProgress=true
                try { startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json").putExtra(Intent.EXTRA_TITLE,"quest-immersive-evidence.json"), 40) }
                catch (e: Exception) { exportInProgress=false; Toast.makeText(this,e.message ?: "Export unavailable",Toast.LENGTH_LONG).show() }
            }
        }
        val results=evidence.outcomes()
        val pending=checks.filter { results.optJSONObject(it.id)?.optString("state") !in setOf("PASS","FAIL","RESTRICTED") }
        text("Critical checks: ${pending.size} remaining / ${checks.size}",20f)
        if (pending.isNotEmpty()) {
            next %= pending.size
            button("Next guided test") { next=(next+1)%pending.size; render() }
            val current=pending[next]
            text(current.id+" / "+current.name,20f)
            text(current.instruction)
            button("Record observation") { record(current) }
            button("Next guided test") { next=(next+1)%pending.size; render() }
        } else text("Queue complete. Export evidence.")
        text("Resolved results",20f)
        checks.forEach { c -> results.optJSONObject(c.id)?.let { text(c.id+" · "+it.optString("state")+" · "+it.optString("note")) } }
        button("View native diagnostic events") { AlertDialog.Builder(this).setTitle("Evidence preview").setMessage(evidence.export().takeLast(16000)).setPositiveButton("Close",null).show() }
        text("Deferred: full room-aware navigation, persistent physical anchors, and real AI integration. Idle animation is not obstacle avoidance.")
    }
    private fun record(check: Check) {
        val content=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(18,8,18,8) }
        val states=arrayOf("UNTESTED","PASS","FAIL","RESTRICTED")
        val state=Spinner(this).apply { adapter=ArrayAdapter(this@PanelActivity,android.R.layout.simple_spinner_dropdown_item,states) }
        val note=EditText(this).apply { hint="Describe exactly what you saw; no private data"; minLines=3 }
        content.addView(state); content.addView(note)
        val dialog=AlertDialog.Builder(this).setTitle(check.id+" "+check.name).setView(content).setNegativeButton("Cancel",null).setPositiveButton("Save",null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value=state.selectedItem.toString(); val observation=note.text.toString().trim()
                if(value!="UNTESTED"&&observation.isEmpty()) { note.error="Observation required"; return@setOnClickListener }
                evidence.result(check.id,value,observation.ifEmpty{"Inconclusive"}); dialog.dismiss(); render()
            }
        }
        dialog.show()
    }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=40)return
        exportInProgress=false
        if(resultCode==RESULT_OK) data?.data?.let { uri ->
            try {
                requireNotNull(contentResolver.openOutputStream(uri,"w")).use{ it.write(evidence.export().toByteArray(Charsets.UTF_8)) }
                Toast.makeText(this,"Evidence exported",Toast.LENGTH_SHORT).show()
            } catch(e:Exception) { Toast.makeText(this,"Export failed: "+e.message,Toast.LENGTH_LONG).show() }
        }
    }
}

class RoomActivity : AppSystemActivity() {
    private lateinit var evidence: Evidence
    private lateinit var mruk: MRUKFeature
    private lateinit var avatars: AvatarSystem
    private val sessionId=UUID.randomUUID().toString()
    private var statusView: TextView? = null
    private var roomPanel: Entity?=null
    private var requestedLoad=false
    private val scenePermission="com.oculus.permission.USE_SCENE"
    @Volatile private var sceneReady=false
    @Volatile private var active=false

    override fun registerFeatures(): List<SpatialFeature> {
        mruk=MRUKFeature(this,systemManager)
        return listOf(VRFeature(this),mruk)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        evidence=Evidence(this)
        evidence.event("immersive-created",JSONObject().put("session",sessionId))
        scene.enablePassthrough(true)
        systemManager.findSystem<LocomotionSystem>().enableLocomotion(false)
        avatars=AvatarSystem(this)
        systemManager.registerSystem(avatars)
    }
    override fun onSceneReady() {
        super.onSceneReady()
        scene.setReferenceSpace(ReferenceSpace.LOCAL_FLOOR)
        scene.setLightingEnvironment(ambientColor=Vector3(.5f),sunColor=Vector3(2f),sunDirection=-Vector3(1f,3f,-2f),environmentIntensity=.3f)
        scene.enablePassthrough(true)
        sceneReady=true
        evidence.event("scene-ready",JSONObject().put("session",sessionId).put("passthroughRequested",true).put("referenceSpaceRequested","LOCAL_FLOOR"))
        roomPanel=Entity.createPanelEntity(2,R.layout.room_controls,Transform(),Visible(false))
    }
    override fun onResume() { super.onResume(); active=true; if(::evidence.isInitialized)evidence.event("immersive-resumed",JSONObject().put("session",sessionId)) }
    override fun onPause() { active=false; if(::evidence.isInitialized)evidence.event("immersive-paused",JSONObject().put("session",sessionId)); super.onPause() }
    override fun onSpatialShutdown() { sceneReady=false; if(::evidence.isInitialized)evidence.event("spatial-shutdown",JSONObject().put("session",sessionId)); super.onSpatialShutdown() }
    internal fun ready()=sceneReady&&active
    internal fun currentMode()=evidence.state("mode","none",true)
    internal fun diagnostic(type:String,detail:JSONObject)=evidence.event(type,detail.put("session",sessionId))
    internal fun choose(name:String) {
        evidence.putState("mode",name)
        diagnostic("avatar-click",JSONObject().put("avatar",name).put("source","generic ISDK click; modality requires operator observation"))
        updateStatus()
    }
    internal fun positionPanel(pose:Pose) {
        roomPanel?.setComponent(Transform(pose))
        roomPanel?.setComponent(Visible(true))
    }
    private fun updateStatus() {
        runOnUiThread {
            statusView?.text="Selected: "+currentMode()+"\n"+evidence.state("room","Room not loaded. Select Load real room data.",true)
        }
    }
    private fun requestRoom() {
        if(requestedLoad)return
        if(checkSelfPermission(scenePermission)!=PackageManager.PERMISSION_GRANTED)requestPermissions(arrayOf(scenePermission),31)
        else loadRealRoom()
    }
    private fun loadRealRoom() {
        if(requestedLoad)return
        requestedLoad=true
        evidence.putState("room","Loading real device scene...")
        updateStatus()
        mruk.loadSceneFromDevice().whenComplete { result,error ->
            requestedLoad=false
            if(error!=null||result!=MRUKLoadDeviceResult.SUCCESS) {
                val summary="Device scene not available: "+(error?.javaClass?.simpleName ?: result.toString())
                evidence.putState("room",summary); diagnostic("room-load-incomplete",JSONObject().put("status",summary)); updateStatus()
            } else {
                try {
                    val counts=mutableMapOf<String,Int>(); var anchors=0
                    for(room in mruk.rooms) for(entity in room.anchors) {
                        anchors++
                        val labels=entity.getComponent<MRUKAnchor>().getLabelsAsList()
                        for(label in labels) counts[label.toString()]=(counts[label.toString()]?:0)+1
                    }
                    val summary="Real rooms: ${mruk.rooms.size}; anchors: $anchors; "+counts.entries.sortedBy{it.key}.joinToString { it.key+":"+it.value }
                    evidence.putState("room",summary)
                    diagnostic("device-room-data",JSONObject().put("roomCount",mruk.rooms.size).put("anchorCount",anchors).put("labelCounts",JSONObject(counts as Map<*,*>)))
                } catch(e:Exception) {
                    evidence.putState("room","Scene load returned SUCCESS; label inspection failed: "+e.javaClass.simpleName)
                    diagnostic("room-inspection-incomplete",JSONObject().put("error",e.javaClass.simpleName))
                }
                updateStatus()
            }
        }
    }
    override fun onRequestPermissionsResult(requestCode:Int, permissions:Array<out String>, grantResults:IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==31) {
            val granted=grantResults.firstOrNull()==PackageManager.PERMISSION_GRANTED
            diagnostic("scene-permission",JSONObject().put("granted",granted))
            if(granted)loadRealRoom() else { evidence.putState("room","Room permission denied"); updateStatus() }
        }
    }
    private fun openOverlay() {
        diagnostic("overlay-launch-requested",JSONObject())
        startActivity(Intent(this,PanelActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    private fun returnHome() {
        diagnostic("home-panel-requested",JSONObject())
        val target=Intent(applicationContext,PanelActivity::class.java).apply { action=Intent.ACTION_MAIN; addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        val pending=PendingIntent.getActivity(applicationContext,4,target,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("extra_launch_in_home_pending_intent",pending))
        finish()
    }
    override fun registerPanels(): List<PanelRegistration> = listOf(
        PanelRegistration(R.layout.room_controls) {
            config {
                width=0.72f; height=0.58f; fractionOfScreen=1f; layoutDpi=500
                layerConfig=LayerConfig()
            }
            panel {
                val root=requireNotNull(rootView)
                statusView=root.findViewById(R.id.room_status)
                root.findViewById<Button>(R.id.recenter).setOnClickListener { avatars.reposition=true }
                root.findViewById<Button>(R.id.load_scene).setOnClickListener { requestRoom() }
                root.findViewById<Button>(R.id.capture_scene).setOnClickListener {
                    if(checkSelfPermission(scenePermission)!=PackageManager.PERMISSION_GRANTED)requestRoom()
                    else mruk.requestSceneCapture().whenComplete { _,_ -> runOnUiThread{loadRealRoom()} }
                }
                root.findViewById<Button>(R.id.overlay).setOnClickListener { openOverlay() }
                root.findViewById<Button>(R.id.return_panel).setOnClickListener { returnHome() }
                updateStatus()
            }
        }
    )

    // Original procedural robot models. Only fixed world-relative poses and small idle/reaction
    // animations, never navigation or collision guarantees. No pose coordinates are exported.
    private class AvatarSystem(private val activity:RoomActivity) : SystemBase() {
        private data class Part(val entity:Entity,val offset:Vector3,val arm:Boolean,val interact:Boolean,var listener:Boolean=false)
        private data class Robot(val name:String,val parts:List<Part>,var center:Vector3,var rotation:Quaternion,var reactedAt:Long=0)
        private val robots=mutableListOf<Robot>()
        @Volatile var reposition=true
        @Volatile private var selected:String?=null
        private var lastHead:Vector3?=null
        private var movementLogged=false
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
        override fun execute() {
            if(!activity.ready())return
            val now=SystemClock.elapsedRealtime()
            val head=activity.systemManager.tryFindSystem<PlayerBodyAttachmentSystem>()?.tryGetLocalPlayerAvatarBody()?.head?.tryGetComponent<Transform>()?.transform ?: return
            if(head==Pose())return
            if(robots.isEmpty()) {
                robots.add(make("Chat",Color4(.08f,.58f,.95f,1f)))
                robots.add(make("Work",Color4(.98f,.45f,.09f,1f)))
                activity.diagnostic("avatars-created",JSONObject().put("count",robots.size).put("kind","procedural mesh entities"))
            }
            if(reposition) {
                var forward=head.q*Vector3(0f,0f,1f); forward.y=0f
                if(forward.x*forward.x+forward.z*forward.z<.01f)return
                forward=forward.normalize()
                val rotation=Quaternion.lookRotation(forward)
                val right=rotation*Vector3(1f,0f,0f)
                robots.forEachIndexed { i,r ->
                    val p=head.t+forward*1.65f+right*(if(i==0)-.39f else .39f)
                    r.center=Vector3(p.x,maxOf(.40f,head.t.y-.35f),p.z); r.rotation=rotation
                }
                val p=head.t+forward*1.25f+right*.88f
                activity.positionPanel(Pose(Vector3(p.x,maxOf(.50f,head.t.y-.13f),p.z),rotation))
                reposition=false
                activity.diagnostic("avatars-positioned",JSONObject().put("scope","local floor reference; positions not saved"))
            }
            val previous=lastHead
            if(previous==null)lastHead=Vector3(head.t.x,head.t.y,head.t.z)
            else if(!movementLogged) {
                val dx=head.t.x-previous.x; val dy=head.t.y-previous.y; val dz=head.t.z-previous.z
                if(dx*dx+dy*dy+dz*dz>.0025f) {
                    movementLogged=true;activity.diagnostic("head-translation-observed",JSONObject().put("thresholdMeters",.05).put("coordinatesStored",false))
                }
            }
            val request=selected
            if(request!=null) {
                selected=null
                robots.find{it.name==request}?.reactedAt=now
                activity.choose(request)
            }
            if(now-lastTick<24)return
            lastTick=now
            robots.forEachIndexed { i,r ->
                val bob=.012f*sin((now-start)/450.0+i).toFloat()
                val reaction=(now-r.reactedAt)<900
                for(p in r.parts) {
                    val off=Vector3(p.offset.x,p.offset.y+bob+(if(p.arm&&reaction).14f else 0f),p.offset.z)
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
