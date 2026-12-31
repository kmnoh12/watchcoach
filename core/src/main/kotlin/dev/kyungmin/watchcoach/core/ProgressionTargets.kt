package dev.kyungmin.watchcoach.core

enum class ProgressionSpeed(val confirmations: Int) { SLOW(3), NORMAL(2), FAST(1) }
data class ProgressionSettings(val enabled: Boolean = true, val speed: ProgressionSpeed = ProgressionSpeed.NORMAL)
enum class ProgressionLoad { EXTERNAL, BODYWEIGHT, WEIGHTED_BODYWEIGHT, ASSISTANCE, TIME }
/** [otherSlots]: positions in this routine holding the same exercise again; what was done there is not this entry's record. */
data class ProgressionKey(val routineId: String, val exerciseId: String, val exerciseIndex: Int, val equipment: String,
    val otherSlots: Set<Int> = emptySet())

/** Keep the usual work order unless the count changed or a missed top set moved to another slot. */
fun List<LoggedSet>.needsPositionMatching(positions: List<String>, assisted: Boolean): Boolean {
    if (size != positions.size) return true
    val missed = missedTopSets(assisted)
    return indices.any { index ->
        val key = this[index].positionKey
        key.isNotEmpty() && key != positions[index] && key in positions && this[index] in missed
    }
}

internal fun LoggedSet.confirmed() = completed && repsEntered && progressionEligible && reps > 0 && targetReps != null

internal fun List<LoggedSet>.missedTopSets(assisted: Boolean): List<LoggedSet> {
    val performed = filter { it.completed && it.repsEntered && it.reps > 0 }
    val top = AssistedExercise.bestWeight(assisted, performed.map { it.weightKg })
    return performed.filter { it.weightKg == top && it.confirmed() && it.reps < it.targetReps!! }
}

data class ProgressionSetTarget(
    val positionKey: String, val weightKg: Double?, val targetReps: Int,
    val isWarmup: Boolean = false, val upperReps: Int? = null, val lowerReps: Int? = null,
)
data class ProgressionPlan(
    val key: ProgressionKey, val sets: List<ProgressionSetTarget>, val pattern: String,
    val load: ProgressionLoad = ProgressionLoad.EXTERNAL,
)
data class IncrementCandidate(
    val kg: Double?, val needsConfirmation: Boolean, val observedSteps: List<Double> = emptyList(),
    val confirmed: Boolean = false, val unit: WeightUnit = WeightUnit.KG,
) {
    init {
        require(kg == null || (kg.isFinite() && kg > 0))
        require(observedSteps.isEmpty() || (observedSteps.size >= 2 &&
            observedSteps.all { it.isFinite() && it >= 0 } && observedSteps.zipWithNext().all { (a, b) -> b > a }))
    }
}

object ProgressionDefaults {
    // Uses the movement-pattern vocabulary shared with ExerciseTaxonomy. Unknown patterns hold.
    private val compound = setOf("vertical_pull", "row", "chest_press", "shoulder_press", "leg_press", "squat", "deadlift", "hinge", "lunge", "push_up", "dip")
    private val isolation = setOf("chest_fly", "lateral_raise", "rear_delt", "curl", "triceps_pushdown", "triceps_extension", "leg_curl", "leg_extension", "hip", "pullover", "rotation",
        "front_raise", "shrug", "calf", "forearm", "core_flexion", "core_stability", "core_rotation")
    /**
     * Only cable lateral raises and cable external rotations keep their weight when one step is more than 15% of the load
     * (5 -> 10 kg). Every other exercise is raised, after more reps the bigger the step is.
     */
    fun keepsWeightOnBigStep(pattern: String, equipment: String) = equipment == "케이블" && (pattern == "lateral_raise" || pattern == "rotation")
    /** Without added weight these only gain reps, also past the usual ceiling. */
    val repsOnlyPatterns = setOf("push_up", "dip", "vertical_pull", "squat", "row", "leg_curl", "hip", "core_flexion", "core_stability", "core_rotation")
    /** Recorded in reps for now, but its measure is distance or time. */
    val excludedIds = setOf("farmers_carry")
    fun upper(pattern: String): Int? = when (pattern) { in compound -> 10; in isolation -> 12; else -> null }
    fun lower(pattern: String, upper: Int): Int = (upper - if (pattern in compound) 4 else 6).coerceAtLeast(1)
    fun increment(
        equipment: String, observedWeights: List<Double> = emptyList(), confirmedKg: Double? = null,
        unit: WeightUnit = WeightUnit.KG, exerciseId: String = "",
    ): IncrementCandidate {
        if (confirmedKg != null) {
            require(confirmedKg.isFinite() && confirmedKg > 0)
        }
        val stepKg = confirmedKg ?: when (equipment) {
            "바벨", "머신", "케이블", "핀 머신" -> 5.0
            "덤벨" -> 2.0
            else -> when (exerciseId) {
                "weighted_pull_up", "weighted_dip", "plate_front_raise" -> 2.5 // one small plate
                "goblet_squat", "kettlebell_swing" -> 4.0 // kettlebell sizes: 12, 16, 20...
                "trap_bar_deadlift" -> 5.0 // loaded like a barbell
                else -> return IncrementCandidate(null, true)
            }
        }
        // In a pound gym the same steps are 10 lb and 5 lb respectively.
        val step = if (unit == WeightUnit.LB) unit.toKg(roundPounds(unit.fromKg(stepKg)).coerceAtLeast(5.0)) else stepKg
        return IncrementCandidate(step, false, confirmed = confirmedKg != null, unit = unit)
    }

    /** Only generated weights are snapped; actual records and explicit edits keep their precision. */
    fun roundWeight(weightKg: Double, equipment: String): Double {
        val step = if (equipment in setOf("머신", "케이블", "핀 머신")) 5.0 else if (equipment in setOf("바벨", "덤벨")) 2.0 else 1.0
        return (kotlin.math.floor(weightKg / step + 0.5) * step).coerceAtLeast(step)
    }

    /**
     * Old machine/cable records typed from pound stacks (27, 47, 54 kg...) move to the nearest 5 kg number
     * (60 lb -> 25, 120 lb -> 55), so one pin = one 5 kg step. Barbell and dumbbell records stay as typed.
     */
    fun unifiedRecordWeight(weightKg: Double, equipment: String): Double {
        if (equipment !in setOf("머신", "케이블", "핀 머신") || !weightKg.isFinite() || weightKg <= 0) return weightKg
        return (kotlin.math.floor(weightKg / 5.0 + 0.5) * 5.0).coerceAtLeast(5.0)
    }

    fun nextWeight(weightKg: Double, increment: IncrementCandidate, assistance: Boolean): Double {
        val steps = increment.observedSteps
        // Do not invent hardware stages beyond the recorded range.
        if (steps.isNotEmpty()) {
            if (assistance) return steps.lastOrNull { it < weightKg }
                ?: weightKg
            return steps.firstOrNull { it > weightKg } ?: weightKg
        }
        val step = increment.kg ?: return weightKg
        if (increment.unit == WeightUnit.LB) {
            // Snap to the plate grid, not the increment: 135 + 10 must land on 145.
            val pounds = roundPounds(WeightUnit.LB.fromKg(weightKg))
            val change = roundPounds(WeightUnit.LB.fromKg(step))
            val next = if (assistance) (pounds - change).coerceAtLeast(0.0) else pounds + change
            return WeightUnit.LB.toKg(next)
        }
        val raw = if (assistance) (weightKg - step).coerceAtLeast(0.0) else weightKg + step
        if (increment.confirmed) return raw
        val rounded = kotlin.math.floor(raw / step + 0.5) * step
        return if (assistance) minOf(rounded, weightKg) else maxOf(rounded, weightKg)
    }
}

/** Auxiliary only; callers must supply total mass for weighted pull-ups. */
object EstimatedOneRepMax {
    fun epley(weightKg: Double?, reps: Int): Double? =
        weightKg?.takeIf { it.isFinite() && it > 0 && reps in 2..10 }?.let { it * (1 + reps / 30.0) }

    /** Brzycki: the reps at [newWeightKg] matching [reps] at [weightKg], to the nearest rep. Null where the formula says nothing. */
    fun repsAt(weightKg: Double, reps: Int, newWeightKg: Double): Int? =
        if (weightKg <= 0 || reps !in 1..36) null
        else kotlin.math.floor(37 - newWeightKg * (37 - reps) / weightKg + 0.5 + 1e-9).toInt()
}
