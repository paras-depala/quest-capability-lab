package dev.quest.assistant

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import rikka.shizuku.Shizuku
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Explicitly connected, foreground-scoped Shizuku experiment. No generic execution surface. */
internal class PrivilegedAppControl(private val activity:Activity,private val permitted:()->Boolean,
                                  private val report:(String)->Unit){
    private val ui=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private val epoch=AtomicLong(0L)
    @Volatile private var remote:IBinder?=null
    private var connection:ServiceConnection?=null
    private var args:Shizuku.UserServiceArgs?=null
    private var closed=false
    private var connecting=false
    private var wanted=false
    private var awaitingPermission=false
    private val permissionListener=Shizuku.OnRequestPermissionResultListener{code,result->
        if(code==603&&!closed&&awaitingPermission){
            awaitingPermission=false
            if(result==PackageManager.PERMISSION_GRANTED){
                report("Shizuku permission granted. Connecting when the assistant panel is active.")
                if(wanted&&permitted())connectInternal(false)
            }else{
                wanted=false;releaseTransport();report("Shizuku permission denied. Elevated actions remain disabled.")
            }
        }
    }
    private val binderListener=Shizuku.OnBinderReceivedListener{
        if(!closed&&wanted&&permitted())connectInternal(false)
    }
    private val deadListener=Shizuku.OnBinderDeadListener{
        if(!closed){releaseTransport();awaitingPermission=false;report(if(LocalWirelessAdb.ready(AssistantSession.nativePermissionEpoch))"Optional Shizuku stopped; wireless ADB remains available." else "Optional Shizuku stopped. No verified device-control backend.")}
    }
    init{
        Shizuku.addRequestPermissionResultListener(permissionListener)
        Shizuku.addBinderReceivedListener(binderListener)
        Shizuku.addBinderDeadListener(deadListener)
    }
    fun installed():Boolean=runCatching{
        activity.packageManager.getApplicationInfo("moe.shizuku.privileged.api",PackageManager.ApplicationInfoFlags.of(0L))
        true
    }.getOrDefault(false)
    fun openManager(){
        if(closed)return
        val pkg="moe.shizuku.privileged.api"
        if(!installed()){report("Official Shizuku is not installed. Install it from its official release page first.");return}
        try{
            val target=activity.packageManager.getLaunchIntentForPackage(pkg)
                ?:Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
            activity.startActivity(target)
        }catch(_:Exception){report("Open Shizuku manually from the headset app library.")}
    }
    fun ready():Boolean=permitted()&&(LocalWirelessAdb.ready(AssistantSession.nativePermissionEpoch)||shizukuReady())
    private fun shizukuReady():Boolean=remote?.isBinderAlive==true&&runCatching{
        Shizuku.pingBinder()&&Shizuku.getUid()==2000&&Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)
    fun backend():String=when{
        !permitted()->"none"
        LocalWirelessAdb.ready(AssistantSession.nativePermissionEpoch)->"wireless_adb"
        shizukuReady()->"shizuku"
        else->"none"
    }
    fun status():String=try{
        when{
            LocalWirelessAdb.ready(AssistantSession.nativePermissionEpoch)->"Wireless ADB: Ready — verified local shell. Shizuku is not required."
            LocalWirelessAdb.paired(AssistantSession.nativePermissionEpoch)->"Wireless ADB: paired, not connected. Open Wireless ADB pairing and enter the connection port."
            !installed()&&!Shizuku.pingBinder()->"No active wireless ADB connection. Use Wireless ADB pairing. Shizuku is an optional fallback."
            !Shizuku.pingBinder()->"No active wireless ADB connection. Use Wireless ADB pairing. Optional Shizuku service is not running."
            Shizuku.getUid()!=2000->"Only the ADB-shell Shizuku backend is supported. Root is not used."
            Shizuku.getVersion()<13->"Shizuku API 13 or newer is required."
            awaitingPermission->"Waiting for your Shizuku permission decision."
            Shizuku.checkSelfPermission()!=PackageManager.PERMISSION_GRANTED->"Shizuku is running. Grant Quest Assistant permission."
            shizukuReady()->"Ready — restricted Shizuku app control is connected for this foreground panel."
            connecting->"Connecting to the local restricted service."
            else->"Shizuku is available. The restricted service is not connected."
        }
    }catch(_:Exception){"Shizuku status is unavailable."}
    fun connect(){
        if(closed||!permitted()){report("Enable Shizuku app control in session permissions first.");return}
        wanted=true
        connectInternal(true)
    }
    fun onResume(){
        if(!closed&&wanted&&permitted())connectInternal(false)
    }
    fun onPause(){releaseTransport()}
    private fun connectInternal(requestGrant:Boolean){
        if(closed||!wanted||!permitted())return
        try{
            if(!Shizuku.pingBinder()||Shizuku.getUid()!=2000||Shizuku.getVersion()<13){report(status());return}
            if(Shizuku.checkSelfPermission()!=PackageManager.PERMISSION_GRANTED){
                if(requestGrant&&!awaitingPermission){
                    awaitingPermission=true
                    try{Shizuku.requestPermission(603)}
                    catch(e:Exception){awaitingPermission=false;throw e}
                    report("Grant Quest Assistant permission in Shizuku, then return. Connection continues automatically.")
                }else report(status())
                return
            }
            if(shizukuReady()||connecting){report(status());return}
            awaitingPermission=false
            releaseTransport()
            val ticket=epoch.incrementAndGet()
            val serviceArgs=Shizuku.UserServiceArgs(ComponentName(activity,QuestShellService::class.java))
                .tag("quest-stop-"+UUID.randomUUID().toString()).processNameSuffix("quest_stop").daemon(false).version(7)
            val conn=object:ServiceConnection{
                override fun onServiceConnected(name:ComponentName?,binder:IBinder?){
                    ui.post{
                        if(closed||epoch.get()!=ticket||!permitted()||binder==null){return@post}
                        // Check backend identity and caller ownership before enabling the model tool.
                        worker.execute{
                            val ok=runCatching{invoke(binder,QuestShellService.CHECK,null)==0}.getOrDefault(false)
                            ui.post{
                                if(closed||epoch.get()!=ticket)return@post
                                connecting=false
                                if(ok&&permitted()){remote=binder;report("Restricted ADB-shell app control ready.")}
                                else{wanted=false;releaseTransport();report("Shizuku service identity check failed. Elevated tools remain disabled.")}
                            }
                        }
                    }
                }
                override fun onServiceDisconnected(name:ComponentName?){
                    ui.post{if(epoch.get()==ticket){releaseTransport();report("Shizuku disconnected. Elevated tools disabled.")}}
                }
            }
            connection=conn;args=serviceArgs;connecting=true
            Shizuku.bindUserService(serviceArgs,conn)
            report("Connecting to restricted Shizuku service…")
            ui.postDelayed({
                if(epoch.get()==ticket&&connecting){wanted=false;releaseTransport();report("Shizuku service connection timed out. Normal tools remain available.")}
            },15_000)
        }catch(_:Exception){wanted=false;awaitingPermission=false;releaseTransport();report("Shizuku connection failed. Normal tools remain available.")}
    }
    fun disconnect(){wanted=false;awaitingPermission=false;releaseTransport()}
    private fun releaseTransport(){
        epoch.incrementAndGet();remote=null;connecting=false
        val a=args;val c=connection;args=null;connection=null
        if(a!=null)runCatching{Shizuku.unbindUserService(a,c,true)}
    }
    fun destroy(){
        closed=true;disconnect()
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        Shizuku.removeBinderReceivedListener(binderListener)
        Shizuku.removeBinderDeadListener(deadListener)
        worker.shutdown();ui.removeCallbacksAndMessages(null)
    }
    private fun invoke(binder:IBinder,code:Int,name:String?):Int{
        val request=Parcel.obtain();val reply=Parcel.obtain()
        try{
            request.writeInterfaceToken(QuestShellService.DESCRIPTOR)
            if(name!=null)request.writeString(name)
            if(!binder.transact(code,request,reply,0))error("Unsupported service transaction")
            reply.readException();return reply.readInt()
        }finally{request.recycle();reply.recycle()}
    }
    fun forceStop(target:String,cancelled:AtomicBoolean,complete:(ActionResult)->Unit){
        val currentEpoch=AssistantSession.nativePermissionEpoch
        if(permitted()&&LocalWirelessAdb.ready(currentEpoch)){
            if(!ShellAppPolicy.allowedName(target)||cancelled.get()){
                complete(ActionResult("rejected","Invalid or cancelled target."));return
            }
            worker.execute{
                val result=if(cancelled.get()||!LocalWirelessAdb.ready(currentEpoch))ActionResult("cancelled","Wireless authorization ended.")
                    else LocalWirelessAdb.forceStop(target,currentEpoch,cancelled)
                ui.post{complete(result)}
            }
            return
        }
        val binder=remote
        val ticket=epoch.get()
        if(!permitted()||!ready()||binder==null||!ShellAppPolicy.allowedName(target)||cancelled.get()){
            complete(ActionResult("unavailable","The restricted shell service or permission is not available."));return
        }
        worker.execute{
            val result=if(epoch.get()!=ticket||cancelled.get()||!ready())
                ActionResult("cancelled","Shell permission ended before dispatch.")
            else try{
                when(invoke(binder,QuestShellService.FORCE_STOP,target)){
                    0->ActionResult("executed","The Android force-stop command completed for "+target+". The window disappearance is not independently verified.")
                    1->ActionResult("rejected","System, protected, non-primary-user or non-launchable packages cannot be force-stopped.")
                    2->ActionResult("unavailable","The target could not be verified by the shell service.")
                    3->ActionResult("failed","The shell command failed or Horizon OS rejected it. No fallback was attempted.")
                    else->ActionResult("unconfirmed","The force-stop result was not confirmed. Check the headset before retrying.")
                }
            }catch(_:Exception){ActionResult("unconfirmed","The shell service disconnected or rejected the transaction. Check the app before retrying.")}
            ui.post{complete(result)}
        }
    }
}
