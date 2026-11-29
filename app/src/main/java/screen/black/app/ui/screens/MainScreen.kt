package screen.black.app.ui.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import screen.black.app.R
import screen.black.app.overlay.BlackScreenOverlay
import screen.black.app.overlay.BlackScreenState
import screen.black.app.preferences.DetectionSettings
import screen.black.app.state.MonitoringError
import screen.black.app.state.MonitoringStatus
import screen.black.app.ui.theme.BlackscreenTheme
import kotlin.math.roundToInt

data class DeviceCapabilities(
    val hasAccelerometer: Boolean,
    val hasGyroscope: Boolean,
)

data class PermissionStatus(
    val overlayGranted: Boolean,
    val notificationsGranted: Boolean,
    /** False when MIUI is blocking background activity launches. Null on devices without that switch. */
    val backgroundPopupAllowed: Boolean? = null,
)

@Composable
fun MainScreen(
    status: MonitoringStatus,
    capabilities: DeviceCapabilities,
    permissions: PermissionStatus,
    settings: DetectionSettings,
    onStartMonitoring: () -> Unit,
    onStopMonitoring: () -> Unit,
    onGrantOverlayPermission: () -> Unit,
    onGrantBackgroundPopup: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onDismissError: () -> Unit,
    onSettingsChange: (DetectionSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(modifier = modifier.fillMaxSize()) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(R.string.app_subtitle),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            MonitoringButtons(
                running = status.serviceRunning,
                canStart = capabilities.hasAccelerometer,
                onStart = onStartMonitoring,
                onStop = onStopMonitoring,
            )

            status.lastError?.let { ErrorCard(it, onDismissError) }

            if (!permissions.overlayGranted) {
                WarningCard(
                    title = stringResource(R.string.overlay_permission_title),
                    text = stringResource(R.string.overlay_permission_text),
                    actionLabel = stringResource(R.string.grant_permission),
                    onAction = onGrantOverlayPermission,
                )
            }
            if (permissions.backgroundPopupAllowed == false) {
                WarningCard(
                    title = stringResource(R.string.background_popup_title),
                    text = stringResource(R.string.background_popup_text),
                    actionLabel = stringResource(R.string.open_background_popup_settings),
                    onAction = onGrantBackgroundPopup,
                )
            }
            if (!permissions.notificationsGranted) {
                WarningCard(
                    title = null,
                    text = stringResource(R.string.notification_permission_text),
                    actionLabel = stringResource(R.string.open_notification_settings),
                    onAction = onOpenNotificationSettings,
                )
            }

            StatusCard(status, capabilities, permissions)
            SensitivityCard(settings, onSettingsChange)

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.instructions), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        stringResource(R.string.recovery_hint, BlackScreenOverlay.RECOVERY_TAP_COUNT),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun MonitoringButtons(
    running: Boolean,
    canStart: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (running) {
            FilledTonalButton(
                onClick = {},
                enabled = false,
                modifier = Modifier.fillMaxWidth().height(56.dp),
            ) {
                Text(stringResource(R.string.monitoring_active), style = MaterialTheme.typography.titleMedium)
            }
            OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                Text(stringResource(R.string.stop_monitoring))
            }
        } else {
            Button(
                onClick = onStart,
                enabled = canStart,
                modifier = Modifier.fillMaxWidth().height(56.dp),
            ) {
                Text(stringResource(R.string.start_monitoring), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun StatusCard(
    status: MonitoringStatus,
    capabilities: DeviceCapabilities,
    permissions: PermissionStatus,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.status_title), style = MaterialTheme.typography.titleMedium)
            StatusRow(
                label = R.string.status_service,
                value = when {
                    !status.serviceRunning -> R.string.value_stopped
                    status.sensorsActive -> R.string.value_running
                    else -> R.string.value_paused_screen_off
                },
                ok = status.serviceRunning,
            )
            StatusRow(
                label = R.string.status_black_screen,
                value = if (status.blackScreenState == BlackScreenState.BLACK_SCREEN_ENABLED) {
                    R.string.value_active
                } else {
                    R.string.value_off
                },
                ok = null,
            )
            StatusRow(
                label = R.string.status_accelerometer,
                value = if (capabilities.hasAccelerometer) R.string.value_available else R.string.value_unavailable,
                ok = capabilities.hasAccelerometer,
            )
            StatusRow(
                label = R.string.status_gyroscope,
                value = if (capabilities.hasGyroscope) R.string.value_available else R.string.value_gyro_unavailable,
                ok = capabilities.hasGyroscope,
            )
            StatusRow(
                label = R.string.status_overlay_permission,
                value = if (permissions.overlayGranted) R.string.value_granted else R.string.value_not_granted,
                ok = permissions.overlayGranted,
            )
            StatusRow(
                label = R.string.status_notifications,
                value = if (permissions.notificationsGranted) R.string.value_granted else R.string.value_not_granted,
                ok = permissions.notificationsGranted,
            )
        }
    }
}

/** [ok]: true = good (green), false = problem (error color), null = neutral. */
@Composable
private fun StatusRow(@StringRes label: Int, @StringRes value: Int, ok: Boolean?) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.padding(horizontal = 8.dp))
        Text(
            text = stringResource(value),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = when (ok) {
                true -> OkGreen
                false -> MaterialTheme.colorScheme.error
                null -> MaterialTheme.colorScheme.onSurface
            },
        )
    }
}

@Composable
private fun SensitivityCard(settings: DetectionSettings, onSettingsChange: (DetectionSettings) -> Unit) {
    var showAdvanced by rememberSaveable { mutableStateOf(false) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.sensitivity_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.sensitivity_value, settings.sensitivity, DetectionSettings.MAX_SENSITIVITY),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Slider(
                value = settings.sensitivity.toFloat(),
                onValueChange = { onSettingsChange(settings.copy(sensitivity = it.roundToInt())) },
                valueRange = DetectionSettings.MIN_SENSITIVITY.toFloat()..DetectionSettings.MAX_SENSITIVITY.toFloat(),
                steps = DetectionSettings.MAX_SENSITIVITY - DetectionSettings.MIN_SENSITIVITY - 1,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.sensitivity_low), style = MaterialTheme.typography.labelMedium)
                Text(stringResource(R.string.sensitivity_high), style = MaterialTheme.typography.labelMedium)
            }

            TextButton(onClick = { showAdvanced = !showAdvanced }) {
                Text(stringResource(if (showAdvanced) R.string.advanced_hide else R.string.advanced_show))
            }

            if (showAdvanced) {
                Text(
                    stringResource(
                        R.string.advanced_thresholds,
                        settings.accelerationThreshold,
                        settings.angularVelocityThreshold,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LabeledSlider(
                    label = stringResource(R.string.advanced_min_movements, settings.minMovements),
                    value = settings.minMovements.toFloat(),
                    range = DetectionSettings.MIN_MOVEMENTS_RANGE.let { it.first.toFloat()..it.last.toFloat() },
                    steps = DetectionSettings.MIN_MOVEMENTS_RANGE.let { it.last - it.first - 1 },
                    onChange = { onSettingsChange(settings.copy(minMovements = it.roundToInt())) },
                )
                LabeledSlider(
                    label = stringResource(R.string.advanced_window, settings.windowMs.toInt()),
                    value = settings.windowMs.toFloat(),
                    range = DetectionSettings.WINDOW_RANGE_MS.let { it.first.toFloat()..it.last.toFloat() },
                    steps = DetectionSettings.WINDOW_RANGE_MS.let { ((it.last - it.first) / 100 - 1).toInt() },
                    onChange = { onSettingsChange(settings.copy(windowMs = roundTo100(it))) },
                )
                LabeledSlider(
                    label = stringResource(R.string.advanced_cooldown, settings.cooldownMs.toInt()),
                    value = settings.cooldownMs.toFloat(),
                    range = DetectionSettings.COOLDOWN_RANGE_MS.let { it.first.toFloat()..it.last.toFloat() },
                    steps = DetectionSettings.COOLDOWN_RANGE_MS.let { ((it.last - it.first) / 100 - 1).toInt() },
                    onChange = { onSettingsChange(settings.copy(cooldownMs = roundTo100(it))) },
                )
                OutlinedButton(onClick = { onSettingsChange(DetectionSettings()) }) {
                    Text(stringResource(R.string.reset_defaults))
                }
            }
        }
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onChange: (Float) -> Unit,
) {
    Column {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Slider(value = value, onValueChange = onChange, valueRange = range, steps = steps)
    }
}

@Composable
private fun ErrorCard(error: MonitoringError, onDismiss: () -> Unit) {
    val text = when (error) {
        MonitoringError.ACCELEROMETER_UNAVAILABLE -> R.string.error_accelerometer_unavailable
        MonitoringError.SENSOR_REGISTRATION_FAILED -> R.string.error_sensor_registration_failed
        MonitoringError.OVERLAY_PERMISSION_MISSING -> R.string.error_overlay_permission_missing
        MonitoringError.OVERLAY_FAILED -> R.string.error_overlay_failed
        MonitoringError.FOREGROUND_START_NOT_ALLOWED -> R.string.error_foreground_not_allowed
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(stringResource(text), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.dismiss))
            }
        }
    }
}

@Composable
private fun WarningCard(title: String?, text: String, actionLabel: String, onAction: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            title?.let { Text(it, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold) }
            Text(text, style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onAction) { Text(actionLabel) }
        }
    }
}

private fun roundTo100(value: Float): Long = (value / 100f).roundToInt() * 100L

private val OkGreen = Color(0xFF2E9E5B)

@Preview(showBackground = true)
@Composable
private fun MainScreenPreview() {
    BlackscreenTheme {
        MainScreen(
            status = MonitoringStatus(serviceRunning = true, sensorsActive = true, gyroscopeInUse = true),
            capabilities = DeviceCapabilities(hasAccelerometer = true, hasGyroscope = true),
            permissions = PermissionStatus(overlayGranted = true, notificationsGranted = false),
            settings = DetectionSettings(),
            onStartMonitoring = {},
            onStopMonitoring = {},
            onGrantOverlayPermission = {},
            onGrantBackgroundPopup = {},
            onOpenNotificationSettings = {},
            onDismissError = {},
            onSettingsChange = {},
        )
    }
}
