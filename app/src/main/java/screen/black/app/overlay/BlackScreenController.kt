package screen.black.app.overlay

import android.content.Context
import android.os.Looper
import android.provider.Settings
import android.util.Log
import screen.black.app.state.MonitoringError
import screen.black.app.state.MonitoringStateRepository

enum class BlackScreenState {
    BLACK_SCREEN_DISABLED,
    BLACK_SCREEN_ENABLED,
}

/**
 * Owns the black overlay and its state. Every state change goes through here and is published to
 * [MonitoringStateRepository], so the service, notification and UI always agree.
 * Must be used from the main thread.
 */
class BlackScreenController(
    context: Context,
    private val onStateChanged: (BlackScreenState) -> Unit,
) {
    private val appContext = context.applicationContext
    private val overlay = BlackScreenOverlay(appContext, onRecoveryGesture = { disable() })

    var state: BlackScreenState = BlackScreenState.BLACK_SCREEN_DISABLED
        private set

    fun toggle() {
        if (state == BlackScreenState.BLACK_SCREEN_ENABLED) disable() else enable()
    }

    /** Shows the overlay. Returns true if the black screen is enabled afterwards. */
    fun enable(): Boolean {
        checkMainThread()
        if (state == BlackScreenState.BLACK_SCREEN_ENABLED && overlay.isShowing) return true

        if (!Settings.canDrawOverlays(appContext)) {
            Log.e(TAG, "Cannot enable black screen: Settings.canDrawOverlays() is false")
            reportError(MonitoringError.OVERLAY_PERMISSION_MISSING)
            setState(BlackScreenState.BLACK_SCREEN_DISABLED)
            return false
        }
        if (!overlay.show()) {
            // show() already logged the exception type and stack trace.
            reportError(
                if (!Settings.canDrawOverlays(appContext)) {
                    MonitoringError.OVERLAY_PERMISSION_MISSING
                } else {
                    MonitoringError.OVERLAY_FAILED
                },
            )
            setState(BlackScreenState.BLACK_SCREEN_DISABLED)
            return false
        }
        MonitoringStateRepository.clearError()
        setState(BlackScreenState.BLACK_SCREEN_ENABLED)
        return true
    }

    /** Removes the overlay if present. Safe to call in any state. */
    fun disable() {
        checkMainThread()
        overlay.hide()
        setState(BlackScreenState.BLACK_SCREEN_DISABLED)
    }

    /**
     * Drops the overlay if the user revoked the overlay permission while it was shown, so the
     * reported state never claims a black screen the system has already hidden.
     */
    fun verifyPermission() {
        if (state == BlackScreenState.BLACK_SCREEN_ENABLED && !Settings.canDrawOverlays(appContext)) {
            Log.w(TAG, "Overlay permission revoked while black screen was enabled; removing overlay")
            reportError(MonitoringError.OVERLAY_PERMISSION_MISSING)
            disable()
        }
    }

    private fun setState(newState: BlackScreenState) {
        val changed = newState != state
        state = newState
        MonitoringStateRepository.update { it.copy(blackScreenState = newState) }
        if (changed) onStateChanged(newState)
    }

    private fun reportError(error: MonitoringError) {
        MonitoringStateRepository.update { it.copy(lastError = error) }
    }

    private fun checkMainThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "BlackScreenController must be used on the main thread"
        }
    }

    private companion object {
        const val TAG = "BlackScreenController"
    }
}
