package dev.kyungmin.watchcoach.updates

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.work.ForegroundInfo

internal object OtaNotifications {
    private const val CHANNEL = "watchcoach-updates"
    private const val PROGRESS = 7301
    private const val INSTALL = 7302
    private fun builder(context: Context): Notification.Builder {
        val ctx = OtaLocale.wrap(context)
        val title = ctx.getString(R.string.ota_notif_title)
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_DEFAULT))
        return Notification.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
    }
    fun foreground(context: Context) = ForegroundInfo(PROGRESS,
        builder(context).setContentText(OtaLocale.wrap(context).getString(R.string.ota_notif_downloading)).setOngoing(true).build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    fun offerInstall(context: Context, state: OtaDeviceState) {
        val intent = Intent(context, OtaInstallActivity::class.java).putExtra("id", state.id)
        offer(context, intent, OtaLocale.wrap(context).getString(R.string.ota_notif_offer_version, state.targetName))
    }
    fun offer(context: Context, intent: Intent, text: String) {
        val pending = PendingIntent.getActivity(context, INSTALL, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        runCatching { context.getSystemService(NotificationManager::class.java).notify(INSTALL,
            builder(context).setContentText(text).setContentIntent(pending).setAutoCancel(true).build()) }
    }
    fun clear(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(INSTALL)
}
