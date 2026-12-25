package dev.kyungmin.watchcoach.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status

/**
 * Builds and manages the foreground service notification channel and Wear Ongoing Activity.
 */
internal class WearForegroundNotifier(private val service: Service) {
    /**
     * WEAR-001: when the watch falls back to the watch face, a plain service notification leaves no way back to the
     * running workout. As an Ongoing Activity it shows on the watch face / recents and one tap reopens the workout.
     */
    private val foregroundNotification: Notification by lazy {
        val open = PendingIntent.getActivity(
            service,
            0,
            Intent(service, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(service, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(service.getString(R.string.app_name))
            .setContentText(service.getString(R.string.watch_notif_working))
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setContentIntent(open)
        runCatching {
            OngoingActivity.Builder(service.applicationContext, NOTIFICATION_ID, builder)
                .setStaticIcon(android.R.drawable.ic_media_play)
                .setTouchIntent(open)
                .setStatus(Status.Builder().addTemplate(service.getString(R.string.watch_ongoing_status)).build())
                .build()
                .apply(service.applicationContext)
        }.onFailure { Log.w(TAG, "Ongoing activity unavailable; plain foreground notification kept", it) }
        builder.build()
    }

    fun createChannel() {
        service.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, service.getString(R.string.watch_notif_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    fun enterForeground(@Suppress("UNUSED_PARAMETER") isEmulator: Boolean) {
        // WearWorkoutService declares only foregroundServiceType="health"; HIGH_SAMPLING_RATE_SENSORS
        // (an install-time permission) satisfies Android 14+ health FGS on both physical watches and
        // emulators without needing runtime BODY_SENSORS or opting into dataSync's 6h cap.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            service.startForeground(
                NOTIFICATION_ID,
                foregroundNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH,
            )
        } else {
            service.startForeground(NOTIFICATION_ID, foregroundNotification)
        }
    }

    fun stopForeground() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            service.stopForeground(true)
        }
    }

    companion object {
        private const val TAG = "WatchCoachCapture"
        private const val CHANNEL_ID = "watchcoach_wear_workout"
        private const val NOTIFICATION_ID = 4102
    }
}
