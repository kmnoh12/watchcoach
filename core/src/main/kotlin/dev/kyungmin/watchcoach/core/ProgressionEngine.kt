package dev.kyungmin.watchcoach.core

sealed interface ProgressionDecision {
    data class AddReps(val targetTotalRepIncrease: Int, val reason: CoachReason) : ProgressionDecision
    data class IncreaseWeight(val incrementKg: Double, val reason: CoachReason) : ProgressionDecision
    data class Hold(val reason: CoachReason) : ProgressionDecision
    data class ReduceLoad(val percent: Int, val reason: CoachReason) : ProgressionDecision
}

class ProgressionEngine {
    /** One confirmation per session. For repeated exercises prefer the same slot, as in lastDone. */
    fun sessions(key: ProgressionKey, history: List<ExerciseLog>): List<ExerciseLog> =
        history.filter { it.exerciseId == key.exerciseId && it.equipment == key.equipment &&
            !(it.routineId == key.routineId && it.exerciseIndex in key.otherSlots) }
            .sortedWith(compareByDescending<ExerciseLog> { it.epochDay }.thenByDescending { it.startedAtMs }
                .thenByDescending { it.sessionId.orEmpty() }
                .thenByDescending { it.routineId == key.routineId && it.exerciseIndex == key.exerciseIndex }
                .thenByDescending { it.exerciseIndex }.thenByDescending { it.routineId.orEmpty() })
            .distinctBy { it.sessionId ?: "legacy:${it.epochDay}:${it.startedAtMs}" }

    /** Pure: only confirmed historical sets drive a next plan. Never mutates its input or lowers a load. */
    fun nextTargets(
        plan: ProgressionPlan, history: List<ExerciseLog>,
        settings: ProgressionSettings = ProgressionSettings(), increment: IncrementCandidate = ProgressionDefaults.increment(plan.key.equipment, exerciseId = plan.key.exerciseId),
    ): List<ProgressionSetTarget>? {
        if (!settings.enabled || plan.load == ProgressionLoad.TIME || plan.key.exerciseId in ProgressionDefaults.excludedIds) return null
        val defaultUpper = ProgressionDefaults.upper(plan.pattern) ?: return null
        val sessions = sessions(plan.key, history)
        val work = plan.sets.filterNot { it.isWarmup }
        if (work.isEmpty()) return null
        val keys = work.map { it.positionKey }
        val positions = keys.indices.associateBy { keys[it].substringBefore(':') }
        fun compatibleOrder(rows: List<LoggedSet>): Boolean {
            // A change in relative order or set type breaks the match.
            var lastIndex = -1
            for (row in rows) {
                if (row.positionKey.isEmpty()) continue
                val index = positions[row.positionKey.substringBefore(':')] ?: continue
                if (index <= lastIndex || row.positionKey != keys[index]) return false
                lastIndex = index
            }
            return true
        }
        val latestWork = sessions.firstOrNull()?.sets?.filterNot { it.isWarmup } ?: return null
        val assisted = plan.load == ProgressionLoad.ASSISTANCE
        // On a day with another number of sets, only the slots that were done carry results, found by their saved position.
        val present = if (!latestWork.needsPositionMatching(keys, assisted)) keys.indices.toList() else {
            if (latestWork.size == work.size && !compatibleOrder(latestWork)) return null
            // The failed top set of that day is not in this routine: nothing here to retry or to raise.
            val missed = latestWork.missedTopSets(assisted)
            if (missed.isNotEmpty() && missed.none { it.positionKey in keys }) return null
            keys.indices.filter { i -> latestWork.any { it.positionKey == keys[i] } }.ifEmpty { return null }
        }
        val comparable = mutableListOf<ExerciseLog>()
        for (log in sessions) {
            val rows = log.sets.filterNot { it.isWarmup }
            if (!rows.needsPositionMatching(keys, assisted)) {
                if (!compatibleOrder(rows)) break
                comparable += log.copy(sets = present.map { rows[it] })
                continue
            }
            val byPosition = rows.associateBy { it.positionKey }
            val own = present.mapNotNull { byPosition[keys[it]] }
            if (own.size == present.size) comparable += log.copy(sets = own)
            // A shorter day says nothing about the sets it left out, so it is passed over unless something was missed.
            else if (own.isEmpty() || own.any { it.confirmed() && it.reps < it.targetReps!! }) break
        }
        if (comparable.isEmpty()) return null
        // As with a skipped top set, lighter sets do not advance on a day without the heaviest one.
        val top = AssistedExercise.bestWeight(assisted, work.map { it.weightKg })
        val hold = present.none { work[it].weightKg == top }
        val next = present.zip(nextWorkTargets(plan.copy(sets = present.map { work[it] }), comparable, settings, increment, defaultUpper, hold)).toMap()
        var slot = 0
        return plan.sets.map { set ->
            (if (set.isWarmup) null else next[slot++]) ?: set.copy(upperReps = set.upperReps ?: maxOf(defaultUpper, set.targetReps))
        }
    }

    private fun nextWorkTargets(
        plan: ProgressionPlan, comparable: List<ExerciseLog>, settings: ProgressionSettings,
        increment: IncrementCandidate, defaultUpper: Int, hold: Boolean,
    ): List<ProgressionSetTarget> {
        val latest = comparable.first()
        fun requires25Reps(jump: Double) =
            jump > 0.5 + 1e-9 && plan.load == ProgressionLoad.EXTERNAL &&
                !ProgressionDefaults.keepsWeightOnBigStep(plan.pattern, plan.key.equipment)

        val targets = plan.sets.mapIndexed { i, set ->
            val previous = latest.sets[i]
            val upper = set.upperReps ?: previous.upperReps ?: maxOf(defaultUpper, set.targetReps)
            if (!previous.completed || !previous.repsEntered) return@mapIndexed set.copy(upperReps = upper)
            val weight = previous.weightKg
            val nextWeight = weight?.let { ProgressionDefaults.nextWeight(it, increment, plan.load == ProgressionLoad.ASSISTANCE) }
            // Compare the actual hardware stage (including snapping), in either load direction.
            // Confirming a step confirms availability, not that a large relative jump is easy.
            // A plate hung on the body is a small part of what is lifted, so it is never a large jump.
            val jump = if (plan.load != ProgressionLoad.BODYWEIGHT && plan.load != ProgressionLoad.WEIGHTED_BODYWEIGHT && !increment.needsConfirmation &&
                weight != null && weight > 0.0 && nextWeight != null) kotlin.math.abs(nextWeight - weight) / weight else 0.0
            // 5 -> 10 kg doubles the load, 20 -> 25 kg adds a quarter: 20 reps at 5 kg are worth about 3 at 10 kg, 25 about 13.
            val ceiling = when {
                jump <= 0.15 + 1e-9 -> upper
                requires25Reps(jump) -> maxOf(upper, 25)
                else -> maxOf(upper, 20)
            }
            val reps = if (previous.progressionEligible && previous.reps > 0) previous.reps
                else previous.targetReps ?: set.targetReps
            set.copy(weightKg = weight, targetReps = reps,
                upperReps = ceiling)
        }.toMutableList()
        val groups = targets.indices.groupBy { targets[it].weightKg }
            .entries.sortedByDescending { if (plan.load == ProgressionLoad.ASSISTANCE) -(it.key ?: 0.0) else it.key ?: 0.0 }
        // Rebuild each missed top set from the reps actually done. Keep every other set at its last performance.
        // Reps at the ceiling are enough for a raise, so one unusually big day does not turn them into misses.
        val top = latest.sets.missedTopSets(plan.load == ProgressionLoad.ASSISTANCE)
        val missed = latest.sets.indices.filter { latest.sets[it] in top && latest.sets[it].reps < targets[it].upperReps!! }
        if (missed.isNotEmpty()) {
            missed.forEach { targets[it] = targets[it].copy(targetReps = latest.sets[it].reps + 1) }
            return targets
        }
        // An unfinished or uncertain set cannot confirm a progression or count as a miss.
        if (hold || latest.sets.any { !it.confirmed() }) return targets
        fun stepped(weight: Double?) = weight?.let { ProgressionDefaults.nextWeight(it, increment, plan.load == ProgressionLoad.ASSISTANCE) }
        // A raise moves one set first. History tells it apart from a planned ramp: these sets last shared the lighter weight.
        fun splitFrom(heavy: Map.Entry<Double?, List<Int>>, light: Map.Entry<Double?, List<Int>>): Boolean {
            if (heavy.key == null || light.key == null || heavy.key == light.key || stepped(light.key) != heavy.key) return false
            // Sets can follow on different days, so each heavier one is traced to its own last session before the raise.
            return heavy.value.all { i ->
                val before = comparable.firstOrNull { it.sets[i].weightKg != heavy.key } ?: return false
                before.sets[i].weightKg == light.key && light.value.all { before.sets[it].weightKg == light.key }
            }
        }
        fun floor(i: Int) = targets[i].lowerReps ?: ProgressionDefaults.lower(plan.pattern, minOf(targets[i].upperReps!!, defaultUpper))
        // Estimated from the reps really done, so leaving a raised ceiling costs reps only as the weight goes up.
        // Added or assisting weight is only part of the load, so there is no estimate to make from it.
        fun raisedReps(i: Int, to: Double): Int = targets[i].weightKg
            ?.let { EstimatedOneRepMax.repsAt(it, minOf(targets[i].targetReps, 36), to) }?.coerceAtLeast(floor(i)) ?: floor(i)
        for (group in groups) {
            val (weight, indices) = group
            // Waits until the heavier set it was split from reaches its target.
            if (groups.any { splitFrom(it, group) }) continue
            val waiting = groups.filter { splitFrom(group, it) }.flatMap { it.value }
            if (waiting.isNotEmpty()) {
                val reps = indices.minOf { targets[it].targetReps }
                fun needed(i: Int) = minOf(latest.sets[i].targetReps!!, targets[i].upperReps!!)
                val goal = indices.minOf(::needed)
                // A set that failed at the lighter weight does not follow yet, and nobody gains weight and reps at once.
                val ready = waiting.filter { i ->
                    val from = targets[i].weightKg!!
                    val minimum = if (from > 0.0 && requires25Reps((weight!! - from) / from)) 25 else 0
                    latest.sets[i].reps >= maxOf(goal, needed(i), minimum)
                }
                ready.forEach {
                    val own = latest.sets[it].reps
                    val estimate = if (plan.load == ProgressionLoad.EXTERNAL) raisedReps(it, weight!!) else own
                    targets[it] = targets[it].copy(weightKg = weight, targetReps = minOf(reps, own, estimate))
                }
                if (ready.isEmpty()) waiting.first().let { targets[it] = targets[it].copy(targetReps = latest.sets[it].reps + 1) }
                return targets
            }
            val below = indices.firstOrNull { targets[it].targetReps < targets[it].upperReps!! }
            if (below != null) {
                targets[below] = targets[below].copy(targetReps = targets[below].targetReps + 1)
                return targets
            }
            var streak = 0
            for (log in comparable) {
                val historicalIndices = if (weight == groups.first().key) {
                    val main = log.sets.indices.groupBy { log.sets[it].weightKg }
                        .entries.maxByOrNull { if (plan.load == ProgressionLoad.ASSISTANCE) -(it.key ?: 0.0) else it.key ?: 0.0 }
                    if (main == null || main.key != weight) break
                    main.value
                } else {
                    val sameWeight = log.sets.indices.filter { log.sets[it].weightKg == weight }
                    if (sameWeight != indices) break
                    sameWeight
                }
                val rows = historicalIndices.map { log.sets[it] }
                if (rows.any { !it.confirmed() }) continue
                if (historicalIndices.any { log.sets[it].reps < targets[it].upperReps!! }) break
                streak++
            }
            // Waiting at the heaviest successful group blocks progression of lighter groups.
            if (streak < settings.speed.confirmations) return targets
            if (plan.load == ProgressionLoad.BODYWEIGHT && plan.pattern in ProgressionDefaults.repsOnlyPatterns) {
                val lowest = indices.minBy { targets[it].targetReps }
                targets[lowest] = targets[lowest].copy(targetReps = targets[lowest].targetReps + 1)
                return targets
            }
            if (plan.load == ProgressionLoad.BODYWEIGHT || increment.needsConfirmation || increment.kg == null || weight == null) return targets
            val nextWeight = ProgressionDefaults.nextWeight(weight, increment, plan.load == ProgressionLoad.ASSISTANCE)
            if (nextWeight == weight) return targets
            if (ProgressionDefaults.keepsWeightOnBigStep(plan.pattern, plan.key.equipment) &&
                weight > 0.0 && kotlin.math.abs(nextWeight - weight) > weight * 0.15) return targets
            // Sets that climb to this weight keep climbing: the last one goes up. Straight sets raise the first, freshest one.
            val climbs = indices.first() > 0 && (0 until indices.first()).all { i ->
                val before = targets[i].weightKg ?: return@all false
                if (plan.load == ProgressionLoad.ASSISTANCE) before > weight else before < weight
            }
            val raised = if (climbs) indices.last() else indices.first()
            val reps = if (plan.load == ProgressionLoad.EXTERNAL) raisedReps(raised, nextWeight) else floor(raised)
            targets[raised] = targets[raised].copy(weightKg = nextWeight, targetReps = reps)
            return targets
        }
        return targets
    }

    @Deprecated("Use nextTargets with exercise-scoped confirmed history")
    fun decide(
        exercise: ExercisePlan,
        workingSets: List<CompletedSet>,
        minimumIncrementKg: Double,
    ): ProgressionDecision {
        require(workingSets.isNotEmpty())
        val reps = workingSets.map { it.reps }
        val averageRir = workingSets.mapNotNull { it.rir }.takeIf { it.isNotEmpty() }?.average()

        val allAtTop = reps.all { it >= exercise.repRange.last }
        if (allAtTop && (averageRir == null || averageRir >= 1.0)) {
            return ProgressionDecision.IncreaseWeight(
                incrementKg = minimumIncrementKg,
                reason = CoachReason.ALL_TOP,
            )
        }

        if (reps.any { it < exercise.repRange.first }) {
            return ProgressionDecision.Hold(CoachReason.BELOW_MIN)
        }

        return ProgressionDecision.AddReps(
            targetTotalRepIncrease = 1,
            reason = CoachReason.ADD_REP,
        )
    }
}
