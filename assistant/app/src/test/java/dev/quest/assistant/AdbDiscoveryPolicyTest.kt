package dev.quest.assistant

import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test

class AdbDiscoveryPolicyTest{
    private fun ip(value:String)=InetAddress.getByName(value)
    @Test fun onlyExactAdbServiceTypes(){
        assertTrue(AdbDiscoveryPolicy.matchesType(AdbDiscoveryPolicy.PAIRING,"_adb-tls-pairing._tcp."))
        assertTrue(AdbDiscoveryPolicy.matchesType(AdbDiscoveryPolicy.CONNECT,"_ADB-TLS-CONNECT._TCP"))
        assertFalse(AdbDiscoveryPolicy.matchesType(AdbDiscoveryPolicy.PAIRING,AdbDiscoveryPolicy.CONNECT))
        assertFalse(AdbDiscoveryPolicy.matchesType(AdbDiscoveryPolicy.CONNECT,"_adb._tcp."))
    }
    @Test fun acceptsOnlyLocalAddressesAndValidPorts(){
        val local=listOf(ip("192.0.2.8"),ip("127.0.0.1"))
        assertEquals(34567,AdbDiscoveryPolicy.localPort(34567,listOf(ip("192.0.2.8")),local))
        assertNull(AdbDiscoveryPolicy.localPort(34567,listOf(ip("192.0.2.9")),local))
        assertNull(AdbDiscoveryPolicy.localPort(34567,listOf(ip("0.0.0.0")),local))
        assertNull(AdbDiscoveryPolicy.localPort(0,local,local))
        assertNull(AdbDiscoveryPolicy.localPort(65536,local,local))
    }
    @Test fun neverSelectsAmbiguousOrMissingPort(){
        assertEquals(34567,AdbDiscoveryPolicy.uniquePort(listOf(34567,34567)))
        assertNull(AdbDiscoveryPolicy.uniquePort(listOf(34567,34568)))
        assertNull(AdbDiscoveryPolicy.uniquePort(emptyList()))
        assertNull(AdbDiscoveryPolicy.uniquePort(listOf(-1,65536)))
    }
}
