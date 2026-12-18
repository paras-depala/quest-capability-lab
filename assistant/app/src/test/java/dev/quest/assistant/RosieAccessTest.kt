package dev.quest.assistant

import org.junit.Assert.*
import org.junit.Test

class RosieAccessTest {
    private val defaults = RosieAccess.restore(emptyMap<String, Boolean>())

    @Test fun newAndExistingUnconfiguredInstallsGetRoutineCapabilities() {
        for (access in listOf(defaults, RosieAccess.restore(mapOf("mode" to "Work")))) {
            val panel = requireNotNull(access.panelDefaults(null, busy = false))
            assertFalse(panel.voice)
            assertTrue(panel.shouldSpeak(listening = false))
            assertTrue(panel.appsAllowed && panel.mediaAllowed && panel.shellAllowed && panel.room)
            val started = requireNotNull(access.start(busy = false))
            assertTrue(started.voice && started.background && started.voiceApproval)
            assertTrue(started.shouldSpeak(listening = true))
            assertFalse(SubmissionPolicy.requiresApproval(started.approval, false))
            assertFalse(started.maySkipCloseApproval(explicit = false))
            assertTrue(started.maySkipCloseApproval(explicit = true))
        }
    }

    @Test fun oldOptOutsSurviveMigrationRestartAndExplicitStart() {
        val old = mapOf("ordinary_speak" to false, "ordinary_native" to false,
            "ordinary_confirm_requests" to true, "ordinary_history" to false,
            "ordinary_voice_navigation" to false, "ordinary_mic" to true)
        val migrated = RosieAccess.restore(old)
        // Stop listening used to save navigation=false even when Voice Mode was allowed.
        val restarted = requireNotNull(RosieAccess.restore(migrated.preferences()).start(false))
        assertTrue(restarted.voice && restarted.shouldSpeak(true))
        assertFalse(restarted.shouldSpeak(false))
        assertFalse(restarted.nativeTools || restarted.appsAllowed || restarted.mediaAllowed || restarted.shellAllowed)
        assertFalse(restarted.remember)
        assertFalse(SubmissionPolicy.requiresApproval(restarted.approval, false))
        assertFalse(restarted.maySkipCloseApproval(true))
        assertNull(RosieAccess.restore(old + ("ordinary_mic" to false)).start(false))
    }

    @Test fun legacyConfirmationSwitchesCannotBlockRoutineRequestsOrGrantForceStop() {
        val legacy = mapOf("ordinary_confirm_requests" to true, "ordinary_confirm_native" to true)
        val migrated = RosieAccess.restore(legacy)
        assertTrue(migrated.preferences().keys.intersect(legacy.keys).isEmpty())
        for (access in listOf(migrated, RosieAccess.restore(migrated.preferences()))) {
            for (scope in listOf(requireNotNull(access.panelDefaults(null, false)), requireNotNull(access.start(false)))) {
                assertTrue(scope.appsAllowed && scope.mediaAllowed && scope.shellAllowed)
                assertTrue(SubmissionPolicy.canSend(scope.approval, true, true, true, false, "Hello"))
                assertFalse(SubmissionPolicy.requiresApproval(scope.approval, false))
                assertFalse(scope.maySkipCloseApproval(false))
            }
        }
    }

    @Test fun savedChoicesAreIndependentOfTemporarySessionGrants() {
        val custom = defaults.copy(background = false, voiceReplies = false, voiceApproval = false,
            room = false, shellTools = false, media = false)
        val restored = RosieAccess.restore(custom.preferences())
        assertEquals(custom, restored)
        val started = requireNotNull(restored.start(false))
        assertTrue(started.voice && started.appsAllowed)
        assertFalse(started.background || started.shouldSpeak(true) || started.voiceApproval)
        assertTrue(started.shouldSpeak(false))
        assertFalse(started.room || started.shellAllowed || started.mediaAllowed)
        assertFalse(started.maySkipCloseApproval(true))
        assertFalse(defaults.copy(appTools = false).mediaAllowed)
        assertFalse(defaults.copy(appTools = false).shellAllowed)
    }

    @Test fun editingAccessCannotStartTheMicOrReopenARevokedBackgroundGrant() {
        val idle = defaults.whileEditing(listening = false)
        assertFalse(idle.voice || idle.backgroundAllowed)
        val off = defaults.copy(voice = false).whileEditing(listening = true)
        assertFalse(off.voice || off.backgroundAllowed)
        val foreground = defaults.copy(background = false).whileEditing(listening = true)
        assertTrue(foreground.voice)
        assertFalse(foreground.backgroundAllowed)
        assertTrue(requireNotNull(defaults.start(false)).backgroundAllowed)
    }

    @Test fun resumeNeverReplacesAConfiguredSessionOrStartsSpeechDuringWork() {
        for (existing in listOf("optional", "always", "unknown")) {
            assertNull(defaults.panelDefaults(existing, busy = false))
        }
        assertNull(defaults.panelDefaults(null, busy = true))
        assertNull(defaults.start(busy = true))
    }

    @Test fun accountChangeAndEndRevokeSensitiveAccessAndPreserveRestrictions() {
        for (access in listOf(defaults, defaults.copy(appTools = false))) {
            val ended = access.ended()
            assertFalse(ended.voice || ended.room || ended.shellAllowed)
            assertEquals(access.appsAllowed, ended.appsAllowed)
            assertFalse(ended.maySkipCloseApproval(true))
            assertFalse(SubmissionPolicy.requiresApproval(ended.approval, false))
            assertNull(access.panelDefaults(ended.approval, busy = false))
        }
    }

    @Test fun routineSwitchesAreIndependentAndRoundTripWithoutCreatingSensitiveGrants() {
        val custom = defaults.copy(closeApps = false, motion = false, vision = false, skipAds = false)
        val restored = RosieAccess.restore(custom.preferences())
        assertEquals(custom, restored)
        assertTrue(restored.mediaAllowed && restored.appsAllowed && restored.shellAllowed && restored.room)
        assertFalse(restored.motionAllowed || restored.autoSkipAllowed || restored.closeAllowed)
        assertFalse(restored.maySkipCloseApproval(true))
        assertFalse(defaults.copy(room = false).motionAllowed)
        assertFalse(defaults.copy(media = false).autoSkipAllowed)
        assertTrue(defaults.copy(shellTools = false).closeAllowed)
        for (saved in listOf(mapOf("ordinary_native" to false), mapOf("ordinary_apps" to false))) {
            val legacy = RosieAccess.restore(saved)
            assertFalse(legacy.closeAllowed || legacy.autoSkipAllowed || legacy.shellAllowed)
        }
        assertTrue(defaults.autoSkipAllowed && defaults.vision && defaults.motionAllowed && defaults.closeAllowed)
        assertFalse(defaults.maySkipCloseApproval(false))
    }

    @Test fun neitherModeBypassesAccountUsageOrModelRequirements() {
        for (access in listOf(defaults.ended(), defaults)) {
            assertFalse(SubmissionPolicy.canSend(access.approval, false, true, true, false, "Hello"))
            assertFalse(SubmissionPolicy.canSend(access.approval, true, false, true, false, "Hello"))
            assertFalse(SubmissionPolicy.canSend(access.approval, true, true, false, false, "Hello"))
            assertTrue(SubmissionPolicy.requiresApproval(access.approval, true))
        }
    }

    @Test fun mediaOptOutLeavesAppToolsButNeverOffersPaymentOrPlayback() {
        for (background in listOf(false, true)) {
            val catalog = DeviceTools.definitions(true, true, true, background, includeMedia = false).toString()
            assertTrue(catalog.contains("launch_installed_app"))
            for (name in listOf(YouTubeTool.NAME, MovieTool.NAME, EpisodeTool.NAME, "current_media")) {
                assertFalse(catalog.contains(name))
            }
        }
        for (name in listOf("pay", "buy", "purchase", "charge_card", "subscribe", "transfer_money")) {
            assertFalse(DeviceTools.valid(DeviceAction(name)))
            assertNull(DeviceTools.bridgeAction(name, ""))
        }
    }
}
