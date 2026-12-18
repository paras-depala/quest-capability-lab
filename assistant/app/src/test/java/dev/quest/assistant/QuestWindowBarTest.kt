package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class QuestWindowBarTest {
    private val youtube = CloseTarget.YOUTUBE
    private val stremio = CloseTarget.STREMIO
    private fun item(parent: Int, title: String = "", click: Boolean = false) =
        QuestWindowBar.Item(parent, listOf(title).filter(String::isNotBlank), clickable = click)

    @Test fun onlyObservedActivitiesMatchTheirOwner() {
        val root = "com.google.android.apps.youtube.vr.oculus/com.google.android.apps.youtube.vr.activities.YouTubeVrPanel2Activity"
        assertTrue(youtube.rootTitle(root))
        assertFalse(youtube.rootTitle(root + "Dialog"))
        assertFalse(stremio.rootTitle(root))
        val bar = "com.oculus.vrshell/com.oculus.panelapp.controlbar.ControlBarActivity"
        val tasks = "com.oculus.systemux/com.oculus.panelapp.activetaskbar.ActiveTaskBarActivity"
        assertTrue(QuestWindowBar.identified("com.oculus.vrshell", bar, ""))
        assertTrue(QuestWindowBar.identified("com.oculus.systemux", tasks, ""))
        assertFalse(QuestWindowBar.identified("com.oculus.systemux", bar, ""))
        assertFalse(QuestWindowBar.identified("com.oculus.vrshell", "Library", ""))
        assertFalse(QuestWindowBar.identified("other.app", tasks, ""))
    }

    @Test fun labelChildAndSeparateTitleResolveToTheButtonInThatRow() {
        val rows = listOf(item(-1), item(0), item(1, "YouTube VR"), item(1, click = true), item(3, "Close"),
            item(0), item(5, "Stremio 2D"), item(5), item(7, click = true), item(8, "Close window"))
        assertEquals(listOf(3), QuestWindowBar.matches(rows, youtube, true))
        assertEquals(listOf(8), QuestWindowBar.matches(rows, stremio, true))
        assertTrue(QuestWindowBar.matches(rows, youtube, false).isEmpty())
    }

    @Test fun rejectGenericIconsAmbiguousTitlesAndUnsafeChildren() {
        val row = listOf(item(-1), item(0, "YouTube"), item(0, click = true))
        for (text in listOf("X", "×", "Close all", "Close video", "Close Stremio", "Buy"))
            assertTrue(QuestWindowBar.matches(row + item(2, text), youtube, true).isEmpty())
        assertTrue(QuestWindowBar.matches(row + item(0, "Stremio") + item(2, "Close"), youtube, true).isEmpty())
        assertTrue(QuestWindowBar.matches(row + item(2, "Close") + item(2, "Buy"), youtube, true).isEmpty())
        assertTrue(QuestWindowBar.matches(listOf(item(-1, click = true), item(0, "Close")), youtube, true).isEmpty())
        assertEquals(listOf(0), QuestWindowBar.matches(listOf(item(-1, click = true), item(0, "Close YouTube")), youtube, true))
    }

    @Test fun incompleteInventoryCanOnlyConfirmAnIdentifiedPositiveAction() {
        val panel = MediaCloseAccess.Id(2, 18)
        val bar = MediaCloseAccess.Id(4, 23)
        val action = MediaCloseAccess.Control(bar, listOf(2), 16, "", identified = true)
        val frame = MediaCloseAccess.Frame(panel, action, setOf(panel, bar), false)
        assertTrue(frame.actionable)
        assertTrue(frame.confirms(frame.copy()))
        assertFalse(frame.copy(control = action.copy(identified = false)).actionable)
        assertFalse(frame.copy(visible = setOf(panel)).actionable)
        assertFalse(frame.copy(panel = null, visible = setOf(bar)).gone(panel))
        assertFalse(frame.copy(control = action.copy(path = listOf(3))).confirms(frame))
    }
}
