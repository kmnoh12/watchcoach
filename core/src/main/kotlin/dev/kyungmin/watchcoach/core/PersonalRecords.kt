package dev.kyungmin.watchcoach.core

enum class RecordKind { HEAVIEST_WEIGHT, SAME_WEIGHT_REPS, ESTIMATED_ONE_REP_MAX, BEST_VOLUME }

/** One strongest record per exercise/session. Values are reps for SAME_WEIGHT_REPS, kg otherwise; [weightKg] is the load a reps record was set at. */
data class RecordHit(val exerciseId: String, val kind: RecordKind, val value: Double, val previous: Double, val weightKg: Double? = null)

object PersonalRecords {
    /**
     * Records broken by [today] against everything before it. An exercise with no earlier log has nothing to beat,
     * so the first session never counts as a record.
     */
    fun detect(history: ExerciseHistory, today: ExerciseLog): List<RecordHit> {
        val id = today.exerciseId
        if (history.recent(id, 1).isEmpty()) return emptyList()
        val before = ExerciseHistory(history.all.filter {
            it.exerciseId == id &&
                (if (today.sessionId != null) it.sessionId != today.sessionId else it.epochDay != today.epochDay) &&
                // The clock decides when both have one: the local date can go back after travelling west.
                (if (today.startedAtMs == 0L || it.startedAtMs == 0L) it.epochDay <= today.epochDay
                else it.startedAtMs < today.startedAtMs)
        })
        if (before.last(id) == null) return emptyList()
        fun eligible(log: ExerciseLog) = log.sets.filter { !it.isWarmup && it.load != ProgressionLoad.TIME && it.completed && it.repsEntered && it.reps > 0 }
        val old = before.all.flatMap(::eligible)
        val current = eligible(today)
        val assistedExercise = AssistedExercise.matches(today) || current.any { AssistedExercise.isAssisted(it.load) } || old.any { AssistedExercise.isAssisted(it.load) }
        fun isAssisted(set: LoggedSet) = assistedExercise || AssistedExercise.isAssisted(set.load)
        fun recordWeight(set: LoggedSet): Double? = when {
            isAssisted(set) -> AssistedExercise.helpKg(set.weightKg)
            set.load == ProgressionLoad.EXTERNAL -> set.weightKg
            set.load == ProgressionLoad.WEIGHTED_BODYWEIGHT -> set.bodyWeightKg?.let { it + (set.weightKg ?: 0.0) }
            else -> null
        }
        val oldWeight = AssistedExercise.bestWeight(assistedExercise, old.mapNotNull(::recordWeight))
        val newWeight = AssistedExercise.bestWeight(assistedExercise, current.mapNotNull(::recordWeight))
        if (AssistedExercise.improvesWeight(assistedExercise, oldWeight, newWeight))
            return listOf(RecordHit(id, RecordKind.HEAVIEST_WEIGHT, newWeight!!, oldWeight!!))
        val repHit = current.mapNotNull { set ->
            val currentWeight = recordWeight(set)
            if (assistedExercise) {
                // More help is an easier set; do not reward extra reps at a worse assistance.
                if (oldWeight != null && currentWeight != null && currentWeight > oldWeight) return@mapNotNull null
            } else if (oldWeight != null && (currentWeight ?: 0.0) < oldWeight) return@mapNotNull null
            // A bodyweight set has no load whether that was stored as nothing or as 0.
            fun load(of: LoggedSet) = if (of.load == ProgressionLoad.BODYWEIGHT) 0.0 else of.weightKg
            val previous = if (assistedExercise) {
                old.filter { (recordWeight(it) ?: 0.0) == (currentWeight ?: 0.0) }.maxOfOrNull { it.reps }
            } else {
                old.filter { it.load == set.load && load(it) == load(set) &&
                    (set.load != ProgressionLoad.WEIGHTED_BODYWEIGHT || recordWeight(it) == recordWeight(set)) }.maxOfOrNull { it.reps }
            } ?: return@mapNotNull null
            if (set.reps > previous) RecordHit(id, RecordKind.SAME_WEIGHT_REPS, set.reps.toDouble(), previous.toDouble(), currentWeight) else null
        }.maxByOrNull { it.value }
        if (repHit != null) return listOf(repHit)
        fun estimate(set: LoggedSet): Double? {
            if (isAssisted(set)) return null
            val weight = when (set.load) {
                ProgressionLoad.EXTERNAL -> set.weightKg
                ProgressionLoad.WEIGHTED_BODYWEIGHT -> set.bodyWeightKg?.let { it + (set.weightKg ?: 0.0) }
                else -> null
            }
            return EstimatedOneRepMax.epley(weight, set.reps)
        }
        val previous = old.mapNotNull(::estimate).maxOrNull()
        val value = current.mapNotNull(::estimate).maxOrNull()
        return if (previous != null && value != null && value > previous)
            listOf(RecordHit(id, RecordKind.ESTIMATED_ONE_REP_MAX, value, previous)) else emptyList()
    }
}
