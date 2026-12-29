package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import java.time.LocalDate

/** Routine targets are not completed workout history. */
internal data class ExerciseRecordOverview(val records: List<Pair<String, String>>, val stats: List<Pair<String, String>>) {
    companion object {
        fun from(context: android.content.Context, history: ExerciseHistory, exerciseId: String, hold: Boolean): ExerciseRecordOverview {
            val rows = history.all.filter { it.exerciseId == exerciseId }
                .map { it to it.sets.filter { s -> s.completed && (if (hold) s.durationSeconds != null else s.repsEntered && s.durationSeconds == null) } }
                .filter { it.second.isNotEmpty() }
                .sortedWith(compareByDescending<Pair<ExerciseLog, List<LoggedSet>>> { it.first.epochDay }.thenByDescending { it.first.startedAtMs })
            val sets = rows.flatMap { it.second }
            val pounds = WorkoutUnitStore(context).defaultUnitIsPounds()
            fun result(set: LoggedSet) = set.weightKg?.let {
                if (pounds) WeightUnit.LB.text(it) + "lb × " else it.toString().removeSuffix(".0") + "kg × "
            }.orEmpty() +
                (if (hold) HoldExercise.time(requireNotNull(set.durationSeconds)) else context.countText(R.plurals.count_reps, set.reps)) + (if (set.isWarmup) context.getString(R.string.rec_warmup_suffix) else "")
            return ExerciseRecordOverview(
                rows.take(3).map { (log, done) -> LocalDate.ofEpochDay(log.epochDay).toString() to
                    (done.take(5).joinToString("\n", transform = ::result) + if (done.size > 5) "\n" + context.countText(R.plurals.rec_more_sets, done.size - 5) else "") }
                    .ifEmpty { listOf(context.getString(R.string.rec_none_title) to context.getString(R.string.rec_none_body)) },
                listOf(context.getString(R.string.rec_days_value, rows.map { it.first.epochDay }.distinct().size) to context.getString(R.string.rec_days_trained),
                    context.countText(R.plurals.count_sets, sets.size) to context.getString(R.string.rec_sets_done),
                    (if (hold) HoldExercise.time(sets.sumOf { it.durationSeconds ?: 0 }) else context.countText(R.plurals.count_reps, sets.sumOf { it.reps })) to context.getString(if (hold) R.string.rec_total_time else R.string.rec_total_reps),
                    (rows.firstOrNull()?.first?.epochDay?.let { LocalDate.ofEpochDay(it).toString() } ?: "—") to context.getString(R.string.rec_last)))
        }
    }
}

/**
 * Rebuilds a routine from what a finished session actually completed: one entry per exercise, in the order it was
 * worked, with the logged weight and reps as the new targets. Shared by "기록에서 불러오기" and the record's ⋮ menu.
 * [defaultExercise] builds the fallback for an exercise the record did not log matching equipment for.
 */
internal fun routineExercisesFromSnapshot(
    snapshot: WorkoutSnapshot,
    defaultExercise: (ExerciseDefinition) -> RoutineExercise,
): List<RoutineExercise> = snapshot.plannedSets.filter { it.completed }.groupBy { it.exerciseIndex }.toSortedMap().values.mapNotNull { sets ->
    val definition = WorkoutData.catalog.firstOrNull { it.id == sets.first().exerciseId } ?: return@mapNotNull null
    if (sets.any { targetHistoryEquipment(it.exerciseId, it.equipment) != definition.equipment }) {
        return@mapNotNull defaultExercise(definition)
    }
    RoutineExercise(
        definition,
        sets.sortedBy { it.setIndex }.map {
            PlannedSet(
                it.weightKg, it.performedReps ?: it.targetReps,
                setType = SetType.entries.firstOrNull { type -> type.storageValue == it.setType || type.name == it.setType } ?: SetType.NORMAL,
                gripType = it.gripType, targetDurationSeconds = it.targetDurationSeconds, superset = it.superset, cardioSettings = it.cardioSettings,
            )
        }.toMutableList(),
        sets.first().exerciseRestSeconds,
    )
}.also { it.applySupersets(dev.kyungmin.watchcoach.core.Supersets.wholeExercises(it.supersetSets())) }
