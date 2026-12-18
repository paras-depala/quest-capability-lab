package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class ShellAppPolicyTest{
    @Test fun allowOnlyNonProtectedPackageIdentifiers(){
        assertTrue(ShellAppPolicy.allowedName("com.example.stremio"))
        for(p in listOf("android","com.android.settings","com.oculus.vrshell","com.meta.shell","dev.quest.assistant","moe.shizuku.privileged.api","com.example.app;reboot","https://example.com","")){
            assertFalse(p,ShellAppPolicy.allowedName(p))
        }
        assertTrue(ShellAppPolicy.allowedFlags(0))
        assertFalse(ShellAppPolicy.allowedFlags(android.content.pm.ApplicationInfo.FLAG_SYSTEM))
        assertFalse(ShellAppPolicy.allowedFlags(android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))
        assertFalse(ShellAppPolicy.allowedFlags(android.content.pm.ApplicationInfo.FLAG_PERSISTENT))
    }
    @Test fun onlyAuthorizedForegroundRequestsExposeWirelessForceStop(){
        fun forceStop(apps:Boolean, connected:Boolean, background:Boolean):String? {
            val tools=DeviceTools.definitions(apps,connected,background=background)
                .getJSONObject(0).getJSONArray("tools")
            return (0 until tools.length()).map{tools.getJSONObject(it)}
                .singleOrNull{it.getString("name")=="force_stop_app"}?.getString("description")
        }
        assertTrue(requireNotNull(forceStop(true,true,false)).contains("Wireless ADB"))
        assertNull(forceStop(true,true,true))
        assertNull(forceStop(true,false,false))
        assertNull(forceStop(false,true,false))
        assertFalse(ShellAppPolicy.allowedName("rikka.shizuku.manager"))
    }

    @Test fun forceStopOnlyAdvertisedWithBothPermissions(){
        assertEquals(5,DeviceTools.definitions(false,true).getJSONObject(0).getJSONArray("tools").length())
        assertEquals(11,DeviceTools.definitions(true,false).getJSONObject(0).getJSONArray("tools").length())
        assertEquals(12,DeviceTools.definitions(true,true).getJSONObject(0).getJSONArray("tools").length())
        assertNull(DeviceTools.bridgeAction("force_stop_app","com.example.stremio"))
    }
}
