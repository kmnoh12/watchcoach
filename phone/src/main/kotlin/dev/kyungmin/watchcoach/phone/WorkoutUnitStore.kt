package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.CardioMachine

/**
 * Which exercises of the running workout show weights in pounds. Storage stays in kilograms; this is only the
 * display choice, kept on disk so a recreated screen (theme or font-size change, the system reclaiming the app)
 * shows the same unit. One workout runs at a time, so a single slot keyed by session is enough.
 */
internal class WorkoutUnitStore(context: Context) {
    internal val prefs = context.applicationContext.getSharedPreferences("workout-units", Context.MODE_PRIVATE)

    /** A session with no saved choice yet shows the unit picked in Settings. */
    fun poundExercises(sessionId: String): Set<String> =
        if (prefs.getString(KEY_SESSION, null) == sessionId) savedPoundExercises(sessionId) else defaultPoundExercises()

    /** Only what was saved for this session: an old record must not change its unit with the setting. */
    fun savedPoundExercises(sessionId: String): Set<String> =
        if (prefs.getString(KEY_SESSION, null) == sessionId) prefs.getStringSet(KEY_POUNDS, null).orEmpty().toSet() else emptySet()

    fun defaultPoundExercises(): Set<String> =
        if (defaultUnitIsPounds()) WorkoutData.catalog.mapTo(HashSet()) { it.id } else emptySet()

    /** Treadmill units come from the app setting, even when no lifting exercise uses pounds. */
    fun watchPoundExercises(sessionId: String): Set<String> {
        val pounds = poundExercises(sessionId)
        val treadmills = setOf(CardioMachine.TREADMILL.exerciseId, CardioMachine.INCLINE.exerciseId)
        return if (defaultUnitIsPounds()) pounds + treadmills else pounds - treadmills
    }

    fun save(sessionId: String, poundExercises: Set<String>) {
        prefs.edit().putString(KEY_SESSION, sessionId).putStringSet(KEY_POUNDS, HashSet(poundExercises)).apply()
    }

    /** First-time default unit follows the phone's region (US -> lb, others -> kg) until the user chooses otherwise. */
    fun defaultUnitIsPounds(locale: java.util.Locale = android.content.res.Resources.getSystem().configuration.locales[0]): Boolean =
        if (prefs.contains(KEY_DEFAULT_POUNDS)) prefs.getBoolean(KEY_DEFAULT_POUNDS, false)
        else LocaleFormat.defaultWeightUnitIsPounds(locale)

    fun saveDefaultUnitIsPounds(pounds: Boolean) {
        prefs.edit().putBoolean(KEY_DEFAULT_POUNDS, pounds).apply()
        ExerciseDefaults.poundSteps = pounds
    }

    private companion object {
        const val KEY_SESSION = "session"
        const val KEY_POUNDS = "pounds"
        const val KEY_DEFAULT_POUNDS = "default_pounds"
    }
}
