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

internal const val EXTRA_OPEN_ACTIVE_WORKOUT = "dev.kyungmin.watchcoach.phone.OPEN_ACTIVE_WORKOUT"

/** Reuse the workout activity if a settings screen is above it in the same task. */
internal fun openWorkoutIntent(context: Context): Intent =
    Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(EXTRA_OPEN_ACTIVE_WORKOUT, true)

internal fun openWorkoutPendingIntent(context: Context): PendingIntent =
    PendingIntent.getActivity(
        context, 1, openWorkoutIntent(context),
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
