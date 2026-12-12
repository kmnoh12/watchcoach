package dev.kyungmin.watchcoach.core

/** A comparison condition is an identity, not a translated exercise or routine label. */
data class WorkoutCondition(val exerciseId: String, val equipment: String, val grip: String, val family: String) {
    val missingFields: List<String> get() = listOfNotNull(
        "equipment".takeIf { equipment.isBlank() }, "grip".takeIf { grip.isBlank() }, "family".takeIf { family.isBlank() },
    )
    companion object {
        fun of(set: PlannedSetSnapshot) = WorkoutCondition(set.exerciseId, set.equipment, set.gripType, set.family)
    }
}

/** The record one exercise is compared with. [otherRoutine] is set only when a routine workout had to borrow another routine's record. */
data class ComparisonBaseline(val snapshot: WorkoutSnapshot, val otherRoutine: Boolean)

/** "이 기록으로 운동하기" starts a workout whose routine id names its source session. */
private const val FROM_RECORD = "record:"

data class WorkoutSetTotals(val sets: Int, val reps: Long?, val volumeKgReps: Double?)
data class SameWeightComparison(val weightKg: Double, val previousSets: Int, val currentSets: Int,
    val previousReps: Long, val currentReps: Long) {
    val comparableSetCount: Boolean get() = previousSets == currentSets
}
data class SameRepsComparison(val reps: Int, val previousWeightsKg: List<Double>, val currentWeightsKg: List<Double>)
data class WorkoutConditionComparison(val condition: WorkoutCondition, val previous: WorkoutSetTotals?,
    val current: WorkoutSetTotals, val sameWeight: List<SameWeightComparison>, val sameReps: List<SameRepsComparison>) {
    val setCountChanged: Boolean get() = previous != null && previous.sets != current.sets
    val volumeChange: Double? get() = previous?.volumeKgReps?.let { before -> current.volumeKgReps?.minus(before) }
    val volumeChangePercent: Double? get() = previous?.volumeKgReps?.takeIf { it > 0 }?.let { before ->
        current.volumeKgReps?.let { (it - before) / before * 100 }?.takeIf { it.isFinite() }
    }
}

object WorkoutComparison {
    fun normalGroups(snapshot: WorkoutSnapshot): Map<WorkoutCondition, List<PlannedSetSnapshot>> =
        snapshot.plannedSets.filter { it.completed && it.setType == "NORMAL" }.groupBy(WorkoutCondition::of)

    fun totals(sets: List<PlannedSetSnapshot>): WorkoutSetTotals = WorkoutSetTotals(sets.size,
        sets.filter { it.exerciseKind != ExerciseKind.HOLD }.let { reps -> reps.takeIf { it.all { set -> set.performedReps != null } }?.sumOf { it.performedReps!!.toLong() } },
        sets.filter { it.exerciseKind != ExerciseKind.HOLD }.let { reps -> reps.takeIf { it.all { set -> set.performedReps != null && set.weightKg != null } }
            ?.sumOf { it.performedReps!! * it.weightKg!! } }?.takeIf { it.isFinite() },
    )

    /** The session a workout was started from, when it was started from a past record. */
    fun sourceSessionId(snapshot: WorkoutSnapshot): String? =
        snapshot.routineId.takeIf { it.startsWith(FROM_RECORD) }?.removePrefix(FROM_RECORD)

    /** A workout started from a record belongs to that record's routine, however long the chain. */
    fun routineOf(snapshot: WorkoutSnapshot, records: List<WorkoutSnapshot>): String {
        val byId = records.associateBy { it.sessionId }
        val seen = mutableSetOf(snapshot.sessionId)
        var at = snapshot
        while (true) {
            val source = sourceSessionId(at)?.takeIf(seen::add)?.let(byId::get) ?: return at.routineId
            at = source
        }
    }

    /** Equal timestamps do not establish order, even when session IDs differ. */
    private fun latest(current: WorkoutSnapshot, earlier: List<WorkoutSnapshot>): WorkoutSnapshot? {
        if (earlier.any { it.startedAtMs == current.startedAtMs }) return null
        val time = earlier.maxOfOrNull { it.startedAtMs } ?: return null
        return earlier.singleOrNull { it.startedAtMs == time }
    }

    private fun earlierThan(current: WorkoutSnapshot, records: List<WorkoutSnapshot>) =
        records.filter { it.sessionId != current.sessionId && it.startedAtMs <= current.startedAtMs }

    /** The previous workout as a whole: the source record, otherwise the latest of the same routine. */
    fun previous(current: WorkoutSnapshot, records: List<WorkoutSnapshot>): WorkoutSnapshot? {
        val earlier = earlierThan(current, records)
        earlier.firstOrNull { it.sessionId == sourceSessionId(current) && it.startedAtMs < current.startedAtMs }?.let { return it }
        val routine = routineOf(current, records)
        return latest(current, earlier.filter { routineOf(it, records) == routine })
    }

    /** Working sets of one exercise variant. The grip changes the movement; stored equipment and family
     *  are catalog labels that differ between a saved routine and today's catalog, so they don't count. */
    fun matching(snapshot: WorkoutSnapshot, exerciseId: String, grip: String): List<PlannedSetSnapshot> =
        snapshot.plannedSets.filter { it.completed && it.setType == "NORMAL" && it.exerciseId == exerciseId && it.gripType == grip }

    /** Resolved per exercise: the source record, then the same routine, then anywhere. */
    fun baseline(current: WorkoutSnapshot, records: List<WorkoutSnapshot>, exerciseId: String, grip: String): ComparisonBaseline? {
        val earlier = earlierThan(current, records).filter { matching(it, exerciseId, grip).isNotEmpty() }
        earlier.firstOrNull { it.sessionId == sourceSessionId(current) && it.startedAtMs < current.startedAtMs }
            ?.let { return ComparisonBaseline(it, false) }
        val routine = routineOf(current, records)
        // A free workout, or one whose source record is gone, has no routine to prefer.
        val named = routine != "free" && !routine.startsWith(FROM_RECORD)
        val same = if (named) earlier.filter { routineOf(it, records) == routine } else emptyList()
        if (same.isNotEmpty()) return latest(current, same)?.let { ComparisonBaseline(it, false) }
        return latest(current, earlier)?.let { ComparisonBaseline(it, named) }
    }

    fun compare(current: WorkoutSnapshot, previous: WorkoutSnapshot?): List<WorkoutConditionComparison> =
        compare(current, listOfNotNull(previous))

    fun compare(current: WorkoutSnapshot, records: List<WorkoutSnapshot>): List<WorkoutConditionComparison> {
        return normalGroups(current).map { (condition, sets) ->
            val prior = baseline(current, records, condition.exerciseId, condition.grip)
                ?.let { matching(it.snapshot, condition.exerciseId, condition.grip) }
            val oldMeasured = prior.orEmpty().filter { it.performedReps != null && it.weightKg != null }
            val newMeasured = sets.filter { it.performedReps != null && it.weightKg != null }
            // Partial groups cannot establish like-for-like repetition or weight progress.
            val fullyMeasured = prior != null && oldMeasured.size == prior.size && newMeasured.size == sets.size
            val sameWeight = if (!fullyMeasured) emptyList() else {
                val old = oldMeasured.groupBy { it.weightKg!! }; val new = newMeasured.groupBy { it.weightKg!! }
                (old.keys intersect new.keys).sorted().map { kg -> SameWeightComparison(kg, old.getValue(kg).size,
                    new.getValue(kg).size, old.getValue(kg).sumOf { it.performedReps!!.toLong() },
                    new.getValue(kg).sumOf { it.performedReps!!.toLong() }) }
            }
            val sameReps = if (!fullyMeasured) emptyList() else {
                val old = oldMeasured.groupBy { it.performedReps!! }; val new = newMeasured.groupBy { it.performedReps!! }
                (old.keys intersect new.keys).sorted().mapNotNull { reps ->
                    val oldWeights = old.getValue(reps).map { it.weightKg!! }.sorted()
                    val newWeights = new.getValue(reps).map { it.weightKg!! }.sorted()
                    if (oldWeights.size == newWeights.size) SameRepsComparison(reps, oldWeights, newWeights) else null
                }
            }
            WorkoutConditionComparison(condition, prior?.let(::totals), totals(sets), sameWeight, sameReps)
        }
    }
}
