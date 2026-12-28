package dev.kyungmin.watchcoach.core

import java.time.temporal.ChronoField.EPOCH_DAY

data class LoggedSet(
    val weightKg: Double?, val reps: Int,
    val targetReps: Int? = null, val isWarmup: Boolean = false,
    val completed: Boolean = true, val repsEntered: Boolean = true,
    val positionKey: String = "", val upperReps: Int? = null,
    val bodyWeightKg: Double? = null, val load: ProgressionLoad = ProgressionLoad.EXTERNAL,
    val progressionEligible: Boolean = true,
    val completedDurationMs: Long? = null,
    val durationSeconds: Int? = null,
    val targetDurationSeconds: Int? = null,
    val assistedSet: Boolean = false,
)

/** What was actually done for one exercise in one session. */
data class ExerciseLog(val exerciseId: String, val epochDay: Long, val sets: List<LoggedSet>, val sessionId: String? = null, val startedAtMs: Long = 0, val routineId: String? = null, val exerciseIndex: Int = -1, val equipment: String = "") {
    val volume: WorkoutVolume.Total get() = WorkoutVolume.of(this)
    val volumeKg: Double get() = volume.knownKg
    val totalReps: Int get() = sets.filter { it.completed && it.repsEntered && it.durationSeconds == null }.sumOf { it.reps }
    val topWeightKg: Double? get() {
        val working = sets.filter { it.completed && it.repsEntered && it.durationSeconds == null && it.reps > 0 }
        val assisted = AssistedExercise.matches(this)
        return AssistedExercise.bestWeight(assisted, working.map { it.weightKg })
    }
}

/** One line per log: `exerciseId<TAB>epochDay<TAB>weight:reps,weight:reps` (weight `-` = bodyweight). */
object ExerciseHistoryCodec {
    fun encode(logs: List<ExerciseLog>): String = logs.joinToString("\n") { log ->
        val sets = log.sets.joinToString(",") {
            "${it.weightKg?.toString() ?: "-"}:${it.reps}:${it.targetReps ?: "-"}:${it.isWarmup}:${it.completed}:${it.repsEntered}:${escape(it.positionKey)}:${it.upperReps ?: "-"}:${it.bodyWeightKg ?: "-"}:${it.load.name}:${it.progressionEligible}:${it.completedDurationMs ?: "-"}:${it.durationSeconds ?: "-"}:${it.targetDurationSeconds ?: "-"}:${it.assistedSet}"
        }
        "${log.exerciseId}\t${log.epochDay}\t$sets\t${log.sessionId.orEmpty()}\t${log.startedAtMs}\t${escape(log.routineId.orEmpty())}\t${log.exerciseIndex}\t${escape(log.equipment)}"
    }

    private fun escape(value: String) = java.net.URLEncoder.encode(value, "UTF-8")
    private fun unescape(value: String) = java.net.URLDecoder.decode(value, "UTF-8")

    fun decode(text: String): List<ExerciseLog> = text.lineSequence().mapNotNull { line -> runCatching {
        val parts = line.split('\t')
        if (parts.size !in 3..8) return@mapNotNull null
        val day = parts[1].toLongOrNull()?.takeIf { EPOCH_DAY.range().isValidValue(it) } ?: return@mapNotNull null
        val sets = parts[2].split(',').mapNotNull { cell ->
            val c = cell.split(':')
            if (c.size < 2) return@mapNotNull null
            val position = c.getOrNull(6)?.let(::unescape).orEmpty()
            LoggedSet(c[0].toDoubleOrNull(), c[1].toIntOrNull() ?: return@mapNotNull null,
                c.getOrNull(2)?.toIntOrNull(), c.getOrNull(3)?.toBoolean() ?: false,
                c.getOrNull(4)?.toBoolean() ?: true, c.getOrNull(5)?.toBoolean() ?: true,
                position, c.getOrNull(7)?.toIntOrNull(), c.getOrNull(8)?.toDoubleOrNull(),
                c.getOrNull(9)?.let { ProgressionLoad.valueOf(it) } ?: ProgressionLoad.EXTERNAL,
                c.getOrNull(10)?.toBoolean() ?: true, c.getOrNull(11)?.toLongOrNull()?.takeIf { it >= 0 },
                c.getOrNull(12)?.toIntOrNull()?.takeIf { it >= 0 }, c.getOrNull(13)?.toIntOrNull()?.takeIf { it >= 0 },
                // Older records only retained the set type when a routine slot was registered.
                assistedSet = c.getOrNull(14)?.toBoolean() ?: (position.split(':').getOrNull(1) == "ASSISTED"))
        }
        if (sets.isEmpty()) null else ExerciseLog(parts[0], day, sets, parts.getOrNull(3)?.takeIf { it.isNotBlank() }, parts.getOrNull(4)?.toLongOrNull() ?: 0,
            parts.getOrNull(5)?.let(::unescape)?.takeIf { it.isNotEmpty() }, parts.getOrNull(6)?.toIntOrNull() ?: -1, parts.getOrNull(7)?.let(::unescape).orEmpty())
    }.getOrNull()
    }.toList()
}

/** Per-exercise memory of past sessions; immutable, newest first. */
class ExerciseHistory(logs: List<ExerciseLog> = emptyList()) {
    private val byExercise: Map<String, List<ExerciseLog>> =
        logs.groupBy { it.exerciseId }.mapValues { (_, list) -> list.sortedWith(compareByDescending<ExerciseLog> { it.epochDay }.thenByDescending { it.startedAtMs }) }

    val all: List<ExerciseLog> get() = byExercise.values.flatten()

    fun last(exerciseId: String): ExerciseLog? = byExercise[exerciseId]?.firstOrNull()

    fun last(exerciseId: String, routineId: String, exerciseIndex: Int, equipment: String): ExerciseLog? =
        byExercise[exerciseId]?.firstOrNull {
            it.routineId == routineId && it.exerciseIndex == exerciseIndex && it.equipment == equipment
        }

    /**
     * "Last time" as the user means it: the most recent finished session of this exercise on this equipment, wherever it sat
     * in whichever routine. [last] with a routine position skips a session once the exercise moved, and then shows an old one.
     * When that session did the exercise more than once, the entry at this position wins.
     */
    fun lastDone(exerciseId: String, routineId: String, exerciseIndex: Int, equipment: String, otherSlots: Set<Int> = emptySet()): ExerciseLog? {
        val done = byExercise[exerciseId].orEmpty().filter { log ->
            !(log.routineId == routineId && log.exerciseIndex in otherSlots) && (log.equipment == equipment || log.equipment.isEmpty()) && log.sets.any { it.completed && it.repsEntered }
        }
        val newest = done.firstOrNull() ?: return null
        val sameSession = done.filter { it.sessionId == newest.sessionId && it.epochDay == newest.epochDay }
        return sameSession.firstOrNull { it.routineId == routineId && it.exerciseIndex == exerciseIndex } ?: newest
    }

    fun recent(exerciseId: String, count: Int = 5): List<ExerciseLog> = byExercise[exerciseId].orEmpty().take(count)

    fun bestVolume(exerciseId: String): ExerciseLog? = byExercise[exerciseId]?.filter { it.volume.totalKg != null }?.maxByOrNull { it.volumeKg }

    /** The single best set ever logged (heaviest, or least help for assisted work), with the day it happened. */
    fun heaviestSet(exerciseId: String): Pair<Long, LoggedSet>? {
        val assisted = AssistedExercise.matches(exerciseId)
        val sets = byExercise[exerciseId].orEmpty()
            .flatMap { log -> log.sets.filter { it.completed && it.repsEntered && it.durationSeconds == null && it.reps > 0 && it.weightKg != null }.map { log.epochDay to it } }
        return if (assisted) sets.minWithOrNull(compareBy<Pair<Long, LoggedSet>> { AssistedExercise.helpKg(it.second.weightKg) }.thenByDescending { it.second.reps })
        else sets.maxWithOrNull(compareBy<Pair<Long, LoggedSet>> { it.second.weightKg!! }.thenBy { it.second.reps })
    }

    /** New logs replace only their own session; legacy logs retain day-based replacement. */
    fun with(log: ExerciseLog): ExerciseHistory {
        val kept = byExercise[log.exerciseId].orEmpty().filter { if (log.sessionId != null) (it.sessionId != log.sessionId || it.exerciseIndex != log.exerciseIndex) else it.sessionId != null || it.epochDay != log.epochDay }
        val updated = (listOf(log) + kept)
            .groupBy { Triple(it.routineId, it.exerciseIndex, it.equipment) }
            .values.flatMap { rows -> rows.sortedWith(compareByDescending<ExerciseLog> { it.epochDay }.thenByDescending { it.startedAtMs }).take(MAX_PER_EXERCISE) }
        return ExerciseHistory(byExercise.filterKeys { it != log.exerciseId }.values.flatten() + updated)
    }

    companion object {
        const val MAX_PER_EXERCISE = 20
    }
}

sealed interface NextTarget {
    val reason: CoachReason

    data class RaiseWeight(val toKg: Double, override val reason: CoachReason) : NextTarget
    data class AddRep(override val reason: CoachReason) : NextTarget
    data class Hold(override val reason: CoachReason) : NextTarget
}

/**
 * Turns the last session into a suggestion, using the same rules as
 * [ProgressionEngine]. The rep range is read off the plan: the planned reps are
 * its top and two reps below are its floor.
 */
object NextTargetAdvisor {
    fun advise(last: ExerciseLog, plannedReps: Int): NextTarget {
        val top = plannedReps.coerceAtLeast(1)
        val plan = ExercisePlan(
            id = last.exerciseId,
            name = last.exerciseId,
            sets = last.sets.map { SetPlan(top, it.weightKg, 0) },
            repRange = (top - 2).coerceAtLeast(1)..top,
        )
        val completed = last.sets.mapIndexed { index, set ->
            CompletedSet(last.exerciseId, index, set.reps, set.weightKg, null, null, RepSource.MANUAL, 0L)
        }
        val topWeight = last.topWeightKg
        val increment = if ((topWeight ?: 0.0) >= 20.0) 2.5 else 1.0
        return when (val decision = ProgressionEngine().decide(plan, completed, increment)) {
            is ProgressionDecision.IncreaseWeight ->
                if (topWeight == null) NextTarget.AddRep(CoachReason.BODYWEIGHT_ADD_REP)
                else if (AssistedExercise.matches(last)) if (topWeight <= 0.0) NextTarget.AddRep(CoachReason.BODYWEIGHT_ADD_REP) else NextTarget.RaiseWeight((topWeight - 5.0).coerceAtLeast(0.0), decision.reason)
                else NextTarget.RaiseWeight(topWeight + decision.incrementKg, decision.reason)
            is ProgressionDecision.AddReps -> NextTarget.AddRep(decision.reason)
            is ProgressionDecision.Hold -> NextTarget.Hold(decision.reason)
            is ProgressionDecision.ReduceLoad -> NextTarget.Hold(decision.reason)
        }
    }
}

/** Short wrist-sensor remarks shown under a finished set. */
object SetInsight {
    fun describe(tempoConsistency: Int?, lateSetDegradation: Double?): String? {
        val parts = buildList {
            tempoConsistency?.let { add("템포 $it") }
            lateSetDegradation?.let {
                val percent = Math.round(it * 100).toInt()
                when {
                    percent >= 8 -> add("후반 ${percent}% 느려짐")
                    percent <= -8 -> add("후반 ${-percent}% 빨라짐")
                    else -> add("속도 일정")
                }
            }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }
}
