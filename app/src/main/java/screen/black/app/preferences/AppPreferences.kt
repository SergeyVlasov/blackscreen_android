package screen.black.app.preferences

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import screen.black.app.sensors.ShakeConfig

/** User-adjustable shake detection settings. */
data class DetectionSettings(
    /** 1 (needs a hard shake) .. 10 (reacts to a light shake). */
    val sensitivity: Int = DEFAULT_SENSITIVITY,
    val minMovements: Int = ShakeConfig.DEFAULT_MIN_MOVEMENTS,
    val windowMs: Long = ShakeConfig.DEFAULT_WINDOW_MS,
    val cooldownMs: Long = ShakeConfig.DEFAULT_COOLDOWN_MS,
) {
    val accelerationThreshold: Float
        get() = MAX_ACCELERATION_THRESHOLD - (sensitivity - MIN_SENSITIVITY) * ACCELERATION_STEP

    val angularVelocityThreshold: Float
        get() = MAX_ANGULAR_VELOCITY_THRESHOLD - (sensitivity - MIN_SENSITIVITY) * ANGULAR_VELOCITY_STEP

    fun toShakeConfig() = ShakeConfig(
        accelerationThreshold = accelerationThreshold,
        angularVelocityThreshold = angularVelocityThreshold,
        minMovements = minMovements,
        windowMs = windowMs,
        cooldownMs = cooldownMs,
    )

    fun sanitized() = copy(
        sensitivity = sensitivity.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY),
        minMovements = minMovements.coerceIn(MIN_MOVEMENTS_RANGE),
        windowMs = windowMs.coerceIn(WINDOW_RANGE_MS),
        cooldownMs = cooldownMs.coerceIn(COOLDOWN_RANGE_MS),
    )

    companion object {
        const val MIN_SENSITIVITY = 1
        const val MAX_SENSITIVITY = 10
        // Level 6 maps to the ShakeConfig defaults (13.5 m/s², 4.25 rad/s).
        const val DEFAULT_SENSITIVITY = 6
        private const val MAX_ACCELERATION_THRESHOLD = 21f
        private const val ACCELERATION_STEP = 1.5f
        private const val MAX_ANGULAR_VELOCITY_THRESHOLD = 6.5f
        private const val ANGULAR_VELOCITY_STEP = 0.45f

        val MIN_MOVEMENTS_RANGE = 2..6
        val WINDOW_RANGE_MS = 600L..2000L
        val COOLDOWN_RANGE_MS = 1000L..4000L
    }
}

class AppPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    /** True while the user wants monitoring on; used to resume after the system kills the service. */
    var monitoringRequested: Boolean
        get() = prefs.getBoolean(KEY_MONITORING_REQUESTED, false)
        set(value) = prefs.edit { putBoolean(KEY_MONITORING_REQUESTED, value) }

    var detectionSettings: DetectionSettings
        get() = DetectionSettings(
            sensitivity = prefs.getInt(KEY_SENSITIVITY, DetectionSettings.DEFAULT_SENSITIVITY),
            minMovements = prefs.getInt(KEY_MIN_MOVEMENTS, ShakeConfig.DEFAULT_MIN_MOVEMENTS),
            windowMs = prefs.getLong(KEY_WINDOW_MS, ShakeConfig.DEFAULT_WINDOW_MS),
            cooldownMs = prefs.getLong(KEY_COOLDOWN_MS, ShakeConfig.DEFAULT_COOLDOWN_MS),
        ).sanitized()
        set(value) {
            val settings = value.sanitized()
            prefs.edit {
                putInt(KEY_SENSITIVITY, settings.sensitivity)
                putInt(KEY_MIN_MOVEMENTS, settings.minMovements)
                putLong(KEY_WINDOW_MS, settings.windowMs)
                putLong(KEY_COOLDOWN_MS, settings.cooldownMs)
            }
        }

    /**
     * Calls [onChange] whenever detection settings change. Keep the returned listener and pass it
     * to [unregisterListener]; SharedPreferences only holds listeners weakly.
     */
    fun registerDetectionSettingsListener(onChange: (DetectionSettings) -> Unit): SharedPreferences.OnSharedPreferenceChangeListener {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in DETECTION_KEYS) onChange(detectionSettings)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        return listener
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    private companion object {
        const val FILE_NAME = "black_screen_prefs"
        const val KEY_MONITORING_REQUESTED = "monitoring_requested"
        const val KEY_SENSITIVITY = "sensitivity"
        const val KEY_MIN_MOVEMENTS = "min_movements"
        const val KEY_WINDOW_MS = "window_ms"
        const val KEY_COOLDOWN_MS = "cooldown_ms"
        val DETECTION_KEYS = setOf(KEY_SENSITIVITY, KEY_MIN_MOVEMENTS, KEY_WINDOW_MS, KEY_COOLDOWN_MS)
    }
}
