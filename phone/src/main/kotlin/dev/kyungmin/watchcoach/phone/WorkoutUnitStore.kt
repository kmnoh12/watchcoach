package dev.kyungmin.watchcoach.phone

import android.content.Context

/**
 * Which exercises of the running workout show weights in pounds. Storage stays in kilograms; this is only the
 * display choice, kept on disk so a recreated screen (theme or font-size change, the system reclaiming the app)
 * shows the same unit. One workout runs at a time, so a single slot keyed by session is enough.
 */
internal class WorkoutUnitStore(context: Context) {
    internal val prefs = context.applicationContext.getSharedPreferences("workout-units", Context.MODE_PRIVATE)

    fun poundExercises(sessionId: String): Set<String> =
        if (prefs.getString(KEY_SESSION, null) == sessionId) prefs.getStringSet(KEY_POUNDS, null).orEmpty().toSet() else emptySet()

    fun save(sessionId: String, poundExercises: Set<String>) {
        prefs.edit().putString(KEY_SESSION, sessionId).putStringSet(KEY_POUNDS, HashSet(poundExercises)).apply()
    }

    private companion object {
        const val KEY_SESSION = "session"
        const val KEY_POUNDS = "pounds"
    }
}
