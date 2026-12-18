package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class PlayerTaskTest {
    private val youtube = CloseTarget.YOUTUBE
    private val stremio = CloseTarget.STREMIO
    private val uid = 10021
    private fun panel(pkg: String, suffix: Int, visible: Boolean, owner: Int = uid) = """
    VolumetricWindow {
      volumetricWindowToken: VolumetricWindowToken { scope = 1, token = window@abc, persistableToken = 11111111-0000-0000-0000-00000000001$suffix }
      windowContainerToken: WCT{RemoteToken{abc Task{abc #4$suffix type=standard}}}
      creatorUid: $owner
      active: true
      visible: $visible
      wmTaskVisible: true
      effectivelyVisible: $visible
      drawn: $visible
      layerType: QUAD
      hosted: false
         taskId=5$suffix: $pkg/.Player bounds=[0,0][1856,1044] userId=0 visible=$visible
         topActivity=ComponentInfo{$pkg/.Player}
      topImmersive: false
    }
""".removePrefix("\n")
    private val other = panel("dev.quest.assistant", 3, true, 10053)
    private val hidden = panel(youtube.pkg, 1, false)
    private val task = PlayerTask(youtube, uid, "11111111-0000-0000-0000-000000000011", 51)

    @Test fun aHiddenPlayerCanBeIdentifiedWithoutBeingMistakenForAClosedWindow() {
        for (visible in listOf(true, false)) for (app in listOf(youtube, stremio)) {
            val raw = other + panel(app.pkg, 1, visible)
            val parsed = PlayerTask.find(WindowTransport.snapshot(raw), app, uid)
            assertEquals(task.copy(target = app), parsed)
            assertFalse(parsed!!.gone(raw))
            assertTrue(parsed.gone(other))
        }
        assertFalse(task.gone(other + hidden))
        assertNull(PlayerTask.find(hidden, stremio, uid))
    }

    @Test fun aSecondTaskWrongOwnerOrInvalidRecordCannotBeStopped() {
        for (bad in listOf(null, "", hidden.dropLast(1), hidden + hidden, hidden + panel(youtube.pkg, 2, true),
            hidden.replace("userId=0", "userId=10"), hidden.replace("active: true", "active: false"),
            hidden.replace("creatorUid: $uid", "creatorUid: 10031"), hidden.replace("hosted: false", "hosted: true"),
            hidden.replace("type=standard", "type=home"), hidden.replace("scope = 1", "scope = 2"),
            hidden.replace("topActivity=ComponentInfo{" + youtube.pkg, "topActivity=ComponentInfo{org.example"),
            hidden.replace("taskId=51", "taskId=0"), hidden.replace("taskId=51", "taskId=9999999999999"),
            hidden + panel("org.example", 2, true), hidden + panel("org.example", 1, true, 10432))) {
            assertNull(bad, PlayerTask.find(bad, youtube, uid))
        }
        assertNull(PlayerTask.find(hidden, youtube, 0))
    }

    @Test fun receiptRejectsMissingPartialOrReusedTaskData() {
        for (bad in listOf(null, "", other.dropLast(3), other.replace("10053", "10021"),
            other.replace("taskId=53", "taskId=51"), other.replace("000000000013", "000000000011"),
            other.replace("dev.quest.assistant", youtube.pkg), other + hidden)) assertFalse(task.gone(bad))
    }

    @Test fun revalidateBeforeOneAttemptAndRequireTwoIndependentReceipts() {
        val samples = mutableListOf<String?>(other + hidden, hidden, other, null, other, other)
        var writes = 0
        val answer = PlayerClose.stop(task, {true}, { samples.removeAt(0) },
            { assertEquals(task, it); writes++; false }, {})
        assertEquals(PlayerClose.Result.CLOSED, answer)
        assertEquals(1, writes)
        assertTrue(samples.isEmpty())
    }

    @Test fun successfulDispatchAloneIsNeverProofAndDoesNotRetry() {
        var writes = 0
        val answer = PlayerClose.stop(task, {true}, {hidden}, {writes++; true}, {})
        assertEquals(PlayerClose.Result.UNCONFIRMED, answer)
        assertEquals(1, writes)
        assertEquals(PlayerClose.Result.CHANGED, PlayerClose.stop(task, {true},
            {panel(youtube.pkg, 2, true)}, {error("wrong task")}, {}))
    }

    @Test fun revocationAndInterruptionsBlockDispatchAndLateReceipts() {
        var allowed = true
        assertEquals(PlayerClose.Result.INTERRUPTED, PlayerClose.stop(task, {allowed},
            {allowed = false; hidden}, {error("revoked")}, {}))
        allowed = true
        assertEquals(PlayerClose.Result.INTERRUPTED, PlayerClose.stop(task, {allowed},
            {hidden}, {true}, {allowed = false}))
        assertEquals(PlayerClose.Result.CHANGED, PlayerClose.verify(task, {true},
            {panel(youtube.pkg, 2, false)}, {}))
    }
}
