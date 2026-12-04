package dev.quest.assistant

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** Process-local, main-thread-only capture state. Never stores pixels on disk.
 * One consent token, one virtual display, one reviewed image. */
internal object VisionCapture {
    private val ui=Handler(Looper.getMainLooper())
    private var serial=0L
    private data class Owner(val epoch:Long,val account:String?,val thread:String)
    private var owner:Owner?=null
    private var pending=false
    private var expires=0L
    private var image:ByteArray?=null
    private var consentIssued=false
    private val expiry=Runnable{
        if(image!=null){clear();AssistantSession.report("Screen preview expired. Capture again if needed.")}
    }
    private fun current()=Owner(AssistantSession.nativePermissionEpoch,AssistantSession.account?.id,AssistantSession.activeThreadId())
    fun begin():Long {
        clear();owner=current();pending=true;expires=SystemClock.elapsedRealtime()+120_000L
        return serial
    }
    fun active(ticket:Long)=ticket==serial&&pending&&owner==current()&&AssistantSession.policy!=null&&SystemClock.elapsedRealtime()<expires
    fun takeConsent(ticket:Long):Boolean{
        if(!active(ticket)||consentIssued)return false
        consentIssued=true
        return true
    }
    fun complete(ticket:Long,jpeg:ByteArray):Boolean {
        if(!active(ticket)||!VisionInput.valid(jpeg)){jpeg.fill(0);return false}
        pending=false;image=jpeg;expires=SystemClock.elapsedRealtime()+90_000L
        ui.postDelayed(expiry,90_000L)
        HeadsetAcceptance.note(HeadsetAcceptance.Signal.VISION_FRAME)
        AssistantSession.report("Screen captured locally. Open Vision to review it before sharing.")
        return true
    }
    fun fail(ticket:Long,message:String){
        if(ticket!=serial)return
        clear();AssistantSession.report(message)
    }
    fun frame():ByteArray? {
        if(owner!=current()||SystemClock.elapsedRealtime()>=expires){clear();return null}
        return image
    }
    fun capturing()=pending&&owner==current()&&SystemClock.elapsedRealtime()<expires
    fun clear(){
        ui.removeCallbacks(expiry);image?.fill(0);image=null;pending=false;owner=null;consentIssued=false;expires=0L;serial++
    }
}
