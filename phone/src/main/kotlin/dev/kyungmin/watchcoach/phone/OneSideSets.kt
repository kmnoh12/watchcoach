package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.SetRepSource
import dev.kyungmin.watchcoach.core.UnilateralExercises
import dev.kyungmin.watchcoach.core.UnilateralStage
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import dev.kyungmin.watchcoach.core.WorkoutElapsed
import dev.kyungmin.watchcoach.phone.ui.RecordEditRow

/** Bulk completion applies typed counts while every chosen set is still as it was shown; other snapshot changes don't matter. */
internal fun bulkTargetsStillOpen(current: WorkoutSnapshot, shown: WorkoutSnapshot, identities: List<Pair<String, String>>): Boolean {
    fun WorkoutSnapshot.find(id: Pair<String, String>) = plannedSets.singleOrNull { it.setId == id.first && it.attemptId == id.second }
    return current.sessionId == shown.sessionId && identities.all { id ->
        current.find(id)?.let { !it.completed && it.unilateral == shown.find(id)?.unilateral } == true
    }
}

/** One count asked by "남은 세트 완료". [side] names the side after the watch side; null is the set itself or its watch side. */
internal data class BulkCount(val id: Pair<String, String>, val setNumber: Int, val target: Int, val side: String? = null)

/** The side the watch already counted, so it is kept instead of asked again; an uncounted one is asked. */
private fun PlannedSetSnapshot.countedFirstSide(): Int? =
    unilateral?.takeIf { it.holdsRest && it.watchRepSource != SetRepSource.ESTIMATED }?.watchReps

internal fun bulkCounts(snapshot: WorkoutSnapshot, identities: List<Pair<String, String>>, askOther: Boolean): List<BulkCount> =
    identities.flatMap { id ->
        val set = snapshot.plannedSets.singleOrNull { it.setId == id.first && it.attemptId == id.second } ?: return@flatMap emptyList()
        val counted = set.countedFirstSide()
        listOfNotNull(BulkCount(id, set.setIndex + 1, set.targetReps).takeIf { counted == null },
            BulkCount(id, set.setIndex + 1, counted ?: set.targetReps, UnilateralExercises.otherSideName(set.exerciseId))
                .takeIf { set.unilateral != null && (askOther || counted != null) })
    }

/** [counts] answers [asked] in order. A one-side set keeps each side's own count; a side left out or typed as 0 was not done. */
internal fun bulkCompleted(current: WorkoutSnapshot, asked: List<BulkCount>, counts: List<Int>, nowMs: Long = System.currentTimeMillis()): WorkoutSnapshot {
    val typed = asked.zip(counts).groupBy { it.first.id }
    val completedActiveMs = if (nowMs >= current.startedAtMs) WorkoutElapsed.activeMsAt(current, nowMs) else -1L
    val sets = current.plannedSets.map { set ->
        val answers = typed[set.setId to set.attemptId] ?: return@map set
        val first = answers.firstOrNull { it.first.side == null }?.second
        val other = answers.firstOrNull { it.first.side != null }?.second
        val side = set.unilateral
            ?: return@map set.copy(completed = true, performedReps = first, repSource = SetRepSource.MANUAL, completedActiveMs = completedActiveMs)
        val reps = first ?: requireNotNull(side.watchReps)
        val source = if (first != null) SetRepSource.MANUAL else requireNotNull(side.watchRepSource)
        set.copy(completed = true, performedReps = reps, repSource = source, unilateral = side.recorded(reps, source, other), completedActiveMs = completedActiveMs)
    }
    return current.copy(plannedSets = sets, performedReps = sets.filter { it.completed }
        .groupBy { it.exerciseId }.mapValues { (_, values) -> values.sumOf { it.performedReps ?: 0 } })
}

/** The editor's row for the second side of a finished one-side set; null when that side was not done. */
internal fun otherSideEditRow(set: PlannedSetSnapshot, label: String = "반대쪽", name: String = set.exerciseName.ifBlank { set.exerciseId }): RecordEditRow? {
    val side = set.unilateral?.takeIf { it.stage == UnilateralStage.BOTH_COMPLETE } ?: return null
    // Without a measured first side its stored counts are only the target, so nothing is shown as if it had been counted.
    val placeholder = side.watchRepSource == SetRepSource.ESTIMATED && side.otherReps == side.watchReps
    return RecordEditRow(set.exerciseIndex, set.setIndex, name, label,
        showsWeight = false, weight = "", reps = if (placeholder) "" else side.otherReps?.toString().orEmpty(), otherSide = true)
}
