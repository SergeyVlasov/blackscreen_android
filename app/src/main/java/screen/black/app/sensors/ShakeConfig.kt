package screen.black.app.sensors

/**
 * Tuning parameters for [MotionDetector].
 *
 * The first five values are user-adjustable (sensitivity and advanced settings); the rest are
 * algorithm constants that rarely need changing but are kept here so the whole detector can be
 * tuned from one place during testing.
 */
data class ShakeConfig(
    /** Linear acceleration (gravity removed), m/s², that starts a movement. */
    val accelerationThreshold: Float = DEFAULT_ACCELERATION_THRESHOLD,
    /** Angular velocity, rad/s, that lets a weaker acceleration still count as a movement. */
    val angularVelocityThreshold: Float = DEFAULT_ANGULAR_VELOCITY_THRESHOLD,
    /** Number of direction-alternating movements required for a shake. */
    val minMovements: Int = DEFAULT_MIN_MOVEMENTS,
    /** All required movements must happen inside this window. */
    val windowMs: Long = DEFAULT_WINDOW_MS,
    /** Minimum time between two shake events. */
    val cooldownMs: Long = DEFAULT_COOLDOWN_MS,

    /** With strong rotation, acceleration only has to reach this fraction of the threshold. */
    val gyroAssistFactor: Float = 0.6f,
    /** A movement ends when acceleration drops below this fraction of the threshold. */
    val releaseFactor: Float = 0.45f,
    /** Movements lasting longer than this are pushes or tilts, not shake strokes. */
    val maxMovementDurationMs: Long = 450,
    /** Movements closer together than this are merged (sensor noise around the peak). */
    val minMovementIntervalMs: Long = 80,
    /**
     * Consecutive movements must point in sufficiently different directions: the cosine of the
     * angle between their peak vectors has to be below this value (0.3 ≈ more than 72°).
     */
    val maxDirectionCosine: Float = 0.3f,
    /** After a shake, the device must stay calm this long before the detector re-arms. */
    val quietPeriodMs: Long = 350,
    /** Time constant of the low-pass filter that estimates gravity. */
    val gravityTimeConstantMs: Long = 180,
) {
    companion object {
        const val DEFAULT_ACCELERATION_THRESHOLD = 13.5f
        const val DEFAULT_ANGULAR_VELOCITY_THRESHOLD = 4.25f
        const val DEFAULT_MIN_MOVEMENTS = 4
        const val DEFAULT_WINDOW_MS = 1200L
        const val DEFAULT_COOLDOWN_MS = 1500L
    }
}
