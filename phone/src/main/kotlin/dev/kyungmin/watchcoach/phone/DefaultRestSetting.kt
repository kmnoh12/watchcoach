package dev.kyungmin.watchcoach.phone

import android.content.Context

/** Rest tiers. LARGE and SMALL keep their old preference keys, so a rest time the user already chose survives. */
internal enum class RestMuscleGroup(val label: String, val hint: String, val defaultSeconds: Int, val preferenceKey: String) {
    DEADLIFT("데드리프트", "컨벤셔널·스모·트랩바 데드리프트", 180, "deadliftRestSeconds"),
    HEAVY("고중량 복합", "벤치·T바 로우·스쿼트·레그 프레스 등", 150, "heavyCompoundRestSeconds"),
    LARGE("대근육", "그 외 가슴·등·하체 (체스트 프레스, 풀다운 등)", 120, "largeMuscleRestSeconds"),
    SMALL("소근육", "팔·어깨·복근·종아리 등", 90, "smallMuscleRestSeconds");
    fun localizedLabel(context: Context): String = context.getString(when (this) {
        DEADLIFT -> R.string.rest_group_deadlift
        HEAVY -> R.string.rest_group_heavy
        LARGE -> R.string.rest_group_large
        SMALL -> R.string.rest_group_small
    })
    fun localizedHint(context: Context): String = context.getString(when (this) {
        DEADLIFT -> R.string.rest_group_deadlift_hint
        HEAVY -> R.string.rest_group_heavy_hint
        LARGE -> R.string.rest_group_large_hint
        SMALL -> R.string.rest_group_small_hint
    })

}

internal object DefaultRestSetting {
    val choices = listOf(30, 45, 60, 90, 120, 150, 180)

    fun seconds(context: Context, group: RestMuscleGroup): Int =
        context.getSharedPreferences("ui-settings", Context.MODE_PRIVATE)
            .getInt(group.preferenceKey, group.defaultSeconds)

    /** The rest a newly added exercise gets: its tier's setting, or a minute at most where that is enough. */
    fun seconds(context: Context, exercise: ExerciseDefinition): Int = seconds(context, ExerciseDefaults.restGroup(exercise))
        .let { if (ExerciseDefaults.restsShort(exercise)) minOf(it, ExerciseDefaults.SHORT_REST_SECONDS) else it }

    fun save(context: Context, group: RestMuscleGroup, seconds: Int): Boolean =
        seconds in choices && context.getSharedPreferences("ui-settings", Context.MODE_PRIVATE)
            .edit().putInt(group.preferenceKey, seconds).commit()

    private const val TIERS_APPLIED_KEY = "restTiersAppliedV2"

    /**
     * One-time lift for routines saved before the three tiers: every exercise rests at least its tier's time.
     * Never lowers a rest. [save] persists the changed routines; the flag is set only once that succeeded.
     */
    fun liftSavedRoutines(context: Context, routines: List<WorkoutRoutine>, save: () -> Boolean) {
        val prefs = context.getSharedPreferences("ui-settings", Context.MODE_PRIVATE)
        if (prefs.getBoolean(TIERS_APPLIED_KEY, false)) return
        val changed = liftRests(routines) { seconds(context, it) }
        if (!changed || save()) prefs.edit().putBoolean(TIERS_APPLIED_KEY, true).commit()
        lowerOldHeavyDefault(context, routines, save)
    }

    private const val HEAVY_150_APPLIED_KEY = "heavyRest150AppliedV1"

    /**
     * One time: the heavy-compound default went from 180 s to 150 s (deadlifts keep 180 s). Saved heavy
     * exercises still on the old 180 s default move to the current heavy setting; other values stay.
     */
    private fun lowerOldHeavyDefault(context: Context, routines: List<WorkoutRoutine>, save: () -> Boolean) {
        val prefs = context.getSharedPreferences("ui-settings", Context.MODE_PRIVATE)
        if (prefs.getBoolean(HEAVY_150_APPLIED_KEY, false)) return
        val changed = lowerRests(routines, from = 180) { exercise ->
            if (ExerciseDefaults.restGroup(exercise) == RestMuscleGroup.HEAVY) seconds(context, RestMuscleGroup.HEAVY) else null
        }
        if (!changed || save()) prefs.edit().putBoolean(HEAVY_150_APPLIED_KEY, true).commit()
    }

    private const val SHORT_REST_APPLIED_KEY = "oneArmRest60AppliedV1"

    /** One time: saved one-arm shoulder and arm exercises still on the old 90 s default move to a minute; other values stay. */
    fun shortenOneArmRests(context: Context, routines: List<WorkoutRoutine>, save: () -> Boolean) {
        val prefs = context.getSharedPreferences("ui-settings", Context.MODE_PRIVATE)
        if (prefs.getBoolean(SHORT_REST_APPLIED_KEY, false)) return
        val changed = lowerRests(routines, from = RestMuscleGroup.SMALL.defaultSeconds) { exercise ->
            if (ExerciseDefaults.restsShort(exercise)) seconds(context, exercise) else null
        }
        if (!changed || save()) prefs.edit().putBoolean(SHORT_REST_APPLIED_KEY, true).commit()
    }

    /** Sets each rest that equals [from] to [target] when [target] gives a lower value; returns whether anything changed. */
    internal fun lowerRests(routines: List<WorkoutRoutine>, from: Int, target: (ExerciseDefinition) -> Int?): Boolean {
        var changed = false
        routines.forEach { routine -> routine.exercises.forEach { item ->
            val to = target(item.exercise)
            if (item.restSeconds == from && to != null && to < from) { item.restSeconds = to; changed = true }
        } }
        return changed
    }

    /**
     * Raises each exercise's rest to [floor] when below it; returns whether anything changed.
     */
    internal fun liftRests(routines: List<WorkoutRoutine>, floor: (ExerciseDefinition) -> Int): Boolean {
        var changed = false
        routines.forEach { routine -> routine.exercises.forEach { item ->
            val target = floor(item.exercise)
            if (item.restSeconds < target) { item.restSeconds = target; changed = true }
        } }
        return changed
    }
}
