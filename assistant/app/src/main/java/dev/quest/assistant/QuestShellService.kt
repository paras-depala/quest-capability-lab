package dev.quest.assistant

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import java.util.concurrent.TimeUnit

/**
 * Shizuku UserService running as the user's explicitly authorized ADB shell.
 * It is not an exported Android service. There is no root mode, arbitrary
 * command, arbitrary user ID, file access, input injection, or generic IPC.
 */
class QuestShellService(private val context:Context):Binder(){
    private val ownerPackage="dev.quest.assistant"
    private val ownerUid=try{
        context.packageManager.getApplicationInfo(ownerPackage,PackageManager.ApplicationInfoFlags.of(0L)).uid
    }catch(_:Exception){-1}
    companion object {
        internal const val DESCRIPTOR="dev.quest.assistant.shell.v1"
        internal const val CHECK=IBinder.FIRST_CALL_TRANSACTION
        internal const val FORCE_STOP=IBinder.FIRST_CALL_TRANSACTION+1
        private const val DESTROY=16777115
    }
    override fun onTransact(code:Int,data:Parcel,reply:Parcel?,flags:Int):Boolean {
        if(code==INTERFACE_TRANSACTION){reply?.writeString(DESCRIPTOR);return true}
        if(code==DESTROY){
            if(Binder.getCallingUid()==2000||Binder.getCallingUid()==ownerUid)kotlin.system.exitProcess(0)
            throw SecurityException("Unauthorized service shutdown")
        }
        if(code!=CHECK&&code!=FORCE_STOP)return super.onTransact(code,data,reply,flags)
        data.enforceInterface(DESCRIPTOR)
        val caller=Binder.getCallingUid()
        if(Process.myUid()!=2000||ownerUid<10000||caller!=ownerUid)
            throw SecurityException("Only the owning app and ADB shell backend are permitted")
        val status=if(code==CHECK){data.enforceNoDataAvail();0}else{
            val name=data.readString().orEmpty()
            data.enforceNoDataAvail()
            val token=Binder.clearCallingIdentity()
            try{stopPackage(name)}finally{Binder.restoreCallingIdentity(token)}
        }
        reply?.writeNoException();reply?.writeInt(status);return true
    }
    private fun stopPackage(name:String):Int {
        if(!ShellAppPolicy.allowedName(name)||name==ownerPackage)return 1
        val user=ownerUid/100000
        // The initial pilot is restricted to the primary headset user.
        if(user!=0)return 1
        val pm=context.packageManager
        val info=try{pm.getApplicationInfo(name,PackageManager.ApplicationInfoFlags.of(0L))}catch(_:Exception){return 2}
        if(info.packageName!=name||!info.enabled||info.uid<10000||info.uid/100000!=user||!ShellAppPolicy.allowedFlags(info.flags))return 1
        val launchable=InstalledAppSearch.categories.any{category->
            try{pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category).setPackage(name),PackageManager.ResolveInfoFlags.of(0L))
                .any{it.activityInfo?.let{a->a.packageName==name&&a.exported&&a.enabled}==true}}catch(_:Exception){false}
        }
        if(!launchable)return 1
        var process:java.lang.Process?=null
        return try{
            // The executable, operation and user are fixed. The only variable
            // is the exact validated, non-system, installed package name.
            process=ProcessBuilder("/system/bin/am","force-stop","--user","0",name)
                .redirectErrorStream(true).start()
            if(!process.waitFor(7,TimeUnit.SECONDS)){process.destroyForcibly();4}
            else{
                val bytes=process.inputStream.use{it.readNBytes(4096)}
                val output=String(bytes,Charsets.UTF_8)
                if(process.exitValue()!=0||output.contains("Error",true)||output.contains("Exception",true)||output.contains("Permission Denial",true))3 else 0
            }
        }catch(_:Exception){3}
        finally{process?.let{if(it.isAlive)it.destroyForcibly()}}
    }
}
