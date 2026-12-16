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
    @Test fun forceStopOnlyAdvertisedWithBothPermissions(){
        assertEquals(5,DeviceTools.definitions(false,true).getJSONObject(0).getJSONArray("tools").length())
        assertEquals(11,DeviceTools.definitions(true,false).getJSONObject(0).getJSONArray("tools").length())
        assertEquals(12,DeviceTools.definitions(true,true).getJSONObject(0).getJSONArray("tools").length())
        assertNull(DeviceTools.bridgeAction("force_stop_app","com.example.stremio"))
    }
}
