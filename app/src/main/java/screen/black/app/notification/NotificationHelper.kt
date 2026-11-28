package screen.black.app.notification

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import screen.black.app.MainActivity
import screen.black.app.R
import screen.black.app.overlay.BlackScreenState
import screen.black.app.service.MotionDetectionService

class NotificationHelper(context: Context) {

    private val appContext = context.applicationContext
    private val notificationManager = appContext.getSystemService(NotificationManager::class.java)

    fun ensureChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            appContext.getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = appContext.getString(R.string.notification_channel_description)
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        notificationManager.createNotificationChannel(channel)
    }

    fun build(state: BlackScreenState): Notification {
        val builder = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(appContext.getString(R.string.app_name))
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        if (state == BlackScreenState.BLACK_SCREEN_ENABLED) {
            builder
                .setContentText(appContext.getString(R.string.notification_text_active))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .addAction(
                    R.drawable.ic_notification,
                    appContext.getString(R.string.action_turn_screen_on),
                    serviceIntent(MotionDetectionService.ACTION_RESTORE_DISPLAY, REQUEST_RESTORE),
                )
                .addAction(
                    R.drawable.ic_notification,
                    appContext.getString(R.string.action_stop_monitoring),
                    serviceIntent(MotionDetectionService.ACTION_STOP, REQUEST_STOP),
                )
        } else {
            builder
                .setContentText(appContext.getString(R.string.notification_text_waiting))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .addAction(
                    R.drawable.ic_notification,
                    appContext.getString(R.string.action_stop),
                    serviceIntent(MotionDetectionService.ACTION_STOP, REQUEST_STOP),
                )
        }
        return builder.build()
    }

    /** Re-posts the foreground notification. Silently skipped if notifications are not allowed. */
    fun update(state: BlackScreenState) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        notificationManager.notify(NOTIFICATION_ID, build(state))
    }

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(appContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            appContext,
            REQUEST_OPEN_APP,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun serviceIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(appContext, MotionDetectionService::class.java).setAction(action)
        return PendingIntent.getService(
            appContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val CHANNEL_ID = "monitoring"
        const val NOTIFICATION_ID = 1001
        private const val REQUEST_OPEN_APP = 1
        private const val REQUEST_RESTORE = 2
        private const val REQUEST_STOP = 3
    }
}
