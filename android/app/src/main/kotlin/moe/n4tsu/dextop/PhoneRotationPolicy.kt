package moe.n4tsu.dextop

internal data class PhoneRotationState(
    val frozen: Boolean,
    val rotation: Int,
    val rawSnapshot: Boolean = false,
    val accelerometer: String? = null,
    val userRotation: String? = null,
    val postureLock: String? = null,
    val sourcePanel: String? = null,
    val userId: Int = -1
)

internal object PhoneRotationPolicy {
    const val POSTURE_LOCK = "device_state_rotation_lock"
    data class Write(val namespace: String, val key: String, val value: String?)

    fun validPostureLock(value: String): Boolean {
        val entries = value.split(':')
        return entries.isNotEmpty() && entries.size % 2 == 0 &&
            entries.chunked(2).all { it[0].toIntOrNull() != null && it[1].toIntOrNull()?.let { mode -> mode in 0..2 } == true }
    }

    /** Mode dimensions are physical pixels; rotation can swap width/height. */
    fun samePhysicalPanel(first: String?, second: String?): Boolean {
        fun aspect(value: String?): Float? {
            val dimensions = value?.split('x')?.mapNotNull(String::toIntOrNull) ?: return null
            if (dimensions.size != 2 || dimensions.any { it <= 0 }) return null
            return dimensions.min().toFloat() / dimensions.max()
        }
        val a = aspect(first) ?: return first == second
        val b = aspect(second) ?: return false
        return kotlin.math.abs(a - b) < 0.12f
    }

    fun differentPhysicalPanel(first: String?, second: String?): Boolean =
        first != null && second != null && !samePhysicalPanel(first, second)

    /** Do not write an inner-panel preference against the cover display. */
    fun mustWaitForPanel(original: PhoneRotationState, panel: String?): Boolean =
        original.rawSnapshot && original.sourcePanel != null &&
            (panel == null || differentPhysicalPanel(original.sourcePanel, panel))

    enum class ReturnDecision { WAIT, RESTORE, RECHECK, CANCEL }
    enum class ReturnStage { FIRST, HANDOFF_RECHECK, VERIFY }
    enum class ReturnAction { WAIT, APPLY_NOW, VERIFY_NOW, CHECK_ONCE, CANCEL }

    const val HANDOFF_RECHECK_MS = 50L
    const val VERIFY_AFTER_WRITE_MS = 250L

    fun returnAction(stage: ReturnStage, decision: ReturnDecision): ReturnAction = when (decision) {
        ReturnDecision.WAIT -> ReturnAction.WAIT
        ReturnDecision.CANCEL -> ReturnAction.CANCEL
        ReturnDecision.RESTORE -> if (stage == ReturnStage.VERIFY) ReturnAction.VERIFY_NOW
            else ReturnAction.APPLY_NOW
        ReturnDecision.RECHECK -> if (stage == ReturnStage.FIRST) ReturnAction.CHECK_ONCE
            else ReturnAction.CANCEL
    }

    fun onPanelReturn(
        original: PhoneRotationState,
        panel: String?,
        displayReady: Boolean,
        confirmedReturn: Boolean,
        folded: Boolean,
        sameBoot: Boolean,
        now: Long,
        deadline: Long,
        otherSession: Boolean,
        mode: String?,
        angle: String?,
        forcedAngle: String?
    ): ReturnDecision {
        if (otherSession || !sameBoot || deadline <= now) return ReturnDecision.CANCEL
        // A matching but stale display mode during close is not enough.
        // Require observed departure or a fresh open-hinge signal, plus a
        // physically active source display. PowerManager interactivity can
        // lag the display handoff and is deliberately not a condition.
        if (!displayReady || !confirmedReturn || folded ||
            mustWaitForPanel(original, panel)
        ) return ReturnDecision.WAIT
        // A different lock/angle means the owner or another system policy
        // has chosen something else since Dextop exited. Don't overwrite it.
        val alreadyOriginal = mode == original.accelerometer && angle == original.userRotation
        val stillDextop = mode == "0" && forcedAngle != null && angle == forcedAngle
        return if (alreadyOriginal || stillDextop) ReturnDecision.RESTORE else ReturnDecision.RECHECK
    }

    fun restoreWrites(
        original: PhoneRotationState,
        panel: String?,
        mode: String?,
        angle: String?,
        posture: String?
    ): List<Write> = buildList {
        if (mustWaitForPanel(original, panel)) return@buildList
        val hasPosturePolicy = original.postureLock?.let(::validPostureLock) == true
        if (hasPosturePolicy && original.postureLock != posture) {
            add(Write("secure", POSTURE_LOCK, original.postureLock))
        }
        // With posture-specific lock settings, the framework chooses the
        // current panel's mode from the restored map. Never apply the inner
        // panel's lock switch to the cover panel (or vice versa).
        val samePanel = original.sourcePanel != null && samePhysicalPanel(original.sourcePanel, panel)
        if ((!hasPosturePolicy || (samePanel && original.postureLock == posture)) && original.accelerometer != mode) {
            add(Write("system", "accelerometer_rotation", original.accelerometer))
        }
        // The raw user angle is a setting, not Display.rotation. Restoring it
        // as supplied avoids freezeDisplayRotation remapping it against the
        // natural orientation of whichever physical panel is now showing.
        if (original.userRotation != angle) {
            add(Write("system", "user_rotation", original.userRotation))
        }
    }
}
