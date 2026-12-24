package dev.kyungmin.watchcoach.phone.ui

import android.content.Context
import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.*
import dev.kyungmin.watchcoach.phone.R
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal fun resultNumber(value: Double, locale: Locale = Locale.KOREA): String =
    LocaleFormat.formatDecimal(value, locale, 1)
/** One reading of a workout total on the result and in the record list. */
internal fun volumeText(kg: Double, known: Boolean, locale: Locale = Locale.KOREA): String =
    if (known) resultNumber(kg, locale) else "—"
internal data class ResultSet(val number: Int, val today: String, val previous: String, val record: Boolean)
/** Average seconds per repetition and how the pace moved through the sets: -1 quickening, 0 steady, 1 slowing, null unknown. */
internal data class ResultTempo(val average: String, val trend: Int?, val change: String?)
internal data class ResultExercise(val name: String, val best: String, val delta: String, val direction: Int?, val sets: List<ResultSet>, val tempo: ResultTempo? = null, val growth: String? = null, val exerciseId: String = "",
    val otherRoutine: Boolean = false, val changed: Boolean = false)

/** Wrist-observed repetition times only; the 8% steadiness band matches the in-workout set remarks. */
internal fun resultTempo(context: Context, metrics: List<ObservedMotionMetrics>): ResultTempo? {
    val reps = metrics.flatMap { it.reps }
    if (reps.isEmpty()) return null
    val average = reps.map { it.durationMs }.average().takeIf { it.isFinite() && it > 0 } ?: return null
    val ratios = metrics.mapNotNull { it.lateCycleChangeRatio?.takeIf(Double::isFinite) }
    val change = ratios.takeIf { it.isNotEmpty() }?.average()
    val trend = change?.let { if (it >= .08) 1 else if (it <= -.08) -1 else 0 }
    return ResultTempo(context.getString(R.string.result_tempo_seconds, LocaleFormat.formatFixed1(average / 1000.0, LocaleFormat.activeLocale(context))), trend,
        change?.takeIf { trend != 0 }?.let { context.getString(R.string.result_tempo_late, Math.round(it * 100).toInt()) })
}
/** How strongly each muscle is painted for one session: the statistics body's scale, before any recovery. */
internal fun muscleLevels(snapshot: WorkoutSnapshot, catalog: Map<String, ExerciseDefinition>): Map<String, Double> {
    val units = HashMap<String, Double>()
    snapshot.plannedSets.filter { it.completed && it.setType != "WARMUP" &&
        (if (it.exerciseKind == ExerciseKind.HOLD) it.durationSeconds != 0 else it.performedReps != 0) }.forEach { set ->
        val fallback = catalog[set.exerciseId]
        val body = set.bodyCategory.ifBlank { fallback?.bodyCategory.orEmpty() }
        val weights = BodyLoad.partWeights(body, set.pattern.ifBlank { fallback?.pattern.orEmpty() }, set.exerciseId)
            .ifEmpty { if (body in BodyLoad.RECOVERY_DAYS) mapOf(body to 1.0) else emptyMap() }
        for ((part, weight) in weights) if (weight > 0) units.merge(part, weight, Double::plus)
    }
    return units.mapValues { (it.value / BodyLoad.FULL_FATIGUE_SETS).coerceIn(0.0, 1.0) }
}

internal fun MuscleProgressRow.summaryLine(context: Context): String = buildString {
    val locale = LocaleFormat.activeLocale(context)
    fun n(value: Double) = resultNumber(value, locale)
    val name = DisplayLabels.bodyPart(context, group)
    append(if (previousSets != null) context.getString(R.string.result_muscle_previous, name, n(previousSets), n(sets)) else
        context.getString(R.string.result_muscle_sets, name, n(sets)) + when {
            first -> context.getString(R.string.result_muscle_first)
            newExercises == exercises -> ""
            else -> context.getString(R.string.result_muscle_history_unknown)
        })
    if (intensityPercent != null) {
        val value = n(if (kotlin.math.abs(intensityPercent) < 0.05) 0.0 else intensityPercent)
        append(context.getString(R.string.result_muscle_intensity, (if (intensityPercent > 0 && value != "0") "+" else "") + value))
        if (compared < exercises) append(context.getString(R.string.result_muscle_compared, compared, exercises))
    } else if (!first && exercises > newExercises) append(context.getString(R.string.result_muscle_compare_unavailable))
    if (newExercises > 0) append(context.getString(R.string.result_muscle_new, newExercises))
}

internal data class ResultPresentation(val title: String, val date: String, val photoDate: String, val minutes: Int,
    val volume: String, val exercises: List<ResultExercise>, val vitals: String, val recordCount: Int,
    val avgHeart: String = "—", val maxHeart: String = "—", val kcal: String = "—", val heartPoints: List<Pair<Long, Int>> = emptyList(),
    val muscleLines: List<String> = emptyList(),
    val shortDate: String = date.substringAfter("년 "),
    /** Sets credited to each body part today, and how strongly each muscle is painted (0..1). */
    val bodySets: List<Pair<String, Double>> = emptyList(), val muscleLevels: Map<String, Double> = emptyMap()) {
    val setCount get() = exercises.sumOf { it.sets.size }
    fun photoSummary(context: Context) = muscleLines.firstOrNull() ?: context.getString(R.string.result_no_body_comparison)
}

/** Presentation only: finished snapshots and the existing comparison/record rules remain authoritative. */
internal fun loadResultPresentation(context: Context, sessionId: String): ResultPresentation {
    val locale = LocaleFormat.activeLocale(context)
    val store = FinishedWorkoutStore(context)
    val all = store.allEvidence()
    val evidence = all.single { it.snapshot.sessionId == sessionId }
    val current = evidence.snapshot
    val records = all.map { it.snapshot }
    val comparisons = WorkoutComparison.compare(current, records)
    val hits = store.recordHits(sessionId).map { it.second }
    fun value(s: PlannedSetSnapshot): String = if (s.exerciseKind == ExerciseKind.HOLD)
        context.getString(R.string.result_value_seconds, s.durationSeconds?.toString() ?: "—") else
        context.getString(R.string.result_weight_reps, s.weightKg?.let { resultNumber(it, locale) } ?: "—", s.performedReps?.toString() ?: "—")
    val analyses = runCatching { SetAnalysisStore(context).loadForSession(sessionId) }.getOrDefault(emptyMap())
    // Per exercise row: assistance went up or down, where more of it is the easier set.
    val lessIsHarder = mutableListOf<Boolean>()
    val exercises = current.plannedSets.filter { it.completed }.groupBy { it.exerciseIndex }.values.map { group ->
        val sets = group.sortedBy { it.setIndex }
        val first = sets.first()
        val load = progressionLoad(first.exerciseId, first.exerciseName, first.pattern, first.equipment, sets.map { it.weightKg })
        val assisted = load == ProgressionLoad.ASSISTANCE
        /** Estimated 1RM of what was lifted: a weighted bodyweight set includes the body, assistance is not lifted at all. */
        fun estimate(of: WorkoutSnapshot, set: PlannedSetSnapshot): Double? {
            val kg = when (load) {
                ProgressionLoad.EXTERNAL -> set.weightKg
                ProgressionLoad.WEIGHTED_BODYWEIGHT -> ProgressionPlanStore(context).logs(of, 0)
                    .filter { it.exerciseId == set.exerciseId }.flatMap { it.sets }.firstNotNullOfOrNull { it.bodyWeightKg }
                    ?.plus(set.weightKg ?: 0.0)
                else -> null
            }
            return EstimatedOneRepMax.epley(kg, set.performedReps ?: 0)
        }
        val conditions = sets.map(WorkoutCondition::of).toSet()
        val baselines = conditions.map { it.exerciseId to it.grip }.distinct().mapNotNull { (id, grip) ->
            WorkoutComparison.baseline(current, records, id, grip)?.let { Triple(id, grip, it) }
        }
        val before = baselines.flatMap { (id, grip, found) -> WorkoutComparison.matching(found.snapshot, id, grip) }
        // First record means the exercise was never done, whatever the grip or routine.
        val doneBefore = records.any { record -> record.sessionId != current.sessionId && record.startedAtMs <= current.startedAtMs &&
            record.plannedSets.any { it.completed && it.exerciseId == first.exerciseId } }
        val best = sets.maxWith(compareBy<PlannedSetSnapshot> { if (it.exerciseKind == ExerciseKind.HOLD) (it.durationSeconds ?: 0).toDouble() else if (assisted) -(it.weightKg ?: Double.MAX_VALUE) else it.weightKg ?: -1.0 }.thenBy { it.performedReps ?: -1 })
        val changes = comparisons.filter { it.condition in conditions }
        val weights = changes.flatMap { it.sameReps }.map { it.currentWeightsKg.max() - it.previousWeightsKg.max() }.filter { it != 0.0 }
        lessIsHarder += assisted && weights.isNotEmpty()
        val reps = changes.flatMap { it.sameWeight }.filter { it.comparableSetCount }.sumOf { it.currentReps - it.previousReps }
        val hold = first.exerciseKind == ExerciseKind.HOLD
        val seconds = if (hold && before.size == sets.size && before.isNotEmpty() && (before + sets).all { it.durationSeconds != null })
            sets.sumOf { it.durationSeconds!! } - before.sumOf { it.durationSeconds!! } else null
        val comparableReps = changes.flatMap { it.sameWeight }.filter { it.comparableSetCount }
        val delta: Double? = if (hold) seconds?.toDouble() else weights.maxOrNull() ?: reps.toDouble().takeIf { comparableReps.isNotEmpty() && changes.all { it.previous != null && !it.setCountChanged && it.current.volumeKgReps != null && it.previous?.volumeKgReps != null } }
        val nowRm = if (hold) null else sets.filter { it.setType == "NORMAL" }.mapNotNull { estimate(current, it) }.maxOrNull()
        val prevRm = if (hold || changes.any { it.previous == null }) null else baselines
            .flatMap { (id, grip, found) -> WorkoutComparison.matching(found.snapshot, id, grip).mapNotNull { estimate(found.snapshot, it) } }.maxOrNull()
        val growthRatio = if (nowRm != null && prevRm != null && prevRm > 0) nowRm / prevRm - 1 else null
        val direction = growthRatio?.let { if (it > .005) 1 else if (it < -.005) -1 else 0 } ?: delta?.compareTo(0.0)
        // The plain change (kg, reps, seconds) when there is one; a percentage of the estimated 1RM only when weight and
        // reps both moved, so there is no single plain number.
        val plain = delta != null && delta != 0.0 && (assisted || direction == null || direction == 0 || delta.compareTo(0.0) == direction)
        val percent = !plain && growthRatio != null && direction != 0
        val label = when {
            plain -> (if (delta!! > 0) "+" else "−") + resultNumber(kotlin.math.abs(delta), locale) + if (hold) context.getString(R.string.unit_sec_short) else if (weights.isNotEmpty()) "kg" else context.getString(R.string.unit_reps_short)
            percent -> "%+.1f%%".format(locale, growthRatio!! * 100)
            direction == 0 -> context.getString(R.string.result_same_as_last)
            doneBefore -> "—"
            else -> context.getString(R.string.result_first)
        }
        val hit = hits.firstOrNull { it.exerciseId == first.exerciseId }
        val normal = sets.filter { it.setType == "NORMAL" }
        val recordSet = hit?.let { h -> normal.firstOrNull { set ->
            when (h.kind) {
                RecordKind.HEAVIEST_WEIGHT -> set.weightKg == h.value
                RecordKind.SAME_WEIGHT_REPS -> set.performedReps == h.value.toInt() && (h.weightKg == null || set.weightKg == h.weightKg)
                RecordKind.ESTIMATED_ONE_REP_MAX -> estimate(current, set)?.let { kotlin.math.abs(it - h.value) < .001 } == true
                RecordKind.BEST_VOLUME -> false
            }
        } ?: normal.maxWithOrNull(compareBy<PlannedSetSnapshot> { it.weightKg ?: -1.0 }.thenBy { it.performedReps ?: -1 }) }
        val tempo = resultTempo(context, sets.mapNotNull { s -> analyses[SetIdentity.key(s.exerciseId, s.setIndex, s.setId, s.attemptId)]?.takeIf { it.trackingMode != "MANUAL_REQUIRED" }?.motionMetrics })
        ResultExercise(DisplayLabels.exerciseName(context, first.exerciseId, first.exerciseName.ifBlank { first.exerciseId }), value(best), label, direction, sets.map { s ->
            val isRecord = s === recordSet
            ResultSet(s.setIndex + 1, value(s), before.singleOrNull { it.setIndex == s.setIndex && it.setType == s.setType &&
                it.exerciseId == s.exerciseId && it.gripType == s.gripType }?.let(::value) ?: "—", isRecord)
        }, tempo, if (nowRm != null && prevRm != null) (if (resultNumber(prevRm) == resultNumber(nowRm)) context.getString(R.string.result_1rm, resultNumber(nowRm, locale)) else context.getString(R.string.result_1rm_change, resultNumber(prevRm, locale), resultNumber(nowRm, locale))) else null, first.exerciseId,
            baselines.any { it.third.otherRoutine }, plain || percent)
    }.mapIndexed { i, row -> if (lessIsHarder[i]) row.copy(direction = row.direction?.let { -it }) else row }
    val date = Instant.ofEpochMilli(current.startedAtMs).atZone(ZoneId.systemDefault())
    val heart = WorkoutVitalsStore(context).summary(sessionId, current.startedAtMs, evidence.finishedAtMs)
    val kcal = runCatching {
        val fallback = UserProfileStore(context).profileForSession(sessionId)
        val profile = WorkoutWearingStore(context).frozenBodyProfile(sessionId, fallback).getOrThrow()
        (WorkoutEnergyStore(context).estimate(evidence, profile).opt("active_kcal") as? Number)?.toInt()
    }.getOrNull()
    val wearing = WorkoutWearingStore(context)
    val catalog = WorkoutData.catalog.associateBy { it.id }
    val progress = muscleProgress(current, records, catalog,
        frozenWeightOf = { wearing.frozenBodyProfile(it, null).getOrNull()?.weightKg })
    val muscleLines = progress.map { it.summaryLine(context) }
    return ResultPresentation(DisplayLabels.title(context, evidence.title), LocaleFormat.formatFullDateTime(date, locale),
        date.format(DateTimeFormatter.ofPattern("MM.dd EEE", locale)).uppercase(locale), evidence.minutes,
        finishedVolume(current).totalKg.let { volumeText(it ?: 0.0, it != null, locale) }, exercises,
        context.getString(R.string.result_vitals, heart.average?.toInt()?.toString() ?: "—", heart.maximum?.toString() ?: "—", kcal?.let { context.getString(R.string.result_approx_kcal, it) } ?: "—kcal"), hits.size,
        heart.average?.toInt()?.toString() ?: "—", heart.maximum?.toString() ?: "—", kcal?.toString() ?: "—", heart.points.map { it.receivedAtMs to it.bpm }, muscleLines,
        shortDate = LocaleFormat.formatShortDateTime(date, locale),
        bodySets = progress.map { it.group to it.sets }, muscleLevels = muscleLevels(current, catalog))
}
