package moe.n4tsu.dextop

import android.content.Context
import android.view.Display
import android.provider.Settings
import android.os.SystemClock

/** Restores the default display's exact pre-session rotation policy. */
internal class PhoneRotationController(
    private val context: Context,
    private val privilegedAccess: PrivilegedAccess,
    private val sessionJournal: SessionJournal
) {
    private var state: PhoneRotationState? = null

    /** Capture before the activity asks Android to change its orientation. */
    fun capture() {
        if (state == null) {
            state = sessionJournal.phoneRotationState() ?: readState().also {
                sessionJournal.rememberPhoneRotation(it)
                OperationLog.i(context, "PhoneRotation", "captured panel=${it.sourcePanel} " +
                    "mode=${it.accelerometer} angle=${it.userRotation} posture=${it.postureLock}")
            }
        }
    }

    fun force(portrait: Boolean, halfTurn: Boolean = false) {
        capture()
        val baseRotation = rotationFor(portrait)
        val requested = if (halfTurn) (baseRotation + 2) % 4 else baseRotation
        setFrozen(requested)
        val original = state
        if (original != null && !PhoneRotationPolicy.mustWaitForPanel(original, panel())) {
            sessionJournal.rememberForcedPhoneRotation(requested)
            OperationLog.i(context, "PhoneRotation", "forced requested=$requested panel=${panel()} " +
                "storedAngle=${runCatching { readSetting("system", Settings.System.USER_ROTATION) }.getOrNull()}")
        }
    }

    fun restore(clear: Boolean = false, waitForReturn: Boolean = false): Boolean {
        val original = state ?: sessionJournal.phoneRotationState() ?: return true
        if (original.rawSnapshot && original.sourcePanel != null &&
            (waitForReturn || PhoneRotationPolicy.mustWaitForPanel(original, panel()))
        ) {
            OperationLog.i(context, "PhoneRotation", "waiting for original physical panel")
            return false
        }
        restoreState(original)
        if (clear) finishSnapshot()
        return true
    }

    fun hasDeferredRotation(): Boolean = sessionJournal.deferredPhoneRotationDeadline() > 0

    fun deferRotation() {
        if (!hasDeferredRotation()) {
            notePanelDeparture()
            sessionJournal.deferPhoneRotation(SystemClock.elapsedRealtime() + RETURN_TIMEOUT_MS, currentBoot())
            deferredStatus("waiting for original panel")
        }
    }

    fun cancelDeferredRotation() {
        if (hasDeferredRotation()) {
            deferredStatus("cancelled")
            finishSnapshot()
        }
    }

    fun deferredDeadline(): Long = sessionJournal.deferredPhoneRotationDeadline()

    fun notePanelDeparture() {
        val original = state ?: sessionJournal.phoneRotationState() ?: return
        if (PhoneRotationPolicy.differentPhysicalPanel(original.sourcePanel, panel())) {
            sessionJournal.recordPhoneRotationPanelDeparture()
        }
    }

    private fun currentBoot(): Int = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    }.getOrDefault(-1)

    private fun deferredStatus(status: String) {
        val original = sessionJournal.phoneRotationState()
        val mode = runCatching { readSetting("system", Settings.System.ACCELEROMETER_ROTATION) }.getOrNull()
        val angle = runCatching { readSetting("system", Settings.System.USER_ROTATION) }.getOrNull()
        context.getSharedPreferences("dextop_cleanup_state", Context.MODE_PRIVATE).edit()
            .putString("phone_rotation_return_status", "$status; panel=${panel()} source=${original?.sourcePanel} " +
                "mode=$mode angle=$angle originalMode=${original?.accelerometer} " +
                "originalAngle=${original?.userRotation} forced=${sessionJournal.forcedPhoneRotation()}")
            .apply()
    }

    fun deferredDecision(openHinge: Boolean, folded: Boolean, otherSession: Boolean):
        PhoneRotationPolicy.ReturnDecision {
        val original = sessionJournal.phoneRotationState() ?: return PhoneRotationPolicy.ReturnDecision.CANCEL
        notePanelDeparture()
        val display = defaultDisplay()
        val boot = currentBoot()
        return PhoneRotationPolicy.onPanelReturn(
            original, panel(display), display?.state == Display.STATE_ON,
            openHinge || sessionJournal.hasPhoneRotationPanelDeparture(),
            folded, boot >= 0 && boot == sessionJournal.deferredPhoneRotationBoot(),
            SystemClock.elapsedRealtime(), sessionJournal.deferredPhoneRotationDeadline(), otherSession,
            readSetting("system", Settings.System.ACCELEROMETER_ROTATION),
            readSetting("system", Settings.System.USER_ROTATION),
            sessionJournal.forcedPhoneRotation()
        )
    }

    fun restoreDeferredRotation(clear: Boolean, openHinge: Boolean, folded: Boolean, otherSession: Boolean): Boolean {
        val original = sessionJournal.phoneRotationState() ?: return false
        if (deferredDecision(openHinge, folded, otherSession) != PhoneRotationPolicy.ReturnDecision.RESTORE) return false
        // The cover's lock preference may have changed while closed. Never
        // overwrite the entire posture map on reopen. The current source
        // panel's raw mode and angle are the only settings to restore here.
        val currentPosture = runCatching { readSetting("secure", PhoneRotationPolicy.POSTURE_LOCK) }.getOrNull()
        restoreState(original.copy(postureLock = currentPosture))
        deferredStatus(if (clear) "restored" else "restored; verifying")
        if (clear) finishSnapshot()
        return true
    }

    private fun finishSnapshot() {
        sessionJournal.completePhoneRotation()
        state = null
    }

    /** Follow the host display while retaining the pre-session state for final restoration. */
    fun followSystem() {
        capture()
        thaw()
    }

    private fun defaultDisplay(): Display? =
        context.getSystemService(android.hardware.display.DisplayManager::class.java)
            .getDisplay(Display.DEFAULT_DISPLAY)

    private fun panel(display: Display? = defaultDisplay()): String? =
        display?.mode?.let { "${it.physicalWidth}x${it.physicalHeight}" }

    private fun userId(): Int = android.os.Process.myUid() / 100000

    private fun readState(): PhoneRotationState {
        val resolver = context.contentResolver
        val mode = Settings.System.getString(resolver, Settings.System.ACCELEROMETER_ROTATION)
        val angle = Settings.System.getString(resolver, Settings.System.USER_ROTATION)
        val posture = runCatching {
            Settings.Secure.getString(resolver, PhoneRotationPolicy.POSTURE_LOCK)
        }.getOrNull()?.takeIf(PhoneRotationPolicy::validPostureLock)
        // The displayed rotation may be overridden by an app or a foldable
        // panel's natural orientation. The persisted user setting is the
        // actual rotation-lock preference.
        val frozen = mode?.toIntOrNull()?.let { it == 0 } ?: run {
            val type = Class.forName(WINDOW_MANAGER_INTERFACE)
            val service = privilegedAccess.service("window", WINDOW_MANAGER_INTERFACE)
            type.methods.firstOrNull {
                it.name == "isDisplayRotationFrozen" && it.parameterTypes.size == 1
            }?.invoke(service, Display.DEFAULT_DISPLAY) as? Boolean
                ?: type.methods.firstOrNull {
                    it.name == "isRotationFrozen" && it.parameterTypes.isEmpty()
                }?.invoke(service) as? Boolean
                ?: error("Unable to read the phone's rotation lock")
        }
        val rotation = angle?.toIntOrNull()?.takeIf { it in 0..3 }
            ?: context.getSystemService(android.hardware.display.DisplayManager::class.java)
                .getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 0
        return PhoneRotationState(frozen, rotation, true, mode, angle, posture, panel(), userId())
    }

    private fun readSetting(namespace: String, key: String): String? =
        if (namespace == "secure") Settings.Secure.getString(context.contentResolver, key)
        else Settings.System.getString(context.contentResolver, key)

    private fun restoreState(original: PhoneRotationState) {
        if (!original.rawSnapshot) {
            // Backward compatibility for a journal written by an older build.
            if (original.frozen) setFrozen(original.rotation) else thaw()
        } else {
            check(original.userId == userId()) { "Phone rotation belongs to a different Android user" }
            val writes = PhoneRotationPolicy.restoreWrites(
                original, panel(),
                readSetting("system", Settings.System.ACCELEROMETER_ROTATION),
                readSetting("system", Settings.System.USER_ROTATION),
                runCatching { readSetting("secure", PhoneRotationPolicy.POSTURE_LOCK) }.getOrNull()
            )
            for (write in writes) {
                if (readSetting(write.namespace, write.key) == write.value) continue
                // Use the existing privileged settings bridge for this exact
                // Android user, not the foreground user at the time of stop.
                val args = if (write.value == null) {
                    arrayOf("settings", "--user", userId().toString(), "delete", write.namespace, write.key)
                } else {
                    arrayOf("settings", "--user", userId().toString(), "put", write.namespace, write.key, write.value)
                }
                val result = privilegedAccess.execute(*args)
                check(result.succeeded && readSetting(write.namespace, write.key) == write.value) {
                    "Unable to restore phone rotation setting ${write.key}"
                }
            }
        }
        OperationLog.i(context, "PhoneRotation", "restored pre-session rotation policy")
    }

    private fun setFrozen(rotation: Int) {
        val type = Class.forName(WINDOW_MANAGER_INTERFACE)
        val service = privilegedAccess.service("window", WINDOW_MANAGER_INTERFACE)
        val method = type.methods.first {
            it.name == "freezeDisplayRotation" && it.parameterTypes.size >= 2
        }
        val args: Array<Any?> = method.parameterTypes.mapIndexed { index, parameter ->
            when {
                index == 0 -> Display.DEFAULT_DISPLAY
                index == 1 -> rotation
                parameter == String::class.java -> context.packageName
                parameter == Boolean::class.javaPrimitiveType -> true
                else -> null
            }
        }.toTypedArray()
        method.invoke(service, *args)
    }

    private fun rotationFor(portrait: Boolean): Int {
        val naturalLandscape = runCatching {
            context.getSystemService(android.hardware.display.DisplayManager::class.java)
                .getDisplay(Display.DEFAULT_DISPLAY)
                ?.mode
                ?.let { it.physicalWidth > it.physicalHeight }
        }.getOrNull()
        // If the vendor does not expose Display.Mode, retain the conventional
        // portrait-natural mapping used by AOSP phones.
        return when {
            naturalLandscape == true && portrait -> 1
            naturalLandscape == true && !portrait -> 0
            naturalLandscape == false && portrait -> 0
            else -> 1
        }
    }

    private fun thaw() {
        val type = Class.forName(WINDOW_MANAGER_INTERFACE)
        val service = privilegedAccess.service("window", WINDOW_MANAGER_INTERFACE)
        val method = type.methods.firstOrNull {
            it.name == "thawDisplayRotation" && it.parameterTypes.isNotEmpty()
        } ?: type.methods.firstOrNull {
            it.name == "thawRotation"
        } ?: error(NativeStrings.text("nativeRotationReleaseUnsupported"))
        val args: Array<Any?> = method.parameterTypes.mapIndexed { index, parameter ->
            when {
                index == 0 && method.name == "thawDisplayRotation" -> Display.DEFAULT_DISPLAY
                parameter == String::class.java -> context.packageName
                else -> null
            }
        }.toTypedArray()
        method.invoke(service, *args)
    }

    companion object {
        private const val RETURN_TIMEOUT_MS = 86_400_000L
        private const val WINDOW_MANAGER_INTERFACE = "android.view.IWindowManager"

        fun restoreRecorded(
            context: Context,
            privilegedAccess: PrivilegedAccess,
            sessionJournal: SessionJournal,
            clear: Boolean = true
        ): Boolean {
            return PhoneRotationController(context, privilegedAccess, sessionJournal).restore(clear = clear)
        }
    }
}
