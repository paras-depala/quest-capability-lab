package dev.quest.assistant

import android.os.SystemClock
import io.github.muntashirakon.adb.PairingConnectionCtx
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.conscrypt.Conscrypt
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/** Private, local-only wireless debugging transport. No generic shell API is exposed to callers. */
internal object LocalWirelessAdb {
    private const val HOST="127.0.0.1"
    private data class Identity(val key:KeyPair,val cert:X509Certificate)
    private data class Grant(val identity:Identity,val epoch:Long,val port:Int?){
        // copy() deliberately drops all prior window observations on reconnect or rebind.
        val panels=WindowPermit()
    }
    @Volatile private var grant:Grant?=null
    private val lock=Any()
    private var generation=0L
    private fun freshIdentity():Identity {
        val key=KeyPairGenerator.getInstance("RSA").apply{initialize(2048)}.generateKeyPair()
        val subject=X500Name("CN=Quest Assistant")
        val now=System.currentTimeMillis()
        val builder=JcaX509v3CertificateBuilder(subject,BigInteger(128,SecureRandom()).abs().add(BigInteger.ONE),
            Date(now-60_000),Date(now+86_400_000L),subject,key.public)
        val certificate=JcaX509CertificateConverter().getCertificate(builder.build(
            JcaContentSignerBuilder("SHA256withRSA").build(key.private)))
        return Identity(key,certificate)
    }
    fun paired(epoch:Long)=grant?.epoch==epoch
    fun ready(epoch:Long)=grant?.let{it.epoch==epoch&&it.port!=null}==true
    fun disconnect(){
        synchronized(lock){generation++;grant=null}
    }
    fun rebindEpoch(previous:Long,next:Long){
        synchronized(lock){
            generation++
            grant=grant?.takeIf{it.epoch==previous}?.copy(epoch=next)
        }
    }
    fun pair(port:Int,code:CharArray,epoch:Long,cancelled:AtomicBoolean):Boolean {
        require(port in 1..65535&&code.size==6&&code.all{it in '0'..'9'})
        val ticket=synchronized(lock){++generation;grant=null;generation}
        try{
            val identity=try{freshIdentity()}catch(e:Exception){throw AdbSetupFailure("RSA_IDENTITY",e)}catch(e:LinkageError){throw AdbSetupFailure("RSA_IDENTITY",e)}
            if(cancelled.get())return false
            val bytes=ByteArray(code.size){code[it].code.toByte()}
            try{
                val pairing=try{PairingConnectionCtx(HOST,port,bytes,identity.key.private,identity.cert,"Quest Assistant")}
                    catch(e:Exception){throw AdbSetupFailure("PAIRING_TLS_INIT",e)}
                    catch(e:LinkageError){throw AdbSetupFailure("PAIRING_TLS_INIT",e)}
                pairing.use{
                    try{it.start()}
                    catch(e:Exception){throw AdbSetupFailure(it.diagnosticStage,e)}
                    catch(e:LinkageError){throw AdbSetupFailure(it.diagnosticStage,e)}
                }
            }finally{bytes.fill(0)}
            synchronized(lock){
                if(cancelled.get()||generation!=ticket)return false
                grant=Grant(identity,epoch,null)
            }
            return true
        }finally{code.fill('\u0000')}
    }
    fun connect(port:Int,epoch:Long,cancelled:AtomicBoolean):Boolean {
        require(port in 1..65535)
        val current=grant?.takeIf{it.epoch==epoch}?:return false
        val result=execute(current,port,Operation.Check,cancelled)
        synchronized(lock){
            if(grant!==current||cancelled.get())return false
            if(result.exit==0&&result.stdout.trim()=="2000"){grant=current.copy(port=port);return true}
            return false
        }
    }
    fun forceStop(target:String,epoch:Long,cancelled:AtomicBoolean):ActionResult {
        if(!ShellAppPolicy.allowedName(target))return ActionResult("rejected","Protected or invalid target.")
        val current=grant?.takeIf{it.epoch==epoch&&it.port!=null}
            ?:return ActionResult("unavailable","Wireless ADB is not connected for this session.")
        if(cancelled.get())return ActionResult("cancelled","Stopped before dispatch.")
        return try{
            // Fresh TLS connection and shell UID verification before the fixed operation.
            val check=execute(current,current.port!!,Operation.Check,cancelled)
            if(check.exit!=0||check.stdout.trim()!="2000"||grant!==current||cancelled.get())
                return ActionResult("unavailable","ADB shell identity or session no longer valid.")
            val outcome=execute(current,current.port,Operation.Stop(target),cancelled)
            if(outcome.exit==0)ActionResult("executed","Android accepted the force-stop command for "+target+". Window disappearance is not independently verified.")
            else ActionResult("failed","Android rejected force-stop (exit "+outcome.exit+").")
        }catch(_:Exception){
            synchronized(lock){if(grant===current)grant=current.copy(port=null)}
            ActionResult("unconfirmed","Wireless debugging disconnected or the command result could not be confirmed. Check the app before retrying.")
        }
    }
    // No free-form command or permission change. Recheck ownership after the TLS handshake.
    fun setBrightness(epoch:Long,cancelled:AtomicBoolean,target:Int,unchanged:()->Boolean):Boolean {
        if(QuestBrightness.argument(target)==null)return false
        val current=grant?.takeIf{it.epoch==epoch&&it.port!=null}?:return false
        val result=panelOperation(current,cancelled,Operation.Brightness(target,unchanged))
        return result?.isBlank()==true
    }
    fun panelSnapshot(epoch:Long,cancelled:AtomicBoolean):String? {
        val current=grant?.takeIf{it.epoch==epoch&&it.port!=null}?:return null
        val ticket=synchronized(lock){
            if(grant!==current||cancelled.get())return null
            current.panels.beginRead()
        }
        val output=panelOperation(current,cancelled,Operation.Snapshot)?:return null
        val observed=SystemClock.elapsedRealtime()
        val filtered=WindowTransport.snapshot(output)?:return null
        val eligible=PanelGeometry.read(filtered).mapNotNullTo(mutableSetOf()){panel->
            val name=panel.packageName
            if((ShellAppPolicy.allowedName(name)||name=="com.google.android.apps.youtube.vr.oculus")&&
                PanelGeometry.find(filtered,name,panel.uid)==panel)panel.id else null
        }
        synchronized(lock){
            if(grant!==current||cancelled.get())return null
            current.panels.finishRead(ticket,cancelled,eligible,observed,filtered)
        }
        return filtered
    }
    /** A hidden player may have a task but no resizable panel. Bind to the
     * complete filtered snapshot, then consume that exact read at dispatch. */
    fun stopPlayer(epoch:Long,cancelled:AtomicBoolean,task:PlayerTask,revalidate:()->Boolean):Boolean {
        val current=grant?.takeIf{it.epoch==epoch&&it.port!=null}?:return false
        val snapshot=synchronized(lock){
            if(grant!==current)return false
            current.panels.snapshot(cancelled,SystemClock.elapsedRealtime())?:return false
        }
        if(!PlayerStopTransport.matches(task,snapshot.text))return false
        return panelOperation(current,cancelled,Operation.PlayerStop(task,snapshot,revalidate))?.isBlank()==true
    }
    /** Dispatch acknowledgement only. The caller checks the same panel's measured size. */
    fun resizePanel(epoch:Long,cancelled:AtomicBoolean,id:String,width:Int,height:Int):Boolean {
        if(WindowTransport.resizeCommand(id,width,height)==null)return false
        val current=grant?.takeIf{it.epoch==epoch&&it.port!=null}?:return false
        val ticket=synchronized(lock){
            if(grant!==current)return false
            current.panels.ticket(cancelled,id,SystemClock.elapsedRealtime())?:return false
        }
        return panelOperation(current,cancelled,Operation.Resize(id,width,height,ticket))!=null
    }
    private fun panelOperation(current:Grant,cancelled:AtomicBoolean,op:Operation):String? {
        if(grant!==current||cancelled.get())return null
        val port=current.port?:return null
        return try{
            val check=execute(current,port,Operation.Check,cancelled)
            if(check.exit!=0||check.stderr||check.stdout.trim()!="2000"||grant!==current||cancelled.get())return null
            val result=execute(current,port,op,cancelled)
            if(result.exit!=0||result.stderr||grant!==current||cancelled.get())null else result.stdout
        }catch(_:Exception){
            // Never expose a window identifier, command output or TLS details to the model.
            null
        }
    }
    private sealed class Operation{
        data object Check:Operation()
        data class Stop(val target:String):Operation()
        data object Snapshot:Operation()
        class PlayerStop(val task:PlayerTask,val snapshot:WindowPermit.Snapshot,val revalidate:()->Boolean):Operation()
        class Brightness(val raw:Int,val unchanged:()->Boolean):Operation()
        class Resize(val id:String,val width:Int,val height:Int,val ticket:Long):Operation()
        fun destination()=when(this){
            Check->"shell,v2,raw:id -u"
            is Stop->{require(ShellAppPolicy.allowedName(target));"shell,v2,raw:am force-stop --user 0 "+target}
            Snapshot->"shell,v2,raw:"+WindowTransport.SNAPSHOT_COMMAND
            is PlayerStop->"shell,v2,raw:am "+PlayerStopTransport.arguments(task.target).joinToString(" ")
            is Brightness->"shell,v2,raw:cmd display set-brightness "+requireNotNull(QuestBrightness.argument(raw))
            is Resize->"shell,v2,raw:"+requireNotNull(WindowTransport.resizeCommand(id,width,height))
        }
    }
    private class Outcome(val exit:Int,val stdout:String,val stderr:Boolean)
    private data class Packet(val command:Int,val arg0:Int,val arg1:Int,val payload:ByteArray)
    private fun tag(value:String)=ByteBuffer.wrap(value.toByteArray(Charsets.US_ASCII)).order(ByteOrder.LITTLE_ENDIAN).int
    private val CNXN=tag("CNXN")
    private val STLS=tag("STLS")
    private val OPEN=tag("OPEN")
    private val OKAY=tag("OKAY")
    private val WRTE=tag("WRTE")
    private val CLSE=tag("CLSE")
    private const val MAX_PACKET=1024*1024
    private fun checkLive(cancelled:AtomicBoolean,deadline:Long){
        if(cancelled.get()||SystemClock.elapsedRealtime()>deadline)throw IOException("Local ADB cancelled or timed out")
    }
    private fun write(out:DataOutputStream,cmd:Int,a:Int,b:Int,bytes:ByteArray=byteArrayOf()){
        require(bytes.size<=MAX_PACKET)
        val sum=bytes.sumOf{it.toInt() and 255}
        out.write(ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(cmd).putInt(a).putInt(b).putInt(bytes.size).putInt(sum).putInt(cmd.inv()).array())
        out.write(bytes);out.flush()
    }
    private fun read(input:DataInputStream):Packet{
        val header=ByteArray(24);input.readFully(header)
        val data=ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val cmd=data.int;val a=data.int;val b=data.int;val size=data.int;val checksum=data.int;val magic=data.int
        if(magic!=cmd.inv()||size !in 0..MAX_PACKET)throw IOException("Invalid ADB packet")
        val payload=ByteArray(size);input.readFully(payload)
        if(checksum!=0&&checksum!=payload.sumOf{it.toInt() and 255})throw IOException("ADB checksum mismatch")
        return Packet(cmd,a,b,payload)
    }
    // Wireless ADB pairs the client through PAKE and uses a self-signed daemon
    // certificate. Never use this trust policy outside the fixed loopback socket.
    private fun tls(identity:Identity):SSLContext {
        val km=object:X509ExtendedKeyManager(){
            override fun getClientAliases(type:String?,issuers:Array<out Principal>?)=arrayOf("adb")
            override fun chooseClientAlias(types:Array<out String>?,issuers:Array<out Principal>?,socket:Socket?)="adb"
            override fun getServerAliases(type:String?,issuers:Array<out Principal>?):Array<String>?=null
            override fun chooseServerAlias(type:String?,issuers:Array<out Principal>?,socket:Socket?):String?=null
            override fun getCertificateChain(alias:String?)=if(alias=="adb")arrayOf(identity.cert)else null
            override fun getPrivateKey(alias:String?):PrivateKey?=if(alias=="adb")identity.key.private else null
        }
        val trust=object:X509TrustManager{
            override fun getAcceptedIssuers()=emptyArray<X509Certificate>()
            override fun checkClientTrusted(chain:Array<out X509Certificate>?,authType:String?){throw java.security.cert.CertificateException("Client mode only")}
            @android.annotation.SuppressLint("TrustAllX509TrustManager")
            override fun checkServerTrusted(chain:Array<out X509Certificate>?,authType:String?){
                if(chain.isNullOrEmpty())throw java.security.cert.CertificateException("Missing daemon certificate")
                chain[0].checkValidity()
            }
        }
        return SSLContext.getInstance("TLSv1.3",Conscrypt.newProvider()).apply{init(arrayOf(km),arrayOf(trust),SecureRandom())}
    }
    private fun execute(current:Grant,port:Int,op:Operation,cancelled:AtomicBoolean):Outcome{
        val deadline=SystemClock.elapsedRealtime()+20_000L
        checkLive(cancelled,deadline)
        Socket().use{socket->
            socket.connect(InetSocketAddress(HOST,port),4000);socket.soTimeout=5000;socket.tcpNoDelay=true
            val input=DataInputStream(socket.getInputStream());val output=DataOutputStream(socket.getOutputStream())
            write(output,CNXN,0x01000001,MAX_PACKET,"host::features=shell_v2;\u0000".toByteArray(Charsets.US_ASCII))
            val start=read(input)
            if(start.command!=STLS)throw IOException("Wireless TLS required; legacy ADB rejected")
            write(output,STLS,0x01000000,0)
            (tls(current.identity).socketFactory.createSocket(socket,HOST,port,true) as SSLSocket).use{secure->
                secure.soTimeout=5000;secure.enabledProtocols=arrayOf("TLSv1.3");secure.startHandshake()
                val i=DataInputStream(secure.inputStream);val o=DataOutputStream(secure.outputStream)
                checkLive(cancelled,deadline)
                val cnxn=read(i)
                if(cnxn.command!=CNXN)throw IOException("Authenticated ADB connection not confirmed")
                // The grant can be revoked, replaced or rebound while TLS is connecting.
                if(op is Operation.Brightness&&!op.unchanged())throw IOException("Brightness state changed")
                // The callback may consult the UI thread. Never hold the grant
                // lock across that call. Recheck the same grant below.
                if(op is Operation.PlayerStop&&!op.revalidate())throw IOException("Player authorization ended")
                val destination=(op.destination()+"\u0000").toByteArray(Charsets.UTF_8)
                synchronized(lock){
                    checkLive(cancelled,deadline)
                    if(grant!==current)throw IOException("Local ADB session changed")
                    if(op is Operation.Resize&&
                        !current.panels.consume(op.ticket,cancelled,op.id,SystemClock.elapsedRealtime()))
                        throw IOException("Window observation expired")
                    if(op is Operation.PlayerStop&&
                        !current.panels.consume(op.snapshot,cancelled,SystemClock.elapsedRealtime()))
                        throw IOException("Player observation expired")
                    write(o,OPEN,1,0,destination)
                }
                val okay=read(i)
                if(okay.command!=OKAY||okay.arg1!=1||okay.arg0<=0)throw IOException("Shell service not opened")
                val remote=okay.arg0
                val parser=ShellV2Result(windowDump=op===Operation.Snapshot)
                while(true){
                    checkLive(cancelled,deadline)
                    val packet=read(i)
                    if(packet.arg0!=remote||packet.arg1!=1)throw IOException("Unexpected ADB stream")
                    when(packet.command){
                        WRTE->{
                            parser.accept(packet.payload)
                            write(o,OKAY,1,remote)
                            parser.exit?.let{code->
                                runCatching{write(o,CLSE,1,remote)}
                                return Outcome(code,parser.stdout(),parser.stderr)
                            }
                        }
                        CLSE->throw IOException("Shell closed before exit status")
                        else->throw IOException("Unexpected ADB packet")
                    }
                }
            }
        }
    }
}
