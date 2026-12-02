package dev.kyungmin.watchcoach.phone

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.SharedPreferences
import android.os.Build
import androidx.activity.result.ActivityResultLauncher
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Tapping a notification should land on the running app, not on a second copy of it,
 * so the pending intent always names the launcher entry and the task the notification was shown in.
 */
internal fun openAppIntent(context: Context, taskId: Int): Intent =
    Intent(context, MainActivity::class.java)
        .setAction(Intent.ACTION_MAIN)
        .addCategory(Intent.CATEGORY_LAUNCHER)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(OpenTaskIds.EXTRA_TASK_ID, taskId)

private fun requestCodeForTask(taskId: Int): Int = taskId

internal fun openAppPendingIntent(context: Context, taskId: Int): PendingIntent {
    val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    // A different task id must not overwrite another notification's pending intent.
    return PendingIntent.getActivity(context, requestCodeForTask(taskId), openAppIntent(context, taskId), flags)
}

/** Keeps the task that showed a notification, so a tap can bring exactly that one forward. */
internal object OpenTaskIds {
    const val EXTRA_TASK_ID = "dev.kyungmin.watchcoach.phone.TASK_ID"
    private const val PREFS = "notification-open"
    private const val KEY_TASK_ID = "taskId"

    /** The task that last showed the app (recorded on pause and by the workout notification), or -1 if unknown. */
    fun lastShowingTaskId(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_TASK_ID, NOT_SET)

    fun remember(context: Context, taskId: Int) {
        if (taskId == 0) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_TASK_ID, taskId).commit()
    }

    private const val NOT_SET = -1
}

/**
 * The app asks once (system permission prompt only). A person who said yes or no is not asked again on
 * every launch; one who dismissed the prompt without choosing is asked on a later launch, at most once a day.
 */
internal class NotificationPermissionGate(private val prefs: SharedPreferences, private val nowMs: () -> Long) {
    enum class Ask { NONE, REQUEST }
    enum class Answer { GRANTED, DECLINED, DISMISSED }

    fun shouldAsk(canPost: Boolean, requestable: Boolean, declined: Boolean): Ask {
        if (declined) {
            // A remembered "no" survives an app update that turns POST_NOTIFICATIONS off for an older install target.
            prefs.edit().putString(KEY_STATE, STATE_DECLINED).commit()
            return Ask.NONE
        }
        if (canPost || !requestable) return Ask.NONE
        val state = prefs.getString(KEY_STATE, null)
        if (state == STATE_ASKED || state == STATE_DECLINED) return Ask.NONE
        if (state == STATE_DISMISSED && nowMs() - prefs.getLong(KEY_LAST_ASK_MS, 0L) < RETRY_AFTER_MS) return Ask.NONE
        prefs.edit().putString(KEY_STATE, STATE_DISMISSED).putLong(KEY_LAST_ASK_MS, nowMs()).commit()
        return Ask.REQUEST
    }

    fun onAnswer(answer: Answer) {
        when (answer) {
            Answer.GRANTED -> prefs.edit().putString(KEY_STATE, STATE_ASKED).commit()
            Answer.DECLINED -> prefs.edit().putString(KEY_STATE, STATE_DECLINED).commit()
            Answer.DISMISSED -> prefs.edit().putString(KEY_STATE, STATE_DISMISSED).putLong(KEY_LAST_ASK_MS, nowMs()).commit()
        }
    }

    companion object {
        private const val KEY_STATE = "state"
        private const val KEY_LAST_ASK_MS = "lastAskMs"
        private const val STATE_ASKED = "asked"
        private const val STATE_DECLINED = "declined"
        private const val STATE_DISMISSED = "dismissed"
        internal const val RETRY_AFTER_MS = 24L * 60 * 60 * 1000
    }
}

/** Local memory of a permission answer: true once the person said no, so the prompt is never repeated. */
internal object RequestedPermissionPrefs {
    private const val PREFS = "permissions"

    fun prefs(context: Context): SharedPreferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun declined(context: Context, permission: String): Boolean = prefs(context).getBoolean(declinedKey(permission), false)

    fun record(context: Context, permission: String, granted: Boolean, canPromptAgain: Boolean) {
        val edit = prefs(context).edit()
        if (granted || !canPromptAgain) edit.putBoolean(declinedKey(permission), !granted)
        edit.apply()
    }

    private fun declinedKey(permission: String) = "declined:$permission"
}

/** Plain system prompt only, launched at most once until its answer is recorded. */
internal fun requestNotificationsIfNeeded(context: Context, prompt: ActivityResultLauncher<String>) {
    val asking = Build.VERSION.SDK_INT >= 33 &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    val declined = RequestedPermissionPrefs.declined(context, Manifest.permission.POST_NOTIFICATIONS)
    val gate = NotificationPermissionGate(RequestedPermissionPrefs.prefs(context), System::currentTimeMillis)
    if (gate.shouldAsk(NotificationManagerCompat.from(context).areNotificationsEnabled(), asking, declined) != NotificationPermissionGate.Ask.REQUEST) return
    runCatching { prompt.launch(Manifest.permission.POST_NOTIFICATIONS) }
        .onFailure { gate.onAnswer(NotificationPermissionGate.Answer.DISMISSED) }
}
