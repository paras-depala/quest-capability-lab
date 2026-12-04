package dev.quest.assistant
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
class ShellV2ResultTest{
    private fun packet(id:Int,bytes:ByteArray)=ByteBuffer.allocate(5+bytes.size).order(ByteOrder.LITTLE_ENDIAN).put(id.toByte()).putInt(bytes.size).put(bytes).array()
    @Test fun fragmentedOutputAndExit(){
        val frame=packet(1,"2000\n".toByteArray())+packet(3,byteArrayOf(0))
        val result=ShellV2Result()
        result.accept(frame.copyOfRange(0,3));assertNull(result.exit)
        result.accept(frame.copyOfRange(3,frame.size));assertEquals("2000\n",result.stdout());assertEquals(0,result.exit)
    }
    @Test fun nonzeroExitAndMissingExit(){
        val result=ShellV2Result();result.accept(packet(2,"error".toByteArray()));assertNull(result.exit)
        result.accept(packet(3,byteArrayOf(1)));assertEquals(1,result.exit)
    }
    @Test(expected=java.io.IOException::class) fun invalidLength(){
        ShellV2Result().accept(byteArrayOf(1, -1, -1, -1, -1))
    }
}
