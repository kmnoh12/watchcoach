package dev.kyungmin.watchcoach.core

/**
 * The one definition of lifted volume (entered weight × performed repetitions) for the result, the record list,
 * statistics and per-exercise history.
 *
 * A bodyweight set without an added weight has no load to add and leaves nothing out; timed sets are not repetition
 * volume. Any other set without a weight or a count makes the total unknown, never a smaller number.
 */
object WorkoutVolume {
    data class Total(
        /** Sum of the sets that have both values. Only period sums over many workouts use it when [totalKg] is unknown. */
        val knownKg: Double,
        /** Null when a value is missing, or when nothing was lifted with a load. */
        val totalKg: Double?,
    )

    fun of(sets: List<PlannedSetSnapshot>, equipmentOf: (PlannedSetSnapshot) -> String = { it.equipment }): Total =
        sum(sets.filter { it.exerciseKind != ExerciseKind.HOLD && it.setType != "ASSISTED" && !AssistedExercise.matches(it.exerciseId, it.exerciseName) },
            { it.weightKg }, { it.performedReps }) {
            equipmentOf(it) == "맨몸" || it.exerciseId == "weighted_dip" || it.exerciseId == "weighted_pull_up"
        }

    fun of(log: ExerciseLog): Total =
        sum(log.sets.filter { it.completed && !it.assistedSet && it.durationSeconds == null && it.load != ProgressionLoad.TIME &&
                !AssistedExercise.matches(log.exerciseId) && it.load != ProgressionLoad.ASSISTANCE },
            { it.weightKg }, { set -> set.reps.takeIf { set.repsEntered } }) {
            it.load == ProgressionLoad.BODYWEIGHT || it.load == ProgressionLoad.WEIGHTED_BODYWEIGHT
        }

    /** Whole number for the workout screen, in its unit. Truncating showed 45 lb × 10 as 449. */
    fun display(kg: Double, unitsPerKg: Double): Int = Math.round(kg * unitsPerKg).toInt()

    private fun <T> sum(sets: List<T>, weight: (T) -> Double?, reps: (T) -> Int?, bodyweight: (T) -> Boolean): Total {
        val loaded = sets.filterNot { bodyweight(it) && (weight(it) ?: 0.0) == 0.0 }
        val known = loaded.sumOf { (weight(it) ?: 0.0) * (reps(it) ?: 0) }
        val complete = loaded.isNotEmpty() && loaded.all { weight(it) != null && reps(it) != null }
        return Total(known, known.takeIf { complete && it.isFinite() })
    }
}
