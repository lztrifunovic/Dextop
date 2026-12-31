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
    @Test fun foldedStopRestoresRawAngleWithoutRemappingToCoverNaturalMode() {
        assertEquals(writes(snapshot()), writes(snapshot(), cover))
    }
    @Test fun foldWithPostureMapDoesNotOverwriteCoverLockSwitch() {
        val before = "0:2:1:0:2:1"
        val after = "0:2:1:0:2:2"
        assertEquals(listOf(PhoneRotationPolicy.Write("secure", PhoneRotationPolicy.POSTURE_LOCK, before),
            PhoneRotationPolicy.Write("system", "user_rotation", "1")),
            writes(snapshot(posture = before), cover, mode = "1", posture = after))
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
}
