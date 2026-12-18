package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

class WindowTransportTest {
    private val id="12bc5678-89ab-cdef-1234-567890abcdef"
    private val header="    VolumetricWindow {\n"
    private val record=header+
        "      volumetricWindowToken: $id\n"+
        "      windowContainerToken: test\n"+
        "      windowSize: 1200x800\n"+
        "      bounds: [0,0][1200,800]\n"+
        "      crop: [0,0][1200,800]\n"+
        "      creatorUid: 10123\n"+
        "      active: true\n"+
        "      visible: true\n"+
        "      wmTaskVisible: true\n"+
        "      effectivelyVisible: true\n"+
        "      drawn: true\n"+
        "      layerType: QUAD\n"+
        "      hosted: false\n"+
        "      topImmersive: false\n"+
        "         taskId=24\n"+
        "         topActivity=ComponentInfo{test.app/test.app.Test}\n"+
        "    }\n"

    private fun packet(channel:Int,payload:ByteArray)=ByteBuffer.allocate(5+payload.size)
        .order(ByteOrder.LITTLE_ENDIAN).put(channel.toByte()).putInt(payload.size).put(payload).array()

    private fun rejected(block:()->Unit){
        try { block();fail("expected shell-v2 framing rejection") } catch(_:IOException) {}
    }

    @Test fun onlyFixedCommandsWithCanonicalIdAndBoundedDimensions(){
        assertEquals("dumpsys volumetric_window",WindowTransport.SNAPSHOT_COMMAND)
        assertEquals("cmd volumetric_window set size $id 2454 1611",WindowTransport.resizeCommand(id,2454,1611))
        assertNotNull(WindowTransport.resizeCommand(id,320,300))
        assertNotNull(WindowTransport.resizeCommand(id,4096,3072))
        for(bad in listOf("",id.uppercase(),id.drop(1),id.replace("-",""),id.replace('b','g'),
            " $id","$id\n","$id;id","$id 500 500","$id\u0000","1-1-1-1-1")){
            assertNull(WindowTransport.resizeCommand(bad,1200,800))
        }
        for(w in listOf(Int.MIN_VALUE,-1,0,319,4097,Int.MAX_VALUE))
            assertNull(WindowTransport.resizeCommand(id,w,800))
        for(h in listOf(Int.MIN_VALUE,-1,0,299,3073,Int.MAX_VALUE))
            assertNull(WindowTransport.resizeCommand(id,1200,h))
    }

    @Test fun snapshotPreservesOnlyWindowFieldsAndRecordBoundaries(){
        val systemWindow=header+"      active: false\n    }\n"
        val extra="      title: private\n         baseIntent=test\n         taskIdExtra=25\n"
        val raw="      visible: outside\n"+systemWindow+record.replace(header,header+extra)+
            "  Other section\n      active: unrelated\n    }\n"
        assertEquals(systemWindow+record,WindowTransport.snapshot(raw))
        assertEquals(systemWindow+record,WindowTransport.snapshot(raw.replace("\n","\r\n")))
    }

    @Test fun incompleteAmbiguousAndOverBudgetDumpsAreRejected(){
        for(raw in listOf("", "Permission Denial\n",record.dropLast(1),record+header,header+record,
            record+"*** SERVICE 'volumetric_window' DUMP TIMEOUT (10000ms) EXPIRED ***\n",
            record+"\u0000\n",record+"\ufffd\n",record+"x".repeat(WindowTransport.MAX_SNAPSHOT_BYTES)+"\n",
            record+"\u00e9".repeat(WindowTransport.MAX_SNAPSHOT_BYTES/2)+"\n"))
            assertNull(WindowTransport.snapshot(raw))
    }

    @Test fun onlyOneDispatchForASpecificTargetAndRequestEvenAfterVerificationReads(){
        val permit=WindowPermit()
        val request=AtomicBoolean()
        assertNull(permit.ticket(request,id,100))
        permit.finishRead(permit.beginRead(),request,setOf(id),100)
        val ticket=requireNotNull(permit.ticket(request,id,101))
        assertFalse(permit.consume(ticket,AtomicBoolean(),id,102))
        assertFalse(permit.consume(ticket,request,id.reversed(),103))
        assertTrue(permit.consume(ticket,request,id,104))
        assertFalse(permit.consume(ticket,request,id,105))
        permit.finishRead(permit.beginRead(),request,setOf(id),106)
        assertNull(permit.ticket(request,id,107))
        val next=AtomicBoolean()
        permit.finishRead(permit.beginRead(),next,setOf(id),108)
        assertTrue(permit.consume(requireNotNull(permit.ticket(next,id,109)),next,id,110))
    }

    @Test fun staleCancelledSupersededOrReboundRequestsCannotWrite(){
        val permit=WindowPermit()
        val request=AtomicBoolean()
        val ticket=permit.beginRead()
        permit.finishRead(ticket,request,setOf(id),1000)
        assertNull(permit.ticket(request,id,999))
        assertFalse(permit.consume(ticket,request,id,3001))
        val fresh=permit.beginRead()
        permit.finishRead(ticket,request,setOf(id),4000)
        assertNull(permit.ticket(request,id,4001))
        permit.finishRead(fresh,request,setOf(id),4000)
        assertFalse(permit.consume(ticket,request,id,4001))
        assertFalse(WindowPermit().consume(fresh,request,id,4001))
        request.set(true)
        assertFalse(permit.consume(fresh,request,id,4002))
    }

    @Test fun playerStopAndResizeShareOneObservationAndOneWrite(){
        val permit=WindowPermit()
        val request=AtomicBoolean()
        val version=permit.beginRead()
        permit.finishRead(version,request,setOf(id),100,record)
        val snapshot=requireNotNull(permit.snapshot(request,100))
        assertEquals(record,snapshot.text)
        assertFalse(permit.consume(WindowPermit.Snapshot(record),request,100))
        assertFalse(permit.consume(snapshot,AtomicBoolean(),100))
        assertFalse(WindowPermit().consume(snapshot,request,100))
        assertTrue(permit.consume(snapshot,request,2100))
        assertFalse(permit.consume(snapshot,request,2100))
        assertFalse(permit.consume(version,request,id,2100))
        permit.finishRead(permit.beginRead(),request,setOf(id),2200,record)
        assertNull(permit.snapshot(request,2201))

        val other=AtomicBoolean()
        val next=permit.beginRead()
        permit.finishRead(next,other,setOf(id),2300,record)
        val prior=requireNotNull(permit.snapshot(other,2300))
        assertTrue(permit.consume(next,other,id,2301))
        assertFalse(permit.consume(prior,other,2302))
    }

    @Test fun staleOrSupersededSnapshotsCannotDispatchAfterHandshake(){
        val permit=WindowPermit()
        val request=AtomicBoolean()
        permit.finishRead(permit.beginRead(),request,emptySet(),100,record)
        val first=requireNotNull(permit.snapshot(request,100))
        assertNull(permit.snapshot(request,99))
        assertFalse(permit.consume(first,request,2101))
        permit.finishRead(permit.beginRead(),request,emptySet(),3000,record)
        val next=requireNotNull(permit.snapshot(request,3000))
        assertFalse(permit.consume(first,request,3000))
        request.set(true)
        assertFalse(permit.consume(next,request,3001))
        assertNull(permit.snapshot(request,3001))
    }

    @Test fun stopArgumentsAreFixedAndTaskBoundForBothPlayers(){
        assertEquals(listOf("stop-app","--user","0","com.google.android.apps.youtube.vr.oculus"),
            PlayerStopTransport.arguments(CloseTarget.YOUTUBE))
        assertEquals(listOf("stop-app","--user","0","com.stremio.twod"),
            PlayerStopTransport.arguments(CloseTarget.STREMIO))
        for(target in CloseTarget.entries){
            val task=PlayerTask(target,10123,id,24)
            val raw=record.replace("volumetricWindowToken: $id",
                "volumetricWindowToken: VolumetricWindowToken { scope = 1, token = window@abc, persistableToken = $id }")
                .replace("windowContainerToken: test","windowContainerToken: WCT{RemoteToken{Task{aaa #24 type=standard}}}")
                .replace("visible: true","visible: false")
                .replace("taskId=24","taskId=24: "+target.pkg+"/.Main bounds=[0,0][1200,800] userId=0 visible=false")
                .replace("test.app/test.app.Test",target.pkg+"/.Main")
            val snapshot=requireNotNull(WindowTransport.snapshot(raw))
            assertTrue(PlayerStopTransport.matches(task,snapshot))
            assertFalse(PlayerStopTransport.matches(task,null))
            assertFalse(PlayerStopTransport.matches(task,snapshot+snapshot))
            for(other in listOf(task.copy(uid=10124),task.copy(uid=9999),task.copy(uid=110123),
                task.copy(id=id.reversed()),task.copy(id=id+";id"),task.copy(task=0),task.copy(task=25),
                task.copy(target=CloseTarget.entries.single{it!=target}))){
                assertFalse(PlayerStopTransport.matches(other,snapshot))
            }
        }
    }

    @Test fun fullSizedSnapshotFramesCanBeSplitAndCoalesced(){
        val result=ShellV2Result(windowDump=true)
        val first=packet(1,ByteArray(65536){65})
        result.accept(first.copyOfRange(0,3))
        result.accept(first.copyOfRange(3,65534))
        assertNull(result.exit)
        val last=packet(1,"end\n".toByteArray())
        result.accept(first.copyOfRange(65534,first.size)+last+packet(3,byteArrayOf(0)))
        assertEquals(0,result.exit)
        assertFalse(result.stderr)
        assertEquals("A".repeat(65536)+"end\n",result.stdout())
    }

    @Test fun largerBudgetIsReservedForTheDump(){
        val large=packet(1,ByteArray(65536))
        rejected { ShellV2Result().accept(packet(1,ByteArray(8193))) }
        rejected { ShellV2Result().accept(large) }
        rejected { ShellV2Result(windowDump=true).accept(packet(1,ByteArray(65537))) }
        val result=ShellV2Result(windowDump=true)
        repeat(4){ result.accept(large) }
        assertEquals(WindowTransport.MAX_SNAPSHOT_BYTES,result.stdout().length)
        rejected { result.accept(packet(1,byteArrayOf(0))) }
    }

    @Test fun stderrAndIncompleteFramesCannotImplySuccess(){
        val result=ShellV2Result(windowDump=true)
        result.accept(packet(1,record.toByteArray())+packet(2,"denied".toByteArray()))
        assertTrue(result.stderr)
        assertEquals(record,result.stdout())
        assertNull(result.exit)
        val exit=packet(3,byteArrayOf(0))
        result.accept(exit.dropLast(1).toByteArray())
        assertNull(result.exit)
        rejected { result.accept(byteArrayOf(0,1)) }
    }
}
