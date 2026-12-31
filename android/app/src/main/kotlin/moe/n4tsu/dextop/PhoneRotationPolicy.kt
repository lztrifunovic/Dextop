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

    fun restoreWrites(
        original: PhoneRotationState,
        panel: String?,
        mode: String?,
        angle: String?,
        posture: String?
    ): List<Write> = buildList {
        val hasPosturePolicy = original.postureLock?.let(::validPostureLock) == true
        if (hasPosturePolicy && original.postureLock != posture) {
            add(Write("secure", POSTURE_LOCK, original.postureLock))
        }
        // With posture-specific lock settings, the framework chooses the
        // current panel's mode from the restored map. Never apply the inner
        // panel's lock switch to the cover panel (or vice versa).
        val samePanel = original.sourcePanel != null && original.sourcePanel == panel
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
