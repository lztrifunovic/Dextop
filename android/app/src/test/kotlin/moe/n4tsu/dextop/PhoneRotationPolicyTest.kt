package moe.n4tsu.dextop

import org.junit.Assert.*
import org.junit.Test

class PhoneRotationPolicyTest {
    private val inner = "2448x1848"
    private val cover = "904x2316"
    private fun snapshot(mode: String? = "0", angle: String? = "1", posture: String? = null) =
        PhoneRotationState(mode == "0", 0, true, mode, angle, posture, inner, 0)
    private fun writes(original: PhoneRotationState, panel: String? = inner, mode: String? = "0",
                       angle: String? = "0", posture: String? = null) =
        PhoneRotationPolicy.restoreWrites(original, panel, mode, angle, posture)

    @Test fun restoresStoredPortraitAngleNotRenderedLandscapeAngle() {
        assertEquals(listOf(PhoneRotationPolicy.Write("system", "user_rotation", "1")), writes(snapshot()))
    }
    @Test fun restoresLockedLandscapeRatherThanForcingPortrait() {
        assertEquals(listOf(PhoneRotationPolicy.Write("system", "user_rotation", "3")),
            writes(snapshot(angle = "3")))
    }
    @Test fun restoresAutoModeAndLatentUserAngle() {
        assertEquals(listOf(PhoneRotationPolicy.Write("system", "accelerometer_rotation", "1"),
            PhoneRotationPolicy.Write("system", "user_rotation", "2")),
            writes(snapshot(mode = "1", angle = "2")))
    }
    @Test fun foldedStopDoesNotWriteInnerRotationAgainstCover() {
        assertTrue(writes(snapshot(), cover).isEmpty())
    }
    @Test fun foldWithPostureMapDoesNotOverwriteCoverLockSwitch() {
        val before = "0:2:1:0:2:1"
        val after = "0:2:1:0:2:2"
        assertTrue(writes(snapshot(posture = before), cover, mode = "1", posture = after).isEmpty())
    }
    @Test fun samePanelMapIsRestoredBeforeModeRecheck() {
        val before = "0:2:1:0:2:1"
        val after = "0:2:1:0:2:2"
        assertEquals(listOf(PhoneRotationPolicy.Write("secure", PhoneRotationPolicy.POSTURE_LOCK, before),
            PhoneRotationPolicy.Write("system", "user_rotation", "1")),
            writes(snapshot(posture = before), mode = "1", posture = after))
        assertEquals(listOf(PhoneRotationPolicy.Write("system", "accelerometer_rotation", "0")),
            writes(snapshot(posture = before), mode = "1", angle = "1", posture = before))
    }
    @Test fun missingPostureMapIsNotSynthesized() {
        assertTrue(writes(snapshot(), posture = "0:2:2:1").none { it.namespace == "secure" })
    }
    @Test fun originalAbsentValuesAreDeletedNotInvented() {
        assertEquals(listOf(PhoneRotationPolicy.Write("system", "accelerometer_rotation", null),
            PhoneRotationPolicy.Write("system", "user_rotation", null)), writes(snapshot(null, null)))
    }
    @Test fun unchangedSettingsNeedNoWrites() {
        assertTrue(writes(snapshot(), angle = "1").isEmpty())
    }
    @Test fun invalidOrUnknownPostureMapsAreNotWritten() {
        for (bad in listOf("", "0:3", "0", "abc:1")) {
            assertFalse(PhoneRotationPolicy.validPostureLock(bad))
            assertTrue(writes(snapshot(posture = bad), posture = "0:2:2:1").none { it.namespace == "secure" })
        }
    }
    @Test fun lockSuspendResumeUsesSameOriginalSnapshot() {
        val original = snapshot(mode = "1", angle = "2")
        val first = writes(original)
        assertEquals(first, writes(original))
        assertTrue(writes(original, mode = "1", angle = "2").isEmpty())
    }
    @Test fun recoveryRepeatDoesNotRewriteAlreadyRestoredValues() {
        val original = snapshot(posture = "0:2:2:1")
        assertTrue(writes(original, cover, mode = "1", angle = "1", posture = "0:2:2:1").isEmpty())
    }
    private fun returned(
        panel: String? = inner, displayReady: Boolean = true, confirmedReturn: Boolean = true,
        folded: Boolean = false, sameBoot: Boolean = true, now: Long = 500,
        deadline: Long = 86400000, otherSession: Boolean = false,
        mode: String? = "0", angle: String? = "0", forced: String? = "0"
    ) = PhoneRotationPolicy.onPanelReturn(snapshot(), panel, displayReady, confirmedReturn,
        folded, sameBoot, now, deadline, otherSession, mode, angle, forced)

    @Test fun rotatedModeDimensionsAreSamePhysicalPanel() {
        assertTrue(PhoneRotationPolicy.samePhysicalPanel(inner, "1848x2448"))
        assertTrue(PhoneRotationPolicy.samePhysicalPanel(inner, "1224x924"))
        assertFalse(PhoneRotationPolicy.samePhysicalPanel(inner, cover))
    }
    @Test fun foldedStaleInnerPanelDoesNotTriggerRestore() {
        assertEquals(PhoneRotationPolicy.ReturnDecision.WAIT, returned(folded = true))
        assertEquals(PhoneRotationPolicy.ReturnDecision.WAIT, returned(displayReady = false))
    }
    @Test fun coverAndMissingPanelWaitUntilOriginalReturns() {
        assertEquals(PhoneRotationPolicy.ReturnDecision.WAIT, returned(panel = cover))
        assertEquals(PhoneRotationPolicy.ReturnDecision.WAIT, returned(panel = null))
        assertEquals(PhoneRotationPolicy.ReturnDecision.RESTORE, returned())
    }
    @Test fun delayedReopenBeforeDeadlineRestores() {
        assertEquals(PhoneRotationPolicy.ReturnDecision.WAIT, returned(panel = cover, now = 60000))
        assertEquals(PhoneRotationPolicy.ReturnDecision.RESTORE, returned(now = 86399000))
    }
    @Test fun lateReopenOrNewSessionCancelsOldRestore() {
        assertEquals(PhoneRotationPolicy.ReturnDecision.CANCEL, returned(now = 86400000))
        assertEquals(PhoneRotationPolicy.ReturnDecision.CANCEL, returned(otherSession = true))
    }
    @Test fun changedUserOrientationIsNotOverwritten() {
        assertEquals(PhoneRotationPolicy.ReturnDecision.RECHECK, returned(angle = "3"))
        assertEquals(PhoneRotationPolicy.ReturnDecision.RECHECK, returned(mode = "1"))
        assertEquals(PhoneRotationPolicy.ReturnDecision.RECHECK, returned(forced = null))
        assertEquals(PhoneRotationPolicy.ReturnDecision.RESTORE, returned(angle = "1"))
    }
    @Test fun firstConfirmedActiveSourceEventRestoresImmediately() {
        // No arbitrary wait or power-interactivity flag in the policy.
        assertEquals(PhoneRotationPolicy.ReturnDecision.RESTORE, returned(now = 1))
    }
    @Test fun staleSourceModeWithoutPhysicalDepartureOrOpenEvidenceWaits() {
        assertEquals(PhoneRotationPolicy.ReturnDecision.WAIT, returned(confirmedReturn = false))
        assertEquals(PhoneRotationPolicy.ReturnDecision.RESTORE, returned(confirmedReturn = true))
    }
    @Test fun unknownOrScreenOffPanelNeverWrites() {
        assertEquals(PhoneRotationPolicy.ReturnDecision.WAIT, returned(panel = null))
        assertEquals(PhoneRotationPolicy.ReturnDecision.WAIT, returned(displayReady = false))
        assertEquals(PhoneRotationPolicy.ReturnDecision.WAIT, returned(panel = cover, displayReady = true))
    }
    @Test fun overnightSameBootReopenAndRebootGuard() {
        assertEquals(PhoneRotationPolicy.ReturnDecision.RESTORE, returned(now = 43200000))
        assertEquals(PhoneRotationPolicy.ReturnDecision.CANCEL, returned(now = 500, sameBoot = false))
        assertEquals(PhoneRotationPolicy.ReturnDecision.CANCEL, returned(now = 86400000, sameBoot = true))
    }
    @Test fun transientCoverSettingIsRecheckedWithoutWriting() {
        assertEquals(PhoneRotationPolicy.ReturnDecision.RECHECK, returned(mode = "1"))
        assertEquals(PhoneRotationPolicy.ReturnDecision.RESTORE, returned(mode = "0"))
    }
    @Test fun timingAppliesFirstConfirmedReturnWithNoScheduledWait() {
        val action = PhoneRotationPolicy.returnAction(
            PhoneRotationPolicy.ReturnStage.FIRST, returned(now = 1))
        assertEquals(PhoneRotationPolicy.ReturnAction.APPLY_NOW, action)
        assertEquals(250L, PhoneRotationPolicy.VERIFY_AFTER_WRITE_MS)
    }
    @Test fun mismatchIsCheckedOnlyOnceWithin50msThenAppliedOrCancelled() {
        val mismatch = returned(mode = "1")
        assertEquals(PhoneRotationPolicy.ReturnAction.CHECK_ONCE,
            PhoneRotationPolicy.returnAction(PhoneRotationPolicy.ReturnStage.FIRST, mismatch))
        assertEquals(50L, PhoneRotationPolicy.HANDOFF_RECHECK_MS)
        assertEquals(PhoneRotationPolicy.ReturnAction.CANCEL,
            PhoneRotationPolicy.returnAction(PhoneRotationPolicy.ReturnStage.HANDOFF_RECHECK, mismatch))
        assertEquals(PhoneRotationPolicy.ReturnAction.APPLY_NOW,
            PhoneRotationPolicy.returnAction(PhoneRotationPolicy.ReturnStage.HANDOFF_RECHECK, returned()))
        assertEquals(PhoneRotationPolicy.ReturnAction.VERIFY_NOW,
            PhoneRotationPolicy.returnAction(PhoneRotationPolicy.ReturnStage.VERIFY, returned()))
    }
}
