package screen.black.app.state

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import screen.black.app.overlay.BlackScreenState

enum class MonitoringError {
    ACCELEROMETER_UNAVAILABLE,
    SENSOR_REGISTRATION_FAILED,
    OVERLAY_PERMISSION_MISSING,
    OVERLAY_FAILED,
    FOREGROUND_START_NOT_ALLOWED,
}

data class MonitoringStatus(
    val serviceRunning: Boolean = false,
    /** False while monitoring is paused because the screen is off. */
    val sensorsActive: Boolean = false,
    val gyroscopeInUse: Boolean = false,
    val blackScreenState: BlackScreenState = BlackScreenState.BLACK_SCREEN_DISABLED,
    val lastError: MonitoringError? = null,
)

/**
 * Single source of truth for monitoring state, shared by the service (the only writer) and the
 * UI (reader). Lives in process memory, so after a process restart it starts as "stopped" until
 * the service runs again — which matches reality, because the overlay window dies with the process.
 */
object MonitoringStateRepository {
    private val _status = MutableStateFlow(MonitoringStatus())
    val status: StateFlow<MonitoringStatus> = _status.asStateFlow()

    fun update(transform: (MonitoringStatus) -> MonitoringStatus) = _status.update(transform)

    fun clearError() = _status.update { it.copy(lastError = null) }
}
