package dev.kyungmin.watchcoach.wear

import android.content.Context

/**
 * The phone sends exercise names as it stores them (Korean). A built-in exercise is shown under its name in the
 * watch's language; a custom one keeps the user's words.
 */
internal fun watchExerciseName(context: Context, exerciseId: String, stored: String): String {
    if (context.getString(R.string.i18n_active_lang) == "ko") return stored
    if (stored == "운동 완료") return context.getString(R.string.watch_workout_complete)
    val id = context.resources.getIdentifier("ex_name_$exerciseId", "string", context.packageName)
    return if (id != 0) context.getString(id) else stored
}
