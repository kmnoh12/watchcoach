package dev.kyungmin.watchcoach.core

/**
 * Assisted exercises store the machine's counterweight as [weightKg]: less help is better.
 * One rule used by records, comparisons, volume, history and suggestions.
 */
object AssistedExercise {
    fun matches(exerciseId: String, exerciseName: String = ""): Boolean {
        val id = exerciseId.lowercase()
        val name = exerciseName.lowercase()
        return id.contains("assisted") || id.contains("assistance") ||
            name.contains("assisted") || name.contains("assistance") ||
            name.contains("어시스트") || name.contains("어시스티드")
    }

    fun matches(log: ExerciseLog): Boolean =
        matches(log.exerciseId) || log.sets.any { it.load == ProgressionLoad.ASSISTANCE }

    fun isAssisted(load: ProgressionLoad?): Boolean = load == ProgressionLoad.ASSISTANCE

    /** Assistance for ordering. A set without an entered number is unknown, so it never beats an entered one; 0 is no help. */
    fun helpKg(weightKg: Double?): Double = weightKg ?: Double.MAX_VALUE

    /** Best load value: smallest help for assisted work, largest load otherwise. */
    fun bestWeight(assisted: Boolean, weights: Iterable<Double?>): Double? =
        if (assisted) weights.filterNotNull().minOrNull()
        else weights.filterNotNull().maxOrNull()

    /** Positive means growth: less assistance for assisted work, heavier load otherwise. Null when missing. */
    fun improvementKg(assisted: Boolean, previous: Double?, current: Double?): Double? =
        if (previous == null || current == null) null
        else if (assisted) helpKg(previous) - helpKg(current)
        else current - previous

    /** -1/0/1 where positive is growth. Null when either side is missing. */
    fun direction(assisted: Boolean, previous: Double?, current: Double?): Int? =
        improvementKg(assisted, previous, current)?.let { if (it > 0) 1 else if (it < 0) -1 else 0 }

    /** Direction of an already computed raw change, inverted when a lower number is progress. */
    fun directionOfDelta(assisted: Boolean, delta: Double?, fromWeight: Boolean): Int? =
        delta?.let {
            val raw = it.compareTo(0.0)
            if (assisted && fromWeight) -raw else raw
        }

    /** Whether [currentKg] is a new best weight over [previousKg]. */
    fun improvesWeight(assisted: Boolean, previousKg: Double?, currentKg: Double?): Boolean {
        if (previousKg == null || currentKg == null) return false
        return if (assisted) helpKg(currentKg) < helpKg(previousKg) else currentKg > previousKg
    }

    /**
     * Whether one assisted attempt beats another: less help wins first, then more reps at the same help.
     * Normal exercises keep their existing weight × reps comparison outside this rule.
     */
    fun betterAssistedAttempt(currentKg: Double?, currentReps: Int, previousKg: Double?, previousReps: Int): Boolean {
        val now = helpKg(currentKg)
        val before = helpKg(previousKg)
        return when {
            now < before -> true
            now > before -> false
            else -> currentReps > previousReps
        }
    }
}
