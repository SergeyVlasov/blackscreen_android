package screen.black.app.sensors

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class MotionDetectorTest {

    private var events = 0
    private var timeNs = 0L
    private val detector = MotionDetector(ShakeConfig()) { events++ }

    @Test
    fun vigorousShakeTriggersOnce() {
        still(1000)
        shake(amplitude = 25f, frequencyHz = 4f, durationMs = 1000)
        still(2000)
        assertEquals(1, events)
    }

    @Test
    fun abruptSquareWaveShakeTriggersOnce() {
        still(1000)
        // Held pushes with instant reversals: the lagging gravity estimate makes the signal
        // overshoot instead of settling between strokes.
        val holds = intArrayOf(5, 4, 4, 4, 5, 4)
        val gaps = intArrayOf(2, 4, 3, 2, 2, 4)
        repeat(6) { stroke ->
            val x = if (stroke % 2 == 0) 25f else -25f
            repeat(holds[stroke]) { sample(x, 0f, GRAVITY) }
            repeat(gaps[stroke]) { sample(0f, 0f, GRAVITY) }
        }
        still(2000)
        assertEquals(1, events)
    }

    @Test
    fun continuousShakingDoesNotRetrigger() {
        still(1000)
        shake(amplitude = 25f, frequencyHz = 4f, durationMs = 5000)
        still(2000)
        assertEquals(1, events)
    }

    @Test
    fun twoSeparateShakesTriggerTwice() {
        still(1000)
        shake(amplitude = 25f, frequencyHz = 4f, durationMs = 1000)
        still(2500)
        shake(amplitude = 25f, frequencyHz = 4f, durationMs = 1000)
        still(1000)
        assertEquals(2, events)
    }

    @Test
    fun shakeDuringCooldownIsIgnored() {
        still(1000)
        shake(amplitude = 25f, frequencyHz = 4f, durationMs = 800)
        still(400)
        shake(amplitude = 25f, frequencyHz = 4f, durationMs = 600)
        still(2000)
        assertEquals(1, events)
    }

    @Test
    fun singleBumpIsIgnored() {
        still(1000)
        sample(0f, 0f, GRAVITY + 35f)
        sample(0f, 0f, GRAVITY - 15f)
        still(2000)
        assertEquals(0, events)
    }

    @Test
    fun repeatedSameDirectionImpactsAreIgnored() {
        still(1000)
        repeat(10) {
            sample(0f, 0f, GRAVITY + 20f)
            sample(0f, 0f, GRAVITY + 18f)
            still(450)
        }
        assertEquals(0, events)
    }

    @Test
    fun gentleMovementIsIgnored() {
        still(1000)
        shake(amplitude = 6f, frequencyHz = 2f, durationMs = 4000)
        assertEquals(0, events)
    }

    @Test
    fun continuousVibrationTriggersAtMostOnce() {
        still(1000)
        shake(amplitude = 20f, frequencyHz = 13f, durationMs = 6000)
        still(1000)
        assert(events <= 1) { "vibration produced $events events" }
    }

    @Test
    fun gyroscopeAssistsModerateRotationalShake() {
        still(1000)
        shake(amplitude = 11f, frequencyHz = 4f, durationMs = 1200, gyro = 7f)
        assertEquals(1, events)
    }

    @Test
    fun moderateShakeWithoutGyroscopeIsIgnored() {
        still(1000)
        shake(amplitude = 11f, frequencyHz = 4f, durationMs = 1200)
        assertEquals(0, events)
    }

    @Test
    fun higherSensitivityDetectsModerateShake() {
        detector.config = ShakeConfig(accelerationThreshold = 9f)
        still(1000)
        shake(amplitude = 11f, frequencyHz = 4f, durationMs = 1200)
        assertEquals(1, events)
    }

    @Test
    fun orientationChangeIsIgnored() {
        still(1000)
        // Rotate the phone 90° over half a second: gravity moves from Z to X.
        val steps = 500 / PERIOD_MS
        for (i in 0..steps) {
            val angle = (PI / 2 * i / steps).toFloat()
            sample(GRAVITY * sin(angle), 0f, GRAVITY * kotlin.math.cos(angle))
        }
        still(2000, x = GRAVITY, z = 0f)
        assertEquals(0, events)
    }

    private fun shake(amplitude: Float, frequencyHz: Float, durationMs: Long, gyro: Float = 0f) {
        val start = timeNs
        val end = start + durationMs * 1_000_000
        while (timeNs < end) {
            val t = (timeNs - start) / 1e9
            val phase = sin(2 * PI * frequencyHz * t).toFloat()
            if (gyro > 0f) detector.onGyroscope(0f, 0f, gyro * phase, timeNs)
            sample(amplitude * phase, 0f, GRAVITY)
        }
    }

    private fun still(durationMs: Long, x: Float = 0f, z: Float = GRAVITY) {
        val end = timeNs + durationMs * 1_000_000
        while (timeNs < end) {
            detector.onGyroscope(0f, 0f, 0f, timeNs)
            sample(x, 0f, z)
        }
    }

    private fun sample(x: Float, y: Float, z: Float) {
        detector.onAccelerometer(x, y, z, timeNs)
        timeNs += PERIOD_MS * 1_000_000
    }

    private companion object {
        const val GRAVITY = 9.81f
        const val PERIOD_MS = 30L
    }
}
