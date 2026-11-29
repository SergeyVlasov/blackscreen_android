package screen.black.app.service

import android.app.KeyguardManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import screen.black.app.notification.NotificationHelper
import screen.black.app.overlay.BlackScreenController
import screen.black.app.preferences.AppPreferences
import screen.black.app.sensors.MotionDetector
import screen.black.app.state.MonitoringError
import screen.black.app.state.MonitoringStateRepository

/**
 * Foreground service that watches the motion sensors and toggles the black screen on a shake.
 *
 * Sensor callbacks run on a dedicated [HandlerThread]. The black screen is only touched on the
 * main thread, and this service is not stopped or recreated when the black screen appears.
 * Sensors are paused while the screen is off. [screen.black.app.blackscreen.BlackScreenActivity]
 * keeps the screen on with a window flag; the overlay fallback holds its screen-on lock only
 * while that overlay is visible. The power button can still turn the screen off.
 */
class MotionDetectionService : Service() {

    private lateinit var preferences: AppPreferences
    private lateinit var notificationHelper: NotificationHelper
    private lateinit var controller: BlackScreenController
    private lateinit var detector: MotionDetector
    private lateinit var sensorManager: SensorManager
    private lateinit var sensorThread: HandlerThread
    private lateinit var sensorHandler: Handler
    private val mainHandler = Handler(Looper.getMainLooper())

    private var accelerometer: Sensor? = null
    private var gyroscope: Sensor? = null
    private var preferencesListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    private var monitoring = false
    private var sensorsRegistered = false
    private var screenReceiverRegistered = false

    @Volatile
    private var lastAccelerometerEventMs = 0L

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val v = event.values
            when (event.sensor.type) {
                Sensor.TYPE_ACCELEROMETER -> {
                    lastAccelerometerEventMs = SystemClock.elapsedRealtime()
                    detector.onAccelerometer(v[0], v[1], v[2], event.timestamp)
                }
                Sensor.TYPE_GYROSCOPE -> detector.onGyroscope(v[0], v[1], v[2], event.timestamp)
            }
        }

        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> unregisterSensors()
                Intent.ACTION_SCREEN_ON -> if (monitoring) registerSensors()
            }
        }
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (!monitoring) return
            controller.verifyPermission()
            if (sensorsRegistered &&
                SystemClock.elapsedRealtime() - lastAccelerometerEventMs > SENSOR_STALL_TIMEOUT_MS
            ) {
                Log.w(TAG, "Accelerometer stopped delivering events, re-registering")
                unregisterSensors()
                if (!registerSensors()) {
                    // Without sensors a shake can no longer remove the overlay; never leave the user stuck.
                    controller.disable()
                }
            }
            mainHandler.postDelayed(this, WATCHDOG_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        preferences = AppPreferences(this)
        notificationHelper = NotificationHelper(this).also { it.ensureChannel() }
        controller = BlackScreenController(this) { state -> notificationHelper.update(state) }
        detector = MotionDetector(preferences.detectionSettings.toShakeConfig()) {
            mainHandler.post(::onShakeDetected)
        }
        sensorManager = getSystemService(SensorManager::class.java)
        sensorThread = HandlerThread("BlackScreenSensors").apply { start() }
        sensorHandler = Handler(sensorThread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopMonitoring()
                return START_NOT_STICKY
            }
            ACTION_RESTORE_DISPLAY -> {
                if (!monitoring) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                controller.disable()
            }
            else -> {
                // ACTION_START, or a null intent when the system restarts the sticky service.
                if (intent == null && !preferences.monitoringRequested) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (!promoteToForeground()) {
                    MonitoringStateRepository.update {
                        it.copy(lastError = MonitoringError.FOREGROUND_START_NOT_ALLOWED)
                    }
                    shutdown()
                    stopSelf()
                    return START_NOT_STICKY
                }
                startMonitoring()
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        shutdown()
        sensorThread.quitSafely()
        super.onDestroy()
    }

    private fun promoteToForeground(): Boolean = try {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(
            this,
            NotificationHelper.NOTIFICATION_ID,
            notificationHelper.build(controller.state),
            type,
        )
        true
    } catch (e: IllegalStateException) {
        // ForegroundServiceStartNotAllowedException (Android 12+) extends IllegalStateException.
        Log.e(TAG, "Not allowed to start foreground service", e)
        false
    } catch (e: SecurityException) {
        Log.e(TAG, "Missing foreground service permission", e)
        false
    }

    private fun startMonitoring() {
        if (monitoring) return

        val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (accel == null) {
            failAndStop(MonitoringError.ACCELEROMETER_UNAVAILABLE)
            return
        }
        accelerometer = accel
        gyroscope = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

        monitoring = true
        preferences.monitoringRequested = true
        preferencesListener = preferences.registerDetectionSettingsListener { settings ->
            detector.config = settings.toShakeConfig()
        }
        detector.config = preferences.detectionSettings.toShakeConfig()

        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        screenReceiverRegistered = true

        MonitoringStateRepository.update {
            it.copy(serviceRunning = true, blackScreenState = controller.state, lastError = null)
        }

        if (getSystemService(PowerManager::class.java).isInteractive && !registerSensors()) {
            failAndStop(MonitoringError.SENSOR_REGISTRATION_FAILED)
            return
        }
        mainHandler.postDelayed(watchdog, WATCHDOG_INTERVAL_MS)
    }

    private fun registerSensors(): Boolean {
        if (sensorsRegistered) return true
        val accel = accelerometer ?: return false

        detector.reset()
        lastAccelerometerEventMs = SystemClock.elapsedRealtime()
        val accelOk = sensorManager.registerListener(
            sensorListener, accel, SAMPLING_PERIOD_US, MAX_REPORT_LATENCY_US, sensorHandler,
        )
        if (!accelOk) {
            Log.e(TAG, "Accelerometer registration failed")
            sensorManager.unregisterListener(sensorListener)
            return false
        }
        val gyroOk = gyroscope?.let {
            sensorManager.registerListener(
                sensorListener, it, SAMPLING_PERIOD_US, MAX_REPORT_LATENCY_US, sensorHandler,
            )
        } ?: false
        if (gyroscope != null && !gyroOk) Log.w(TAG, "Gyroscope registration failed, using accelerometer only")

        sensorsRegistered = true
        MonitoringStateRepository.update { it.copy(sensorsActive = true, gyroscopeInUse = gyroOk) }
        return true
    }

    private fun unregisterSensors() {
        if (!sensorsRegistered) return
        sensorManager.unregisterListener(sensorListener)
        sensorsRegistered = false
        MonitoringStateRepository.update { it.copy(sensorsActive = false, gyroscopeInUse = false) }
    }

    private fun onShakeDetected() {
        if (!monitoring) return
        // The black screen sits below the lock screen; toggling it there would be invisible.
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
        controller.toggle()
    }

    private fun failAndStop(error: MonitoringError) {
        Log.e(TAG, "Monitoring failed: $error")
        preferences.monitoringRequested = false
        shutdown()
        MonitoringStateRepository.update { it.copy(lastError = error) }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopMonitoring() {
        preferences.monitoringRequested = false
        shutdown()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Releases everything. Idempotent; also runs when the system destroys the service. */
    private fun shutdown() {
        mainHandler.removeCallbacks(watchdog)
        controller.release()
        unregisterSensors()
        if (screenReceiverRegistered) {
            unregisterReceiver(screenReceiver)
            screenReceiverRegistered = false
        }
        preferencesListener?.let(preferences::unregisterListener)
        preferencesListener = null
        monitoring = false
        MonitoringStateRepository.update {
            it.copy(serviceRunning = false, sensorsActive = false, gyroscopeInUse = false)
        }
    }

    companion object {
        const val ACTION_START = "screen.black.app.action.START"
        const val ACTION_STOP = "screen.black.app.action.STOP"
        const val ACTION_RESTORE_DISPLAY = "screen.black.app.action.RESTORE_DISPLAY"

        /** ~33 Hz: a shake is 2–6 Hz, so this resolves each stroke while keeping sensor power low. */
        private const val SAMPLING_PERIOD_US = 30_000
        /** Lets the sensor hub batch samples; adds at most 50 ms of latency. */
        private const val MAX_REPORT_LATENCY_US = 50_000
        private const val WATCHDOG_INTERVAL_MS = 5_000L
        private const val SENSOR_STALL_TIMEOUT_MS = 5_000L
        private const val TAG = "MotionDetectionService"

        /** Must be called while the app is in the foreground (Android 12+ background-start rules). */
        fun start(context: Context) {
            val intent = Intent(context, MotionDetectionService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            AppPreferences(context).monitoringRequested = false
            context.stopService(Intent(context, MotionDetectionService::class.java))
        }
    }
}
