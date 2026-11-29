package screen.black.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import screen.black.app.permissions.MiuiBackgroundPopup
import screen.black.app.preferences.AppPreferences
import screen.black.app.preferences.DetectionSettings
import screen.black.app.service.MotionDetectionService
import screen.black.app.state.MonitoringStateRepository
import screen.black.app.ui.screens.DeviceCapabilities
import screen.black.app.ui.screens.MainScreen
import screen.black.app.ui.screens.PermissionStatus
import screen.black.app.ui.theme.BlackscreenTheme

class MainActivity : ComponentActivity() {

    private lateinit var preferences: AppPreferences
    private lateinit var capabilities: DeviceCapabilities

    private var permissions by mutableStateOf(PermissionStatus(overlayGranted = false, notificationsGranted = false))
    private var detectionSettings by mutableStateOf(DetectionSettings())

    /** Set when the user pressed Start but first had to grant the overlay permission in Settings. */
    private var startPendingOverlayPermission = false

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshPermissions()
            continueStart()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        preferences = AppPreferences(this)
        detectionSettings = preferences.detectionSettings
        startPendingOverlayPermission = savedInstanceState?.getBoolean(KEY_PENDING_START) ?: false
        val sensorManager = getSystemService(SensorManager::class.java)
        capabilities = DeviceCapabilities(
            hasAccelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null,
            hasGyroscope = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null,
        )
        refreshPermissions()

        // Monitoring was on but the process died and the system could not restart the service.
        if (savedInstanceState == null &&
            preferences.monitoringRequested &&
            !MonitoringStateRepository.status.value.serviceRunning &&
            permissions.overlayGranted
        ) {
            MotionDetectionService.start(this)
        }

        setContent {
            BlackscreenTheme {
                val status by MonitoringStateRepository.status.collectAsState()
                MainScreen(
                    status = status,
                    capabilities = capabilities,
                    permissions = permissions,
                    settings = detectionSettings,
                    onStartMonitoring = ::onStartClicked,
                    onStopMonitoring = { MotionDetectionService.stop(this) },
                    onGrantOverlayPermission = ::openOverlaySettings,
                    onGrantBackgroundPopup = ::openBackgroundPopupSettings,
                    onOpenNotificationSettings = ::openNotificationSettings,
                    onDismissError = MonitoringStateRepository::clearError,
                    onSettingsChange = ::updateSettings,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
        if (startPendingOverlayPermission && permissions.overlayGranted) {
            startPendingOverlayPermission = false
            startMonitoring()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_PENDING_START, startPendingOverlayPermission)
    }

    private fun onStartClicked() {
        MonitoringStateRepository.clearError()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            // Monitoring continues regardless of the answer; see continueStart().
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        continueStart()
    }

    private fun continueStart() {
        if (!Settings.canDrawOverlays(this)) {
            startPendingOverlayPermission = true
            openOverlaySettings()
            return
        }
        startMonitoring()
    }

    private fun startMonitoring() {
        MotionDetectionService.start(this)
    }

    private fun updateSettings(settings: DetectionSettings) {
        val sanitized = settings.sanitized()
        detectionSettings = sanitized
        preferences.detectionSettings = sanitized
    }

    private fun refreshPermissions() {
        permissions = PermissionStatus(
            overlayGranted = Settings.canDrawOverlays(this),
            notificationsGranted = NotificationManagerCompat.from(this).areNotificationsEnabled(),
            backgroundPopupAllowed = MiuiBackgroundPopup.isAllowed(this),
        )
    }

    private fun openOverlaySettings() {
        val appSpecific = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:$packageName".toUri())
        if (!tryStartActivity(appSpecific)) {
            tryStartActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
    }

    private fun openBackgroundPopupSettings() {
        if (!MiuiBackgroundPopup.openSettings(this)) {
            tryStartActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()),
            )
        }
    }

    private fun openNotificationSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        tryStartActivity(intent)
    }

    private fun tryStartActivity(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }

    private companion object {
        const val KEY_PENDING_START = "pending_start"
    }
}
