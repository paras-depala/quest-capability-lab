package dev.quest.assistant

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** The only commands for a panel. IDs and dimensions must come from a validated live target. */
internal object WindowTransport {
    const val MAX_SNAPSHOT_BYTES=256*1024
    const val SNAPSHOT_COMMAND="dumpsys volumetric_window"
    private val uuid=Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
    private val fields=listOf("volumetricWindowToken","windowContainerToken","windowSize","bounds",
        "crop","creatorUid","active","visible","wmTaskVisible","effectivelyVisible","drawn",
        "layerType","hosted","topImmersive").map{"      $it:"}+
        listOf("         taskId=","         topActivity=")

    fun validWindowId(id:String)=id.length==36&&uuid.matches(id)

    fun resizeCommand(id:String,width:Int,height:Int):String? {
        if(!validWindowId(id)||width !in 320..4096||height !in 300..3072)return null
        return "cmd volumetric_window set size $id $width $height"
    }

    // Drop unrelated sections and app data before the dump leaves the transport. Keep
    // records separate, including non-activity windows without a task or container.
    fun snapshot(raw:String):String? {
        if(!raw.endsWith('\n')||raw.length>MAX_SNAPSHOT_BYTES||raw.toByteArray().size>MAX_SNAPSHOT_BYTES||
            '\u0000' in raw||'\ufffd' in raw)return null
        val result=StringBuilder()
        var inside=false
        for(line in raw.lineSequence()){
            when {
                // dumpsys may also report timeouts in stdout after a partial result.
                line.startsWith("*** SERVICE ")&&line.contains("DUMP TIMEOUT")->return null
                line=="    VolumetricWindow {" -> {
                    if(inside)return null
                    inside=true
                    result.appendLine(line)
                }
                inside&&line=="    }" -> {
                    inside=false
                    result.appendLine(line)
                }
                inside&&fields.any{line.startsWith(it)} -> result.appendLine(line)
            }
        }
        return if(inside||result.isEmpty())null else result.toString()
    }
}

/** Owned by one grant and serialized with its revocation. A read after dispatch is
 * verification only, even when the shell acknowledgment was lost. */
internal class WindowPermit {
    // Identity matters. A newer read invalidates a pending dispatch even
    // when its filtered window list contains exactly the same text.
    class Snapshot(val text:String)
    private var latest:Snapshot?=null
    private val spent=WeakHashMap<AtomicBoolean,Boolean>()
    private var version=0L
    private var owner:AtomicBoolean?=null
    private var ids=emptySet<String>()
    private var observed=0L

    fun beginRead():Long {
        latest=null
        owner=null
        ids=emptySet()
        return ++version
    }
    fun finishRead(ticket:Long,request:AtomicBoolean,panels:Set<String>,now:Long,filtered:String?=null){
        if(ticket!=version||request.get()||request in spent)return
        owner=request
        ids=panels
        latest=filtered?.let(::Snapshot)
        observed=now
    }
    private fun live(request:AtomicBoolean,now:Long)=
        owner===request&&!request.get()&&now-observed in 0L..2000L

    fun ticket(request:AtomicBoolean,id:String,now:Long):Long? =
        version.takeIf{live(request,now)&&id in ids}

    fun snapshot(request:AtomicBoolean,now:Long):Snapshot? = latest?.takeIf{live(request,now)}

    fun consume(ticket:Long,request:AtomicBoolean,id:String,now:Long):Boolean {
        if(ticket!=this.ticket(request,id,now))return false
        return spend(request)
    }
    fun consume(snapshot:Snapshot,request:AtomicBoolean,now:Long):Boolean {
        if(snapshot!==this.snapshot(request,now))return false
        return spend(request)
    }
    private fun spend(request:AtomicBoolean):Boolean {
        spent[request]=true
        latest=null
        owner=null
        ids=emptySet()
        return true
    }
}

/** Bounded shell-v2 framing. Only a window dump can use the larger frame and output budget. */
internal class ShellV2Result(private val windowDump:Boolean=false){
    private var pending=byteArrayOf()
    private val out=ByteArrayOutputStream()
    private val outputLimit=if(windowDump)WindowTransport.MAX_SNAPSHOT_BYTES else 8192
    private val frameLimit=if(windowDump)65536 else 32768
    // One WRTE can complete an earlier frame and contain several more, including exit.
    private val packetLimit=if(windowDump)outputLimit+frameLimit+5 else 65536
    var stderr=false
        private set
    var exit:Int?=null
        private set
    fun stdout()=out.toByteArray().toString(Charsets.UTF_8)
    fun accept(bytes:ByteArray){
        if(bytes.size>packetLimit-pending.size)throw IOException("Shell result too large")
        pending+=bytes
        var offset=0
        while(pending.size-offset>=5){
            val kind=pending[offset].toInt() and 255
            val size=ByteBuffer.wrap(pending,offset+1,4).order(ByteOrder.LITTLE_ENDIAN).int
            if(size !in 0..frameLimit)throw IOException("Invalid shell result")
            if(pending.size-offset<5+size)break
            if(exit!=null)throw IOException("Output after exit")
            when(kind){
                1->{if(out.size()+size>outputLimit)throw IOException("Output too large");out.write(pending,offset+5,size)}
                2->if(size>0)stderr=true
                3->{if(size!=1)throw IOException("Invalid exit status");exit=pending[offset+5].toInt() and 255}
                else->throw IOException("Unexpected shell channel")
            }
            offset+=5+size
        }
        pending=pending.copyOfRange(offset,pending.size)
        if(exit!=null&&pending.isNotEmpty())throw IOException("Unexpected trailing data")
    }
}
