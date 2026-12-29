package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.Supersets

/**
 * Takes the shape of a finished workout (exercises added, removed, reordered or linked that day, sets added or removed)
 * back into the saved routine, so "루틴 저장" keeps what the user actually did. Weights and reps are not copied:
 * they reach the next session through the exercise history, so progression keeps working.
 */
internal object RoutineDayStructure {
    /** The exercise list the saved routine should become, or null when the day changed nothing structural. */
    fun carried(
        saved: List<RoutineExercise>, day: List<RoutineExercise>, routineSetIds: Map<String, String> = emptyMap(),
    ): List<RoutineExercise>? {
        val pool = saved.toMutableList()
        val result = day.map { item ->
            val match = pool.firstOrNull { it.exercise.id == item.exercise.id && it.exercise.equipment == item.exercise.equipment }
                ?.also { pool.remove(it) }
            if (match == null) fresh(item) else resized(match, item, routineSetIds)
        }
        // Compare the chains, not the group ids. The saved exercises are shared with the library, so links go on copies.
        val groups = Supersets.wholeExercises(day.supersetSets())
        if (chains(result) != chains(day)) return result.map { it.copy(sets = it.sets.map { set -> set.copy() }.toMutableList()) }
            .also { it.applySupersets(groups) }
        val unchanged = result.size == saved.size && result.indices.all { result[it] === saved[it] }
        return if (unchanged) null else result
    }

    private fun chains(exercises: List<RoutineExercise>) =
        exercises.supersetSets().let { sets -> sets.indices.map { Supersets.isLinked(sets, it) } }

    private fun fresh(item: RoutineExercise) = RoutineExercise(item.exercise, item.sets.map(::cleared).toMutableList(), item.restSeconds)

    /** Keep each surviving set's saved settings and ID, even when an earlier set was removed or inserted. */
    private fun resized(saved: RoutineExercise, day: RoutineExercise, routineSetIds: Map<String, String>): RoutineExercise {
        if (saved.sets.map { it.setType } == day.sets.map { it.setType }) return saved
        val byId = saved.sets.associateBy { it.setId }
        // Old sessions and "load last" may have no surviving IDs. Keep their positional fallback.
        val useIds = saved.sets.size != day.sets.size && day.sets.any { routineSetIds[it.setId] in byId }
        val sets = day.sets.mapIndexed { i, set ->
            val original = if (useIds) byId[routineSetIds[set.setId]] else saved.sets.getOrNull(i)
            original?.takeIf { it.setType == set.setType } ?: cleared(set)
        }
        return RoutineExercise(saved.exercise, sets.toMutableList(), saved.restSeconds)
    }

    private fun cleared(set: PlannedSet) = set.copy(completed = false, performedReps = null, repSource = null, durationSeconds = null,
        unilateral = null, setId = java.util.UUID.randomUUID().toString(), attemptId = java.util.UUID.randomUUID().toString(), identityRequired = true)
}
