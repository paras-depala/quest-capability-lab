package dev.quest.assistant

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Bounded shell-v2 framing. A missing exit status never implies success. */
internal class ShellV2Result{
    private var pending=byteArrayOf()
    private val out=ByteArrayOutputStream()
    var exit:Int?=null
        private set
    fun stdout()=out.toByteArray().toString(Charsets.UTF_8)
    fun accept(bytes:ByteArray){
        if(bytes.size+pending.size>65536)throw IOException("Shell result too large")
        pending+=bytes
        var offset=0
        while(pending.size-offset>=5){
            val kind=pending[offset].toInt() and 255
            val size=ByteBuffer.wrap(pending,offset+1,4).order(ByteOrder.LITTLE_ENDIAN).int
            if(size !in 0..32768)throw IOException("Invalid shell result")
            if(pending.size-offset<5+size)break
            if(exit!=null)throw IOException("Output after exit")
            when(kind){
                1->{if(out.size()+size>8192)throw IOException("Output too large");out.write(pending,offset+5,size)}
                2->Unit
                3->{if(size!=1)throw IOException("Invalid exit status");exit=pending[offset+5].toInt() and 255}
                else->throw IOException("Unexpected shell channel")
            }
            offset+=5+size
        }
        pending=pending.copyOfRange(offset,pending.size)
        if(exit!=null&&pending.isNotEmpty())throw IOException("Unexpected trailing data")
    }
}
