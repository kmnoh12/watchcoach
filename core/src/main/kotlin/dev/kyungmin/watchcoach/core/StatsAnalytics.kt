package dev.kyungmin.watchcoach.core

import java.time.LocalDate
import java.time.ZoneId

/** Calculations shared by the statistics charts; periods include today and exclude future dates. */
object StatsAnalytics {
    val GROUPS = listOf("가슴", "어깨", "팔", "등", "코어", "하체")

    fun inPeriod(day: Long, today: Long, days: Int, previous: Boolean = false): Boolean {
        require(days >= 0)
        if (days == 0) return !previous && day <= today
        val end = today - if (previous) days else 0
        return day in (end - days + 1)..end
    }

    /** Monday-first running totals; the current line ends today, never projects future days. */
    fun weekVolumes(logs: List<WorkoutLog>, today: Long, previous: Boolean = false): List<Double> {
        val weekday = LocalDate.ofEpochDay(today).dayOfWeek.value - 1
        val monday = today - weekday - if (previous) 7 else 0
        val byDay = logs.groupBy { it.epochDay }
        var total = 0.0
        return List(if (previous) 7 else weekday + 1) { i ->
            total += byDay[monday + i].orEmpty().sumOf { it.volumeKg }
            // To the gram: the same sets added in another order must not read as a change.
            Math.round(total * 1000) / 1000.0
        }
    }

    fun muscleGroup(part: String): String = when (part) {
        "전면어깨", "측면어깨", "후면어깨" -> "어깨"
        "이두", "삼두" -> "팔"
        in BodyLoad.BACK_PARTS -> "등"
        in BodyLoad.LEG_PARTS -> "하체"
        else -> part
    }

    /**
     * Muscle weights folded into the stats groups. The muscles of one back movement work together, so they count once, by the
     * strongest; only the upper trapezius adds to that, as it did when the back was a single part.
     */
    fun groupShares(weights: Map<String, Double>): Map<String, Double> =
        weights.entries.groupBy { muscleGroup(it.key) }.mapValues { (group, parts) ->
            if (group != "등") parts.sumOf { it.value }
            else parts.filter { it.key != "상부승모" }.fold(0.0) { most, it -> maxOf(most, it.value) } + (weights["상부승모"] ?: 0.0)
        }

    /** Volume uses the exercise's catalog category. Whole-body lifts split by normalized muscle weights. */
    fun volumeByGroup(logs: List<ExerciseLog>, bodyOf: (String) -> String?, weightsOf: (String) -> Map<String, Double>?,
                      today: Long, days: Int, previous: Boolean = false): List<Double> {
        val totals = GROUPS.associateWith { 0.0 }.toMutableMap()
        for (log in logs.filter { inPeriod(it.epochDay, today, days, previous) }) {
            val body = bodyOf(log.exerciseId) ?: continue
            val shares = if (body == "전신") {
                val weights = weightsOf(log.exerciseId).orEmpty()
                // Keep the established volume split for cleans and snatches when their fatigue weights change.
                val reference = when (log.exerciseId) {
                    "power_clean", "hang_clean", "snatch" -> if (weights.isNotEmpty())
                        BodyLoad.referencePartWeights(body, "full_body", log.exerciseId) else weights
                    else -> weights
                }
                groupShares(reference).filter { it.key in GROUPS && it.value > 0 }
            } else mapOf(body to 1.0)
            val sum = shares.values.sum()
            if (sum <= 0) continue
            for ((group, weight) in shares) {
                val key = muscleGroup(group)
                if (key in totals) totals[key] = totals.getValue(key) + log.volumeKg * weight / sum
            }
        }
        return GROUPS.map { totals.getValue(it) }
    }

    data class Record(val exerciseId: String, val atMs: Long, val epochDay: Long,
                      val best: LoggedSet, val previous: LoggedSet)

    /**
     * A PR strictly improves the best weight × reps. For assisted work less help wins first, then more reps
     * at the same help. First attempts and ties are not broken records.
     */
    fun records(logs: List<ExerciseLog>, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): List<Record> {
        val bestByExercise = mutableMapOf<String, LoggedSet>()
        val latest = mutableMapOf<String, Record>()
        for (log in logs.sortedBy { BodyLoad.startedAtMs(it, zone) }) {
            val at = BodyLoad.startedAtMs(log, zone)
            if (at > nowMs) continue
            val assisted = AssistedExercise.matches(log)
            fun assistedSet(set: LoggedSet) = assisted || AssistedExercise.isAssisted(set.load)
            fun valid(set: LoggedSet): Boolean {
                if (!set.completed || !set.repsEntered || set.durationSeconds != null || set.reps <= 0 || set.isWarmup) return false
                return if (assistedSet(set)) {
                    val kg = AssistedExercise.helpKg(set.weightKg)
                    kg.isFinite() && kg >= 0.0
                } else set.weightKg?.let { kg -> kg.isFinite() && kg > 0 } == true
            }
            val candidates = log.sets.filter(::valid)
            val assistedLog = assisted || candidates.any { AssistedExercise.isAssisted(it.load) }
            val best = if (assistedLog) {
                candidates.fold<LoggedSet, LoggedSet?>(null) { leader, set ->
                    if (leader == null || AssistedExercise.betterAssistedAttempt(set.weightKg, set.reps, leader.weightKg, leader.reps)) set else leader
                }
            } else candidates.maxByOrNull { it.weightKg!! * it.reps }
            best ?: continue
            val previous = bestByExercise[log.exerciseId]
            val better = previous == null || if (assistedLog) {
                AssistedExercise.betterAssistedAttempt(best.weightKg, best.reps, previous.weightKg, previous.reps)
            } else best.weightKg!! * best.reps > previous.weightKg!! * previous.reps
            if (better) {
                bestByExercise[log.exerciseId] = best
                if (previous != null) latest[log.exerciseId] = Record(log.exerciseId, at, log.epochDay, best, previous)
            }
        }
        return latest.values.sortedByDescending { it.atMs }.take(3)
    }
}
