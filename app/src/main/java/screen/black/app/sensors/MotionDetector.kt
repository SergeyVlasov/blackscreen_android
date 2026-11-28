package screen.black.app.sensors

import kotlin.math.sqrt

/**
 * Recognizes a deliberate shake gesture from accelerometer and (optional) gyroscope samples.
 *
 * Algorithm:
 * 1. Gravity is estimated with a time-based low-pass filter and subtracted from the raw
 *    accelerometer reading, leaving the linear acceleration caused by hand movement.
 * 2. A *movement* (one stroke of a shake) starts when linear acceleration exceeds the threshold,
 *    or a lower acceleration coincides with strong rotation reported by the gyroscope. It ends
 *    when acceleration falls back below `releaseFactor * threshold` (hysteresis) or reverses
 *    direction, so one stroke is counted once no matter how many samples it spans. Strokes that
 *    last too long (pushes, tilts, sustained vibration) are discarded.
 * 3. A stroke only extends the current sequence if its peak direction differs from the previous
 *    stroke (a real shake reverses direction every stroke). Repeated bumps in the same direction,
 *    like footsteps, restart the sequence instead.
 * 4. When `minMovements` strokes fall inside `windowMs`, [onShakeDetected] fires once and the
 *    detector enters a cooldown. It re-arms only after `cooldownMs` has passed *and* the device
 *    has been calm for `quietPeriodMs`, so a long or continued shake can never produce a second
 *    event.
 *
 * All work per sample is a handful of float operations with no allocations. The class is not
 * thread-safe: feed samples from a single thread. [config] may be swapped from any thread.
 */
class MotionDetector(
    config: ShakeConfig = ShakeConfig(),
    private val onShakeDetected: () -> Unit,
) {
    @Volatile
    var config: ShakeConfig = config

    private val gravity = FloatArray(3)
    private var gravityInitialized = false
    private var lastAccelTimestampNs = 0L

    private var gyroMagnitude = 0f
    private var gyroTimestampNs = 0L

    private var inMovement = false
    private var movementStartNs = 0L
    private var movementPeakMagnitude = 0f
    private var movementPeakTimeNs = 0L
    private val movementPeak = FloatArray(3)

    private val sequenceTimesNs = LongArray(MAX_TRACKED_MOVEMENTS)
    private var sequenceCount = 0
    private val lastMovementDirection = FloatArray(3)

    private var coolingDown = false
    private var cooldownUntilNs = 0L
    private var quietSinceNs = NOT_SET

    fun onGyroscope(x: Float, y: Float, z: Float, timestampNs: Long) {
        gyroMagnitude = sqrt(x * x + y * y + z * z)
        gyroTimestampNs = timestampNs
    }

    fun onAccelerometer(x: Float, y: Float, z: Float, timestampNs: Long) {
        val cfg = config
        val dtNs = timestampNs - lastAccelTimestampNs
        lastAccelTimestampNs = timestampNs

        if (!gravityInitialized || dtNs <= 0 || dtNs > MAX_SAMPLE_GAP_NS) {
            gravity[0] = x
            gravity[1] = y
            gravity[2] = z
            gravityInitialized = true
            inMovement = false
            return
        }

        val tau = (cfg.gravityTimeConstantMs * NS_PER_MS).toFloat()
        val alpha = tau / (tau + dtNs.toFloat())
        gravity[0] = alpha * gravity[0] + (1f - alpha) * x
        gravity[1] = alpha * gravity[1] + (1f - alpha) * y
        gravity[2] = alpha * gravity[2] + (1f - alpha) * z

        val lx = x - gravity[0]
        val ly = y - gravity[1]
        val lz = z - gravity[2]
        val linear = sqrt(lx * lx + ly * ly + lz * lz)

        val omega = if (timestampNs - gyroTimestampNs <= GYRO_MAX_AGE_NS) gyroMagnitude else 0f
        val threshold = cfg.accelerationThreshold
        val releaseLevel = threshold * cfg.releaseFactor

        if (coolingDown) {
            val calm = linear < releaseLevel && omega < cfg.angularVelocityThreshold * cfg.releaseFactor
            if (!calm) {
                quietSinceNs = NOT_SET
            } else if (quietSinceNs == NOT_SET) {
                quietSinceNs = timestampNs
            }
            if (timestampNs >= cooldownUntilNs &&
                quietSinceNs != NOT_SET &&
                timestampNs - quietSinceNs >= cfg.quietPeriodMs * NS_PER_MS
            ) {
                coolingDown = false
                inMovement = false
                sequenceCount = 0
            }
            return
        }

        val started = linear >= threshold ||
            (omega >= cfg.angularVelocityThreshold && linear >= threshold * cfg.gyroAssistFactor)

        if (inMovement) {
            // An abrupt reversal may never pass through low acceleration (the lagging gravity
            // estimate overshoots), so a direction flip also ends the stroke.
            val reversed = lx * movementPeak[0] + ly * movementPeak[1] + lz * movementPeak[2] < 0f
            if (!reversed && linear > movementPeakMagnitude) {
                movementPeakMagnitude = linear
                movementPeakTimeNs = timestampNs
                movementPeak[0] = lx
                movementPeak[1] = ly
                movementPeak[2] = lz
            }
            if (linear >= releaseLevel && !reversed) return

            inMovement = false
            if (timestampNs - movementStartNs <= cfg.maxMovementDurationMs * NS_PER_MS) {
                commitMovement(cfg)
            } else {
                sequenceCount = 0
            }
            if (coolingDown || !reversed || !started) return
        } else if (!started) {
            return
        }

        inMovement = true
        movementStartNs = timestampNs
        movementPeakMagnitude = linear
        movementPeakTimeNs = timestampNs
        movementPeak[0] = lx
        movementPeak[1] = ly
        movementPeak[2] = lz
    }

    /** Clears all state, e.g. after sensors were paused. Keeps the configuration. */
    fun reset() {
        gravityInitialized = false
        lastAccelTimestampNs = 0L
        gyroMagnitude = 0f
        gyroTimestampNs = 0L
        inMovement = false
        sequenceCount = 0
        coolingDown = false
        quietSinceNs = NOT_SET
    }

    private fun commitMovement(cfg: ShakeConfig) {
        val time = movementPeakTimeNs
        val windowNs = cfg.windowMs * NS_PER_MS

        var keepFrom = 0
        while (keepFrom < sequenceCount && time - sequenceTimesNs[keepFrom] > windowNs) keepFrom++
        if (keepFrom > 0) {
            sequenceTimesNs.copyInto(sequenceTimesNs, 0, keepFrom, sequenceCount)
            sequenceCount -= keepFrom
        }

        if (sequenceCount > 0) {
            if (time - sequenceTimesNs[sequenceCount - 1] < cfg.minMovementIntervalMs * NS_PER_MS) {
                return
            }
            if (directionCosine(lastMovementDirection, movementPeak) > cfg.maxDirectionCosine) {
                sequenceCount = 0
            }
        }

        if (sequenceCount == MAX_TRACKED_MOVEMENTS) {
            sequenceTimesNs.copyInto(sequenceTimesNs, 0, 1, sequenceCount)
            sequenceCount--
        }
        sequenceTimesNs[sequenceCount++] = time
        movementPeak.copyInto(lastMovementDirection)

        if (sequenceCount >= cfg.minMovements) {
            sequenceCount = 0
            coolingDown = true
            cooldownUntilNs = time + cfg.cooldownMs * NS_PER_MS
            quietSinceNs = NOT_SET
            onShakeDetected()
        }
    }

    private fun directionCosine(a: FloatArray, b: FloatArray): Float {
        val dot = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
        val norms = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]) *
            sqrt(b[0] * b[0] + b[1] * b[1] + b[2] * b[2])
        return if (norms > 0f) dot / norms else 1f
    }

    private companion object {
        const val NS_PER_MS = 1_000_000L
        const val NOT_SET = Long.MIN_VALUE
        const val MAX_TRACKED_MOVEMENTS = 16
        const val MAX_SAMPLE_GAP_NS = 500L * NS_PER_MS
        const val GYRO_MAX_AGE_NS = 100L * NS_PER_MS
    }
}
