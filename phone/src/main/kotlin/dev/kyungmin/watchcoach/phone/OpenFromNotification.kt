package dev.kyungmin.watchcoach.phone

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.ActivityResultLauncher
import androidx.core.content.ContextCompat

/**
 * A notification tap opens the app the way the launcher icon does: the running task comes forward as it was,
 * and a fresh start happens only when the app is not running.
 */
internal fun openAppIntent(context: Context): Intent =
    Intent(context, MainActivity::class.java)
        .setAction(Intent.ACTION_MAIN)
        .addCategory(Intent.CATEGORY_LAUNCHER)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

internal fun openAppPendingIntent(context: Context): PendingIntent =
    PendingIntent.getActivity(
        context, 0, openAppIntent(context),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

/** The notification permission is asked with the plain system prompt exactly once, whatever the answer. */
internal class NotificationPermissionGate(private val prefs: SharedPreferences) {
    fun shouldAsk(sdkInt: Int, granted: Boolean): Boolean =
        sdkInt >= 33 && !granted && !prefs.getBoolean(KEY_ASKED, false)

    fun markAsked() {
        prefs.edit().putBoolean(KEY_ASKED, true).apply()
    }

    companion object {
        private const val KEY_ASKED = "notificationsAsked"
        fun prefs(context: Context): SharedPreferences = context.getSharedPreferences("permissions", Context.MODE_PRIVATE)
    }
}

internal fun requestNotificationsIfNeeded(context: Context, prompt: ActivityResultLauncher<String>) {
    val gate = NotificationPermissionGate(NotificationPermissionGate.prefs(context))
    val granted = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    if (!gate.shouldAsk(Build.VERSION.SDK_INT, granted)) return
    gate.markAsked()
    runCatching { prompt.launch(Manifest.permission.POST_NOTIFICATIONS) }
}
