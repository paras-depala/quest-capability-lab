package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class MediaWindowCloseTest {
    private val youtube = CloseTarget.YOUTUBE
    private val stremio = CloseTarget.STREMIO

    @Test fun shellControlMustIdentifyTheRequestedWindow() {
        assertTrue(youtube.button(listOf("Close YouTube VR"), true, emptyList(), ""))
        assertTrue(stremio.button(listOf("Close Stremio 2D window"), true, emptyList(), ""))
        assertTrue(youtube.button(listOf("×"), true, listOf("YouTube"), "com.oculus.vrshell:id/window_close"))
        assertFalse(youtube.button(listOf("×"), true, emptyList(), "window_close"))
        assertFalse(youtube.button(listOf("Close"), true, listOf("YouTube"), "close_video"))
        assertFalse(youtube.button(listOf("Close"), true, listOf("YouTube", "Stremio"), "window_close"))
        assertFalse(youtube.button(listOf("Close Stremio"), true, listOf("YouTube"), "close_window"))
        for (label in listOf("Close YouTube Music", "Close YouTube and Stremio", "Close all", "Buy", "Sign in"))
            assertFalse(youtube.button(listOf(label), true, emptyList(), ""))
    }

    @Test fun playerAndDialogControlsCannotStandInForAppClose() {
        assertTrue(stremio.button(listOf("Quit app"), false, emptyList(), "com.stremio.twod:id/quit_app"))
        assertFalse(stremio.button(listOf("Close"), false, emptyList(), "close_button"))
        assertFalse(youtube.button(listOf("Close YouTube"), false, emptyList(), "video_title"))
        assertFalse(stremio.button(listOf("Close app", "Buy"), false, emptyList(), "close_app"))
        assertTrue(youtube.rootTitle(youtube.pkg + "/.MainActivity"))
        assertTrue(stremio.rootTitle("Stremio 2D"))
        assertFalse(stremio.rootTitle(youtube.pkg + "/.MainActivity"))
        assertFalse(stremio.rootTitle(stremio.pkg + "/.PaymentDialog"))
        assertFalse(youtube.rootTitle("Close video"))
    }

    @Test fun protectedYouTubeNeverUsesForceStop() {
        assertEquals("com.stremio.twod", stremio.pkg)
        assertEquals("com.google.android.apps.youtube.vr.oculus", youtube.pkg)
        for (elevated in listOf(false, true)) for (approved in listOf(false, true)) {
            assertFalse(youtube.canStop(elevated, approved))
            assertEquals(elevated && approved, stremio.canStop(elevated, approved))
        }
        assertNull(CloseTarget.entries.singleOrNull { it.app == MediaApp.NETFLIX })
    }

    @Test fun emptyInaccessibleOrReplacedWindowsGiveNoReceipt() {
        val original = MediaCloseAccess.Id(2, 19)
        val other = MediaCloseAccess.Id(2, 23)
        val gone = MediaCloseAccess.Frame(null, null, setOf(other), true)
        assertTrue(gone.gone(original))
        assertFalse(gone.copy(complete = false).gone(original))
        assertFalse(gone.copy(visible = emptySet()).gone(original))
        assertFalse(gone.copy(visible = setOf(original, other)).gone(original))
        assertFalse(gone.copy(panel = other).gone(original))
    }

    @Test fun staleTargetControlOrInterveningWindowBlocksDispatch() {
        val panel = MediaCloseAccess.Id(2, 18)
        val bar = MediaCloseAccess.Id(2, 19)
        val action = MediaCloseAccess.Control(bar, listOf(1, 0), 16, "close_window")
        val initial = MediaCloseAccess.Frame(panel, action, setOf(panel, bar), true)
        assertTrue(initial.copy().confirms(initial))
        assertFalse(initial.copy(control = action.copy(path = listOf(1, 2))).confirms(initial))
        assertFalse(initial.copy(panel = panel.copy(window = 21)).confirms(initial))
        assertFalse(initial.copy(visible = initial.visible + MediaCloseAccess.Id(2, 20)).confirms(initial))
        assertFalse(initial.copy(complete = false).confirms(initial))
        assertFalse(initial.copy(control = null).confirms(initial))
    }

    @Test fun spatialReceiptRequiresAValidDumpWithoutTheOriginalAppUidTaskOrToken() {
        val before = PanelGeometry(stremio.pkg, 10011, "11111111-0000-0000-0000-000000000011",
            23, 1000, 600, 1.0, .6)
        val other = """
    VolumetricWindow {
      volumetricWindowToken: VolumetricWindowToken { scope = 1, token = window@abc, persistableToken = 11111111-0000-0000-0000-000000000012 }
      windowContainerToken: WCT{RemoteToken{badcafe Task{aaa #24 type=standard}}}
      windowSize: Extent2i { width = 1000, height = 600 }
      bounds: Extent3f { width = 1.0, height = 0.6, depth = 0.0 }
      crop: Rect(0, 0 - 1000, 600)
      creatorUid: 10012
      active: true
      visible: true
      wmTaskVisible: true
      effectivelyVisible: true
      drawn: true
      layerType: QUAD
      hosted: false
         taskId=24: org.example.video/.Main bounds=[0,0][1000,600] userId=0 visible=true
         topActivity=ComponentInfo{org.example.video/.Main}
      topImmersive: false
    }
""".removePrefix("\n")
        assertTrue(stremio.gone(before, other))
        for (bad in listOf(null, "", other.dropLast(2), other.replace("10012", "10011"),
            other.replace("taskId=24", "taskId=23"), other.replace("org.example.video", stremio.pkg),
            other.replace("000000000012", "000000000011"), other.replace("QUAD", "CYLINDER")))
            assertFalse(stremio.gone(before, bad))
        assertFalse(youtube.gone(before, other))
    }
}
