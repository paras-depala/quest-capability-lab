package dev.quest.assistant

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import java.net.InetAddress
import java.net.NetworkInterface

/** Only discover advertised wireless-ADB service types. Never contact a
 * discovered network address, scan ports, log device identifiers or retrieve
 * Android's pairing secret. Actual transport remains fixed to 127.0.0.1. */
internal object AdbDiscoveryPolicy {
    const val PAIRING="_adb-tls-pairing._tcp"
    const val CONNECT="_adb-tls-connect._tcp"
    fun matchesType(expected:String,actual:String?)=
        actual?.trimEnd('.')?.equals(expected,ignoreCase=true)==true
    fun localPort(port:Int,addresses:Collection<InetAddress>,local:Collection<InetAddress>):Int? =
        port.takeIf{it in 1..65535&&addresses.any{address->
            !address.isAnyLocalAddress&&!address.isMulticastAddress&&local.any{it==address}
        }}
    fun uniquePort(ports:Collection<Int>):Int?=ports.filter{it in 1..65535}.distinct().singleOrNull()
}
internal data class AdbDiscoveredPorts(val pairing:Int?=null,val connection:Int?=null,val active:Boolean=false)
internal class LocalAdbDiscovery(context:Context,private val update:(AdbDiscoveredPorts)->Unit){
    private val manager=context.getSystemService(NsdManager::class.java)
    private val ui=Handler(Looper.getMainLooper())
    private val executor=context.mainExecutor
    private var epoch=0L
    private var active=false
    private val listeners=mutableMapOf<String,NsdManager.DiscoveryListener>()
    private data class Key(val type:String,val name:String,val network:android.net.Network?)
    private val callbacks=mutableMapOf<Key,NsdManager.ServiceInfoCallback>()
    private val ports=mutableMapOf<Key,Int>()
    private val timeout=Runnable{stop();update(AdbDiscoveredPorts())}

    fun start(){
        stop()
        val nsd=manager?:run{update(AdbDiscoveredPorts());return}
        active=true;val ticket=epoch
        for(type in listOf(AdbDiscoveryPolicy.PAIRING,AdbDiscoveryPolicy.CONNECT)){
            val listener=object:NsdManager.DiscoveryListener{
                override fun onDiscoveryStarted(serviceType:String){
                    ui.post{if(!active||ticket!=epoch||listeners[type]!==this)runCatching{nsd.stopServiceDiscovery(this)}}
                }
                override fun onDiscoveryStopped(serviceType:String)=Unit
                override fun onStartDiscoveryFailed(serviceType:String,errorCode:Int){
                    ui.post{if(active&&ticket==epoch&&listeners[type]===this){listeners.remove(type);publish()}}
                }
                override fun onStopDiscoveryFailed(serviceType:String,errorCode:Int)=Unit
                override fun onServiceFound(service:NsdServiceInfo){
                    ui.post{if(active&&ticket==epoch&&listeners[type]===this)track(type,service,ticket)}
                }
                override fun onServiceLost(service:NsdServiceInfo){
                    ui.post{if(active&&ticket==epoch&&listeners[type]===this){
                        val key=Key(type,service.serviceName,service.network)
                        remove(key);publish()
                    }}
                }
            }
            listeners[type]=listener
            try{nsd.discoverServices(type,NsdManager.PROTOCOL_DNS_SD,listener)}
            catch(_:Exception){listeners.remove(type)}
        }
        publish()
        ui.postDelayed(timeout,180_000L)
    }

    private fun localAddresses():List<InetAddress> = runCatching{
        val interfaces=NetworkInterface.getNetworkInterfaces()?:return@runCatching emptyList<InetAddress>()
        val result=mutableListOf<InetAddress>()
        while(interfaces.hasMoreElements()){
            val addresses=interfaces.nextElement().inetAddresses
            while(addresses.hasMoreElements())result.add(addresses.nextElement())
        }
        result
    }.getOrDefault(emptyList())

    private fun track(type:String,service:NsdServiceInfo,ticket:Long){
        val nsd=manager?:return
        if(!AdbDiscoveryPolicy.matchesType(type,service.serviceType))return
        val key=Key(type,service.serviceName,service.network)
        if(callbacks.containsKey(key)||callbacks.size>=24)return
        val callback=object:NsdManager.ServiceInfoCallback{
            private fun current()=active&&ticket==epoch&&callbacks[key]===this
            override fun onServiceUpdated(info:NsdServiceInfo){
                if(!current())return
                val port=if(AdbDiscoveryPolicy.matchesType(type,info.serviceType))
                    AdbDiscoveryPolicy.localPort(info.port,info.hostAddresses,localAddresses()) else null
                if(port==null)ports.remove(key) else ports[key]=port
                publish()
            }
            override fun onServiceLost(){if(current()){ports.remove(key);publish()}}
            override fun onServiceInfoCallbackRegistrationFailed(errorCode:Int){
                if(current()){callbacks.remove(key);ports.remove(key);publish()}
            }
            override fun onServiceInfoCallbackUnregistered(){
                if(current()){callbacks.remove(key);ports.remove(key);publish()}
            }
        }
        callbacks[key]=callback
        try{nsd.registerServiceInfoCallback(service,executor,callback)}
        catch(_:Exception){callbacks.remove(key);ports.remove(key);publish()}
    }

    private fun remove(key:Key){
        val cb=callbacks.remove(key)
        ports.remove(key)
        if(cb!=null)runCatching{manager?.unregisterServiceInfoCallback(cb)}
    }
    private fun publish(){
        if(!active)return
        update(AdbDiscoveredPorts(
            AdbDiscoveryPolicy.uniquePort(ports.filterKeys{it.type==AdbDiscoveryPolicy.PAIRING}.values),
            AdbDiscoveryPolicy.uniquePort(ports.filterKeys{it.type==AdbDiscoveryPolicy.CONNECT}.values),
            listeners.isNotEmpty()))
    }
    fun stop(){
        active=false;epoch++;ui.removeCallbacks(timeout)
        val oldListeners=listeners.values.toList();listeners.clear()
        val oldCallbacks=callbacks.values.toList();callbacks.clear();ports.clear()
        oldListeners.forEach{runCatching{manager?.stopServiceDiscovery(it)}}
        oldCallbacks.forEach{runCatching{manager?.unregisterServiceInfoCallback(it)}}
    }
}
