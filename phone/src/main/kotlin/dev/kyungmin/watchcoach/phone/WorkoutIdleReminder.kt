package dev.kyungmin.watchcoach.phone

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import dev.kyungmin.watchcoach.core.WorkoutSessionReducer
import dev.kyungmin.watchcoach.core.WorkoutSnapshot

/**
 * One reminder per idle period after every planned set is done. The timestamp lives apart from the
 * snapshot so a background rest transition does not count as the user touching the workout.
 */
internal object WorkoutIdleReminder {
    const val IDLE_MS = 10 * 60_000L
    const val REMINDER_ID = 4102
    private const val PREFS = "workout-idle-reminder"
    private const val KEY_SESSION = "session"
    private const val KEY_LAST_ACTIVITY = "lastActivityMs"
    private const val KEY_NOTIFIED = "notified"
    internal const val EXTRA_OPEN_ACTIVE_WORKOUT = "dev.kyungmin.watchcoach.phone.OPEN_ACTIVE_WORKOUT"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun allSetsDone(snapshot: WorkoutSnapshot): Boolean =
        snapshot.plannedSets.isNotEmpty() && snapshot.plannedSets.any { it.completed } &&
            WorkoutSessionReducer.nextPendingSet(snapshot) == null

    // Idle time is measured on the monotonic elapsed clock, so a wall-clock change cannot skip or delay the reminder.
    private fun fallbackActivityElapsed(snapshot: WorkoutSnapshot, nowMs: Long, nowElapsedMs: Long): Long {
        val anchorMs = snapshot.restEndAtMs.takeIf { it in 1..nowMs } ?: snapshot.startedAtMs.coerceAtMost(nowMs)
        return (nowElapsedMs - (nowMs - anchorMs).coerceAtLeast(0L)).coerceAtLeast(0L)
    }

    /** A real workout change (set, edit, add/remove, pause) starts a fresh idle period. */
    fun markActivity(context: Context, sessionId: String, atElapsedMs: Long = SystemClock.elapsedRealtime()) {
        val prefs = prefs(context)
        val hadReminder = prefs.getBoolean(KEY_NOTIFIED, false)
        prefs.edit()
            .putString(KEY_SESSION, sessionId)
            .putLong(KEY_LAST_ACTIVITY, atElapsedMs)
            .putBoolean(KEY_NOTIFIED, false)
            .commit()
        if (hadReminder) cancelNotification(context)
    }

    /** Opening the workout from the reminder counts as the user responding. */
    fun markOpenedFromReminder(context: Context, sessionId: String, atElapsedMs: Long = SystemClock.elapsedRealtime()) {
        markActivity(context, sessionId, atElapsedMs)
    }

    fun isNotified(context: Context, sessionId: String): Boolean {
        val prefs = prefs(context)
        return prefs.getString(KEY_SESSION, null) == sessionId && prefs.getBoolean(KEY_NOTIFIED, false)
    }

    fun clearAll(context: Context) {
        prefs(context).edit().clear().apply()
        cancelNotification(context)
    }

    fun maybeNotify(
        context: Context,
        snapshot: WorkoutSnapshot,
        nowMs: Long,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ): Boolean {
        val prefs = prefs(context)
        if (!allSetsDone(snapshot)) {
            if (prefs.getString(KEY_SESSION, null) == snapshot.sessionId && prefs.getBoolean(KEY_NOTIFIED, false)) {
                prefs.edit().putBoolean(KEY_NOTIFIED, false).apply()
                cancelNotification(context)
            }
            return false
        }
        val session = snapshot.sessionId
        val sameSession = prefs.getString(KEY_SESSION, null) == session
        if (sameSession && prefs.getBoolean(KEY_NOTIFIED, false)) return false
        val stored = if (sameSession) prefs.getLong(KEY_LAST_ACTIVITY, 0L) else 0L
        val last = if (sameSession && stored in 1..nowElapsedMs) {
            stored
        } else {
            fallbackActivityElapsed(snapshot, nowMs, nowElapsedMs)
        }
        if (nowElapsedMs - last < IDLE_MS) return false
        postNotification(context)
        prefs.edit()
            .putString(KEY_SESSION, session)
            .putLong(KEY_LAST_ACTIVITY, last)
            .putBoolean(KEY_NOTIFIED, true)
            .commit()
        return true
    }

    fun openWorkoutIntent(context: Context): Intent = openAppIntent(context)
        .putExtra(EXTRA_OPEN_ACTIVE_WORKOUT, true)

    private fun workoutPendingIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 1, openWorkoutIntent(context),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun postNotification(context: Context) {
        val ctx = AppLanguage.wrap(context)
        val title = ctx.getString(R.string.notif_workout_idle_title)
        val text = ctx.getString(R.string.notif_workout_idle_text)
        val notification = NotificationCompat.Builder(ctx, PhoneWorkoutService.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_workout_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setColor(WORKOUT_AQUA)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(workoutPendingIntent(context))
            .build()
        context.getSystemService(NotificationManager::class.java)?.notify(REMINDER_ID, notification)
    }

    private fun cancelNotification(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(REMINDER_ID)
    }
}
