package dev.quest.assistant

import android.view.accessibility.AccessibilityWindowInfo as Window
import dev.quest.assistant.YouTubeWindowAccess.Panel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YouTubeWindowAccessTest {
    private val vr = Panel(10, "com.google.android.apps.youtube.vr.oculus")
    private val rosie = Panel(11, "dev.quest.assistant")
    private val home = Panel(12, "com.oculus.vrshell", system = true, type = Window.TYPE_SYSTEM)
    private fun select(active: Panel?, vararg panels: Panel) = YouTubeWindowAccess.select(active, panels.toList())

    @Test fun exactActiveVrAlsoWorksWithoutInteractiveWindowInventory() {
        assertEquals(10, select(vr))
        assertEquals(10, select(vr, vr.copy(active = true)))
        assertNull(select(rosie))
        assertNull(select(vr.copy(pkg = "com.google.android.youtube")))
        assertNull(select(vr.copy(safe = false)))
    }

    @Test fun splitViewPermitsOnlyRosieOrTrustedQuestOwners() {
        for (panel in listOf(rosie, home, home.copy(pkg = "com.oculus.systemux"),
            home.copy(metadata = "com.oculus.vrshell/HomeActivity android.widget.FrameLayout"))) {
            assertEquals(10, select(panel, panel.copy(active = true), vr))
        }
        for (other in listOf(home.copy(system = false), rosie.copy(pkg = "com.android.settings"),
            rosie.copy(pkg = "com.stremio.twod"), rosie.copy(pkg = "com.oculus.other"))) {
            assertNull(select(other, other, vr))
            assertNull(select(vr, vr, other.copy(focused = true)))
        }
    }

    @Test fun missingActiveRequiresExactlyOneVerifiedFocusOwner() {
        assertEquals(10, select(null, vr.copy(focused = true)))
        assertEquals(10, select(null, home.copy(focused = true), vr))
        assertEquals(10, select(null, vr, rosie.copy(focused = true)))
        assertNull(select(null, vr, home))
        assertNull(select(null, vr.copy(focused = true), home.copy(focused = true)))
        assertNull(select(null, vr.copy(active = true), home.copy(focused = true)))
    }

    @Test fun protectedOrAmbiguousWindowsNeverProduceATarget() {
        for (hint in listOf("Quest Settings", "PermissionsActivity", "com.oculus.KeyboardActivity",
            "android.app.AlertDialog", "PopupWindow", "IME", "AccountPicker")) {
            assertNull(select(home, home.copy(metadata = hint), vr))
            assertNull(select(rosie, rosie, vr.copy(metadata = hint)))
        }
        assertNull(select(vr, vr, home.copy(type = Window.TYPE_INPUT_METHOD)))
        assertNull(select(home, home, vr.copy(type = Window.TYPE_SYSTEM)))
        assertNull(select(home, home, vr.copy(safe = false)))
        assertNull(select(home, home, vr, vr.copy(id = 20)))
        assertNull(select(vr, vr, vr.copy(id = 20)))
    }

    @Test fun staleOrConflictingOwnersAreRejected() {
        assertNull(select(vr.copy(id = -1)))
        assertNull(select(vr.copy(id = Int.MAX_VALUE)))
        assertNull(select(vr, vr.copy(id = 20)))
        assertNull(select(rosie, home.copy(id = rosie.id), vr))
        assertNull(select(rosie, rosie, vr.copy(id = rosie.id)))
        assertNull(select(home, home, vr.copy(active = true)))
    }

    @Test fun focusedPrivateRoomDisplayCanOwnTheVisibleVrPanel() {
        val live=YouTubeWindowAccess.RoomPanel(36,191)
        val scene=rosie.copy(id=191,type=-1,display=36,focused=true,active=true,room=live)
        val active=rosie.copy(id=191)
        assertEquals(10,select(active,scene,vr))
        assertEquals(10,select(null,scene,vr))
        assertNull(select(active,scene,vr.copy(type=-1)))
        assertNull(select(active,scene,vr,vr.copy(id=13)))
        assertNull(select(active,scene,vr,home.copy(type=Window.TYPE_INPUT_METHOD)))
    }

    @Test fun undefinedTypeRequiresTheExactLiveRoomOwner() {
        val scene=rosie.copy(type=-1,display=36,active=true,focused=true,
            room=YouTubeWindowAccess.RoomPanel(36,rosie.id))
        for(bad in listOf(scene.copy(room=null),scene.copy(display=0),scene.copy(display=37),
            scene.copy(room=YouTubeWindowAccess.RoomPanel(36,15)),scene.copy(active=false,focused=false),
            scene.copy(type=Window.TYPE_SYSTEM),scene.copy(pkg=home.pkg,system=true),
            scene.copy(pkg=vr.pkg),scene.copy(metadata="Permission dialogue"),scene.copy(safe=false))){
            assertNull(select(rosie,bad,vr))
        }
    }
}
