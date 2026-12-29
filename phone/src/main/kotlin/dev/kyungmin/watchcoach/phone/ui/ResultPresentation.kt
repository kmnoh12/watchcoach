package dev.kyungmin.watchcoach.phone.ui

import android.content.Context
import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.*
import dev.kyungmin.watchcoach.phone.R
import java.time.format.DateTimeFormatter
import java.util.Locale

internal fun resultNumber(value: Double, locale: Locale = Locale.KOREA): String =
    LocaleFormat.formatDecimal(value, locale, 1)
/** One reading of a workout total on the result and in the record list. */
internal fun volumeText(kg: Double, known: Boolean, locale: Locale = Locale.KOREA): String =
    if (known) resultNumber(kg, locale) else "—"
internal fun resultWeightUnit(exerciseId: String, pounds: Boolean, poundExercises: Set<String>): WeightUnit {
    val useLb = if (poundExercises.isEmpty()) pounds else exerciseId in poundExercises
    return if (useLb) WeightUnit.LB else WeightUnit.KG
}

internal data class ResultSet(val number: Int, val today: String, val previous: String, val record: Boolean)
/** Average seconds per repetition and how the pace moved through the sets: -1 quickening, 0 steady, 1 slowing, null unknown. */
internal data class ResultTempo(val average: String, val trend: Int?, val change: String?)
internal data class ResultExercise(val name: String, val best: String, val delta: String, val direction: Int?, val sets: List<ResultSet>, val tempo: ResultTempo? = null, val growth: String? = null, val exerciseId: String = "",
    val otherRoutine: Boolean = false, val changed: Boolean = false, val cardio: CardioRecord? = null)
internal data class ResultRecord(val exerciseId: String, val name: String, val tier: RecordTier, val headline: String, val detail: String)
internal data class ResultSessionDelta(
    val volumeDelta: String?,
    val volumePercent: String?,
    val volumeDirection: Int,
    val repsDelta: String?,
    val repsDirection: Int,
)
internal data class ResultNextGoal(
    val exerciseId: String,
    val name: String,
    val target: String,
    val delta: String?,
    val steppedUp: Boolean,
)

/** Only rows where sets or strength intensity actually increased belong on the result screen's growth card. */
internal fun MuscleProgressRow.hasGrowth(): Boolean =
    (previousSets != null && sets > previousSets + 1e-6) ||
        (intensityPercent != null && intensityPercent >= 0.05)

internal fun resultRecords(
    context: Context,
    hits: List<Pair<String, RecordHit>>,
    pounds: Boolean,
    poundExercises: Set<String> = emptySet(),
): List<ResultRecord> {
    val locale = LocaleFormat.activeLocale(context)
    return hits.map { (rawName, hit) ->
        val name = DisplayLabels.exerciseName(context, hit.exerciseId, rawName)
        val useLb = resultWeightUnit(hit.exerciseId, pounds, poundExercises) == WeightUnit.LB
        val ui = RecordPresentation.record(context, name, hit, useLb)
        val detail = if (hit.kind == RecordKind.HEAVIEST_WEIGHT && hit.value < hit.previous) {
            val unit = if (useLb) POUNDS_PER_KG else 1.0
            val suffix = if (useLb) "lb" else "kg"
            val prevText = LocaleFormat.formatDecimal(hit.previous * unit, locale)
            val diffText = LocaleFormat.formatDecimal((hit.previous - hit.value) * unit, locale)
            "${context.getString(R.string.result_previous)} $prevText$suffix · −$diffText$suffix"
        } else ui.detail
        ResultRecord(hit.exerciseId, name, ui.tier, ui.headline, detail)
    }.sortedBy { it.tier.ordinal }
}

internal fun resultSessionDelta(
    context: Context,
    current: WorkoutSnapshot,
    comparisons: List<WorkoutConditionComparison>,
    locale: Locale = LocaleFormat.activeLocale(context),
    volumeUnit: WeightUnit = WeightUnit.KG,
): ResultSessionDelta? {
    val compared = comparisons.filter { it.previous != null }
    if (compared.isEmpty()) return null
    val holdConditions = current.plannedSets
        .filter { it.completed && it.setType == "NORMAL" && it.exerciseKind == ExerciseKind.HOLD }
        .map(WorkoutCondition::of)
        .toSet()
    val volumeCompared = compared.filter { it.current.volumeKgReps != null && it.previous?.volumeKgReps != null }
    var volumeDelta: String? = null
    var volumePercent: String? = null
    var volumeDirection = 0
    if (volumeCompared.isNotEmpty()) {
        val prevVol = volumeCompared.sumOf { it.previous!!.volumeKgReps!! }
        val currVol = volumeCompared.sumOf { it.current.volumeKgReps!! }
        val diffKg = currVol - prevVol
        volumeDirection = when {
            diffKg >= 0.05 -> 1
            diffKg <= -0.05 -> -1
            else -> 0
        }
        volumeDelta = if (volumeDirection == 0) context.getString(R.string.result_unchanged)
        else (if (volumeDirection > 0) "+" else "−") + resultNumber(volumeUnit.fromKg(kotlin.math.abs(diffKg)), locale) + volumeUnit.label
        if (volumeDirection != 0 && prevVol > 0.0) {
            val pct = (diffKg / prevVol * 100.0).takeIf { it.isFinite() }
            if (pct != null && kotlin.math.abs(pct) >= 0.05) {
                volumePercent = "%+.1f%%".format(locale, pct)
            }
        }
    }
    val repsCompared = compared.filter {
        it.condition !in holdConditions &&
            it.current.reps != null &&
            it.previous?.reps != null &&
            (it.current.reps!! > 0L || it.previous!!.reps!! > 0L)
    }
    var repsDelta: String? = null
    var repsDirection = 0
    if (repsCompared.isNotEmpty()) {
        val prevReps = repsCompared.sumOf { it.previous!!.reps!! }
        val currReps = repsCompared.sumOf { it.current.reps!! }
        val diffReps = currReps - prevReps
        repsDirection = diffReps.compareTo(0L)
        repsDelta = when {
            diffReps == 0L -> context.getString(R.string.result_unchanged)
            diffReps > 0L -> "+" + context.countText(R.plurals.count_reps, diffReps.toInt(), diffReps)
            else -> "−" + context.countText(R.plurals.count_reps, (-diffReps).toInt(), -diffReps)
        }
    }
    if (volumeDelta == null && repsDelta == null) return null
    return ResultSessionDelta(volumeDelta, volumePercent, volumeDirection, repsDelta, repsDirection)
}

internal fun resultNextGoals(
    context: Context,
    current: WorkoutSnapshot,
    currentLogs: List<ExerciseLog>,
    earlierHistory: List<ExerciseLog>,
    settings: ProgressionSettings,
    catalog: Map<String, ExerciseDefinition>,
    locale: Locale = LocaleFormat.activeLocale(context),
    pounds: Boolean = false,
    poundExercises: Set<String> = emptySet(),
    routine: WorkoutRoutine? = null,
): List<ResultNextGoal> {
    if (!settings.enabled) return emptyList()
    val incrementStore = ProgressionIncrementStore(context)
    val engine = ProgressionEngine()
    val logsByIndex = currentLogs.associateBy { it.exerciseIndex }

    val candidates = current.plannedSets.filter { it.completed && it.cardioSettings == null }
        .groupBy { it.exerciseIndex }
        .values
        .mapNotNull { group ->
            val sets = group.sortedBy { it.setIndex }
            val first = sets.first()
            val unit = resultWeightUnit(first.exerciseId, pounds, poundExercises)
            fun formatTarget(weightKg: Double?, reps: Int, load: ProgressionLoad): String =
                if (weightKg == null || (load == ProgressionLoad.BODYWEIGHT && weightKg == 0.0)) {
                    context.countText(R.plurals.count_reps, reps)
                } else {
                    val weight = resultNumber(unit.fromKg(weightKg), locale) + unit.label
                    context.getString(R.string.result_weight_reps, weight, reps.toString())
                }
            val def = catalog[first.exerciseId]
            val name = DisplayLabels.exerciseName(context, first.exerciseId, first.exerciseName.ifBlank { first.exerciseId })
            if (first.exerciseKind == ExerciseKind.HOLD) {
                val work = sets.filter { it.setType != "WARMUP" }
                if (work.isEmpty()) return@mapNotNull null
                val currentTarget = work.mapNotNull { it.targetDurationSeconds ?: it.durationSeconds }.maxOrNull() ?: 30
                val logged = work.map {
                    LoggedSet(
                        it.weightKg, 0, isWarmup = false, completed = it.completed, repsEntered = true,
                        durationSeconds = it.durationSeconds, targetDurationSeconds = it.targetDurationSeconds ?: currentTarget,
                    )
                }
                val nextSec = HoldExercise.nextTarget(logged, currentTarget)
                val steppedUp = nextSec > currentTarget
                val delta = if (steppedUp) "+${nextSec - currentTarget}${context.getString(R.string.unit_sec_short)}" else null
                return@mapNotNull ResultNextGoal(
                    first.exerciseId, name, context.getString(R.string.result_value_seconds, nextSec.toString()),
                    delta, steppedUp,
                )
            }
            val currentLog = logsByIndex[first.exerciseIndex] ?: return@mapNotNull null
            val equipment = first.equipment.ifBlank { def?.equipment.orEmpty() }
            val pattern = first.pattern.ifBlank { def?.pattern.orEmpty() }
            val defaultUpper = ProgressionDefaults.upper(pattern) ?: return@mapNotNull null
            val load = progressionLoad(
                first.exerciseId, first.exerciseName.ifBlank { def?.name.orEmpty() },
                pattern, equipment, sets.map { it.weightKg },
            )
            val allSetsForExercise = current.plannedSets.filter { it.exerciseIndex == first.exerciseIndex }.sortedBy { it.setIndex }
            val daySets = currentLog.sets.mapIndexed { i, s ->
                val targetReps = s.targetReps?.takeIf { it > 0 } ?: s.reps.takeIf { it > 0 } ?: defaultUpper
                val upper = s.upperReps ?: maxOf(defaultUpper, targetReps)
                val pos = s.positionKey.ifEmpty {
                    val raw = allSetsForExercise.getOrNull(i)
                    "${raw?.setId ?: i}:${if (s.isWarmup) "WARMUP" else "NORMAL"}:${raw?.gripType.orEmpty()}"
                }
                ProgressionSetTarget(pos, s.weightKg, targetReps, s.isWarmup, upper)
            }
            val normalizedCurrent = currentLog.copy(
                equipment = equipment,
                sets = currentLog.sets.zip(daySets).map { (s, p) ->
                    s.copy(
                        positionKey = p.positionKey,
                        targetReps = s.targetReps?.takeIf { it > 0 } ?: p.targetReps,
                        upperReps = s.upperReps ?: p.upperReps,
                    )
                },
            )
            val ownHistory = earlierHistory
                .filter { it.exerciseId == first.exerciseId }
                .map { log ->
                    val normEquip = log.equipment.ifBlank { def?.equipment.orEmpty() }
                    if (normEquip == log.equipment) log else log.copy(equipment = normEquip)
                }
                .filter { it.equipment == equipment } + normalizedCurrent
            val increment = incrementStore.candidate(
                first.exerciseId, equipment, ownHistory.flatMap { it.sets }.mapNotNull { it.weightKg }, unit,
            ).getOrDefault(ProgressionDefaults.increment(equipment, unit = unit, exerciseId = first.exerciseId))
            val plan = ProgressionPlan(
                ProgressionKey(current.routineId, first.exerciseId, first.exerciseIndex, equipment,
                    current.plannedSets.filter { it.exerciseId == first.exerciseId && it.exerciseIndex != first.exerciseIndex }.mapTo(mutableSetOf()) { it.exerciseIndex }),
                daySets, pattern, load,
            )
            // Sets added or left out only that day are not in the saved routine, and the next plan is made from the routine.
            val saved = routine?.exercises?.getOrNull(first.exerciseIndex)
                ?.takeIf { it.exercise.id == first.exerciseId && it.exercise.equipment == equipment }?.sets
                ?.takeIf { sets -> sets.count { it.setType != SetType.WARMUP } != daySets.count { !it.isWarmup } }
                ?.map { set ->
                    ProgressionSetTarget(set.positionKey(), set.weightKg, set.targetReps, set.setType == SetType.WARMUP,
                        daySets.firstOrNull { it.positionKey == set.positionKey() }?.upperReps)
                }
            val next = saved?.let { engine.nextTargets(plan.copy(sets = it), ownHistory, settings, increment) }
                ?: engine.nextTargets(plan, ownHistory, settings, increment) ?: return@mapNotNull null
            val nextByPosition = next.associateBy { it.positionKey }
            // The next goal's delta is relative to the completed set, including a retry after a miss.
            val workPairs = daySets.indices.mapNotNull { i ->
                val row = normalizedCurrent.sets[i]
                if (row.isWarmup || !row.completed || !row.repsEntered || !row.progressionEligible || row.reps <= 0) null
                else nextByPosition[daySets[i].positionKey]?.let { daySets[i].copy(targetReps = row.reps) to it }
            }
            if (workPairs.isEmpty()) return@mapNotNull null
            val assisted = AssistedExercise.isAssisted(load)
            val weightChanged = workPairs.filter { (old, nxt) -> old.weightKg != nxt.weightKg }
                .maxByOrNull { (_, nxt) -> if (assisted) -(nxt.weightKg ?: Double.MAX_VALUE) else nxt.weightKg ?: -1.0 }
            if (weightChanged != null) {
                val (old, nxt) = weightChanged
                val diffKg = if (old.weightKg != null && nxt.weightKg != null) nxt.weightKg!! - old.weightKg!! else null
                val delta = diffKg?.takeIf { kotlin.math.abs(it) >= 0.05 }?.let {
                    val amount = unit.fromKg(kotlin.math.abs(it))
                    val displayed = if (unit == WeightUnit.LB) roundPounds(amount) else amount
                    (if (it > 0) "+" else "−") + resultNumber(displayed, locale) + unit.label
                }
                return@mapNotNull ResultNextGoal(
                    first.exerciseId, name, formatTarget(nxt.weightKg, nxt.targetReps, load), delta, steppedUp = true,
                )
            }
            val repsChanged = workPairs.firstOrNull { (old, nxt) -> nxt.targetReps > old.targetReps }
            if (repsChanged != null) {
                val (old, nxt) = repsChanged
                val diffReps = nxt.targetReps - old.targetReps
                return@mapNotNull ResultNextGoal(
                    first.exerciseId, name, formatTarget(nxt.weightKg, nxt.targetReps, load),
                    "+" + context.countText(R.plurals.count_reps, diffReps.toInt(), diffReps), steppedUp = true,
                )
            }
            val holdTarget = workPairs.map { it.second }
                .maxWithOrNull(compareBy<ProgressionSetTarget> {
                    if (assisted) -(it.weightKg ?: Double.MAX_VALUE) else it.weightKg ?: -1.0
                }.thenBy { it.targetReps }) ?: return@mapNotNull null
            ResultNextGoal(
                first.exerciseId, name, formatTarget(holdTarget.weightKg, holdTarget.targetReps, load),
                delta = null, steppedUp = false,
            )
        }
    val stepped = candidates.filter { it.steppedUp }
    return (if (stepped.isNotEmpty()) stepped else candidates).take(3)
}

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
    snapshot.plannedSets.filter { it.completed && it.cardioSettings == null && it.setType != "WARMUP" &&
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
        context.countText(R.plurals.result_muscle_sets, if (n(sets) == "1") 1 else 2, name, n(sets)) + when {
            first -> context.getString(R.string.result_muscle_first)
            newExercises == exercises -> ""
            else -> context.getString(R.string.result_muscle_history_unknown)
        })
    if (intensityPercent != null) {
        val value = n(if (kotlin.math.abs(intensityPercent) < 0.05) 0.0 else intensityPercent)
        append(context.getString(R.string.result_muscle_intensity, (if (intensityPercent > 0 && value != "0") "+" else "") + value))
    } else if (!first && exercises > newExercises) append(context.getString(R.string.result_muscle_compare_unavailable))
    if (newExercises > 0) append(context.countText(R.plurals.result_muscle_new, newExercises))
}

internal data class ResultPresentation(val title: String, val date: String, val photoDate: String, val minutes: Int,
    val volume: String, val exercises: List<ResultExercise>, val vitals: String, val recordCount: Int,
    val avgHeart: String = "—", val maxHeart: String = "—", val kcal: String = "—", val heartPoints: List<Pair<Long, Int>> = emptyList(),
    val muscleLines: List<String> = emptyList(),
    val shortDate: String = date.substringAfter("년 "),
    /** How strongly each muscle is painted on the body (0..1). */
    val muscleLevels: Map<String, Double> = emptyMap(),
    val records: List<ResultRecord> = emptyList(),
    val sessionDelta: ResultSessionDelta? = null,
    val nextGoals: List<ResultNextGoal> = emptyList(),
    val volumeUnit: String = "kg",
) {
    val volumeWithUnit get() = volume + volumeUnit
    val setCount get() = exercises.filter { it.cardio == null }.sumOf { it.sets.size }
    val hasHeart get() = heartPoints.isNotEmpty() || avgHeart != "—"
    val cardioRows get() = exercises.mapNotNull { it.cardio }
    val cardioOnly get() = if (setCount == 0) cardioRows else emptyList()
}

internal fun ResultPresentation.headline(context: Context): List<Triple<String, String, String>> {
    val duration = context.getString(R.string.result_duration)
    val rows = cardioOnly
    if (rows.isNotEmpty()) return buildList {
        if (minutes > 0) add(Triple("$minutes", context.getString(R.string.unit_min_short), duration))
        rows.cardioStats(context).forEach { add(Triple(it.value, it.unit, it.label)) }
        if (size < 3 && !hasHeart && kcal != "—") add(Triple(kcal, "kcal", context.getString(R.string.result_calories)))
    }
    return listOf(
        Triple("$minutes", context.getString(R.string.unit_min_short), duration),
        Triple(volume, volumeUnit, context.getString(R.string.stats_total_volume)),
        Triple("$setCount", "", context.getString(R.string.result_sets)),
    )
}

/** Presentation only: finished snapshots and the existing comparison/record rules remain authoritative. */
internal fun loadResultPresentation(context: Context, sessionId: String): ResultPresentation {
    val locale = LocaleFormat.activeLocale(context)
    val store = FinishedWorkoutStore(context)
    val all = store.allEvidence()
    val evidence = all.single { it.snapshot.sessionId == sessionId }
    val current = evidence.snapshot
    val done = current.plannedSets.filter { it.completed }
    val heart = WorkoutVitalsStore(context).summary(sessionId, current.startedAtMs, evidence.finishedAtMs)
    val cardio = done.mapNotNull { it.cardioRecord }
    val onlyCardio = cardio.isNotEmpty() && cardio.size == done.size
    val single = cardio.singleOrNull().takeIf { onlyCardio }
    val history = if (cardio.isEmpty()) emptyMap() else all.flatMap { item ->
        item.snapshot.plannedSets.filter { it.completed }.mapNotNull { it.cardioRecord }
    }.groupBy { it.settings.machine }
    fun cardioExercise(record: CardioRecord): ResultExercise {
        val previous = history[record.settings.machine].orEmpty().filter { it.startedMs < record.startedMs }
            .maxByOrNull { it.startedMs }
        val difference = previous?.let { cardioMinutes(record.elapsedMs) - cardioMinutes(it.elapsedMs) }
        val delta = when {
            difference == null -> context.getString(R.string.result_first)
            difference == 0L -> context.getString(R.string.result_same_as_last)
            else -> (if (difference > 0) "+" else "−") + context.cardioDuration(kotlin.math.abs(difference))
        }
        return ResultExercise(record.title(context), record.details(context), delta, difference?.compareTo(0L), emptyList(),
            exerciseId = record.settings.machine.exerciseId, changed = difference != null && difference != 0L, cardio = record)
    }
    val records = all.map { it.snapshot }
    val comparisons = WorkoutComparison.compare(current, records)
    val rawHits = store.recordHits(sessionId)
    val hits = rawHits.map { it.second }
    val pounds = store.usePounds(sessionId)
    val poundExercises = store.poundExercises(sessionId)
    val recordItems = resultRecords(context, rawHits, pounds, poundExercises)
    val volumeUnit = if (pounds) WeightUnit.LB else WeightUnit.KG
    val sessionDelta = resultSessionDelta(context, current, comparisons, locale, volumeUnit)
    val analyses = runCatching { SetAnalysisStore(context).loadForSession(sessionId) }.getOrDefault(emptyMap())
    // Per exercise row: assistance went up or down, where more of it is the easier set.
    val exercises = done.groupBy { it.exerciseIndex }.values.flatMap { group ->
        val sets = group.sortedBy { it.setIndex }
        val first = sets.first()
        if (first.cardioRecord != null) return@flatMap sets.mapNotNull { it.cardioRecord }.map(::cardioExercise)
        val unit = resultWeightUnit(first.exerciseId, pounds, poundExercises)
        fun weight(kg: Double) = resultNumber(unit.fromKg(kg), locale)
        fun value(s: PlannedSetSnapshot): String {
            if (s.exerciseKind == ExerciseKind.HOLD) {
                return context.getString(R.string.result_value_seconds, s.durationSeconds?.toString() ?: "—")
            }
            val loadText = (s.weightKg?.let(::weight) ?: "—") + unit.label
            return context.getString(R.string.result_weight_reps, loadText, s.performedReps?.toString() ?: "—")
        }
        val load = progressionLoad(first.exerciseId, first.exerciseName, first.pattern, first.equipment, sets.map { it.weightKg })
        val assisted = AssistedExercise.isAssisted(load)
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
        val best = sets.maxWith(compareBy<PlannedSetSnapshot> {
            when {
                it.exerciseKind == ExerciseKind.HOLD -> (it.durationSeconds ?: 0).toDouble()
                assisted -> -AssistedExercise.helpKg(it.weightKg)
                else -> it.weightKg ?: -1.0
            }
        }.thenBy { it.performedReps ?: -1 })
        val changes = comparisons.filter { it.condition in conditions }
        val weights = changes.flatMap { it.sameReps }.map {
            if (assisted) it.currentWeightsKg.min() - it.previousWeightsKg.min()
            else it.currentWeightsKg.max() - it.previousWeightsKg.max()
        }.filter { it != 0.0 }
        val reps = changes.flatMap { it.sameWeight }.filter { it.comparableSetCount }.sumOf { it.currentReps - it.previousReps }
        val hold = first.exerciseKind == ExerciseKind.HOLD
        val seconds = if (hold && before.size == sets.size && before.isNotEmpty() && (before + sets).all { it.durationSeconds != null })
            sets.sumOf { it.durationSeconds!! } - before.sumOf { it.durationSeconds!! } else null
        val comparableReps = changes.flatMap { it.sameWeight }.filter { it.comparableSetCount }
        val weightDelta = if (assisted) weights.minOrNull() else weights.maxOrNull()
        val delta: Double? = if (hold) seconds?.toDouble() else weightDelta ?: reps.toDouble().takeIf {
            comparableReps.isNotEmpty() && changes.all {
                it.previous != null && !it.setCountChanged &&
                    (assisted || (it.current.volumeKgReps != null && it.previous?.volumeKgReps != null))
            }
        }
        val nowRm = if (hold) null else sets.filter { it.setType == "NORMAL" }.mapNotNull { estimate(current, it) }.maxOrNull()
        val prevRm = if (hold || changes.any { it.previous == null }) null else baselines
            .flatMap { (id, grip, found) -> WorkoutComparison.matching(found.snapshot, id, grip).mapNotNull { estimate(found.snapshot, it) } }.maxOrNull()
        val growthRatio = if (nowRm != null && prevRm != null && prevRm > 0) nowRm / prevRm - 1 else null
        val direction = growthRatio?.let { if (it > .005) 1 else if (it < -.005) -1 else 0 }
            ?: AssistedExercise.directionOfDelta(assisted, delta, weights.isNotEmpty())
        // The plain change (kg, reps, seconds) when there is one; a percentage of the estimated 1RM only when weight and
        // reps both moved, so there is no single plain number.
        val plain = delta != null && delta != 0.0 && !(load == ProgressionLoad.WEIGHTED_BODYWEIGHT && growthRatio != null) &&
            (assisted || direction == null || direction == 0 || delta.compareTo(0.0) == direction)
        val percent = !plain && growthRatio != null && direction != 0
        val label = when {
            plain -> {
                val magnitude = kotlin.math.abs(delta!!)
                val change = when {
                    hold -> resultNumber(magnitude, locale) + context.getString(R.string.unit_sec_short)
                    weights.isNotEmpty() -> weight(magnitude) + unit.label
                    else -> context.countText(R.plurals.count_reps, magnitude.toInt())
                }
                (if (delta > 0) "+" else "−") + change
            }
            percent -> "%+.1f%%".format(locale, growthRatio!! * 100)
            direction == 0 -> context.getString(R.string.result_same_as_last)
            doneBefore -> "—"
            else -> context.getString(R.string.result_first)
        }
        val hit = hits.firstOrNull { it.exerciseId == first.exerciseId }
        val normal = sets.filter { it.setType == "NORMAL" }
        val recordSet = hit?.let { h -> normal.firstOrNull { set ->
            when (h.kind) {
                RecordKind.HEAVIEST_WEIGHT -> if (assisted) AssistedExercise.helpKg(set.weightKg) == h.value else set.weightKg == h.value
                RecordKind.SAME_WEIGHT_REPS -> set.performedReps == h.value.toInt() && (h.weightKg == null || set.weightKg == h.weightKg)
                RecordKind.ESTIMATED_ONE_REP_MAX -> estimate(current, set)?.let { kotlin.math.abs(it - h.value) < .001 } == true
                RecordKind.BEST_VOLUME -> false
            }
        } ?: normal.maxWithOrNull(compareBy<PlannedSetSnapshot> { if (assisted) -AssistedExercise.helpKg(it.weightKg) else it.weightKg ?: -1.0 }.thenBy { it.performedReps ?: -1 }) }
        val tempo = resultTempo(context, sets.mapNotNull { s -> analyses[SetIdentity.key(s.exerciseId, s.setIndex, s.setId, s.attemptId)]?.takeIf { it.trackingMode != "MANUAL_REQUIRED" }?.motionMetrics })
        val growth = if (nowRm != null && prevRm != null) {
            val previous = weight(prevRm)
            val latest = weight(nowRm)
            if (previous == latest) context.getString(R.string.result_1rm, latest + unit.label)
            else context.getString(R.string.result_1rm_change, previous, latest + unit.label)
        } else null
        listOf(ResultExercise(DisplayLabels.exerciseName(context, first.exerciseId, first.exerciseName.ifBlank { first.exerciseId }), value(best), label, direction, sets.map { s ->
            val isRecord = s === recordSet
            ResultSet(s.setIndex + 1, value(s), before.singleOrNull { it.setIndex == s.setIndex && it.setType == s.setType &&
                it.exerciseId == s.exerciseId && it.gripType == s.gripType }?.let(::value) ?: "—", isRecord)
        }, tempo, growth, first.exerciseId,
            baselines.any { it.third.otherRoutine }, plain || percent))
    }
    val date = evidence.displayStart()
    val kcal = (runCatching {
        val fallback = UserProfileStore(context).profileForSession(sessionId)
        val profile = WorkoutWearingStore(context).frozenBodyProfile(sessionId, fallback).getOrThrow()
        (WorkoutEnergyStore(context).estimate(evidence, profile).opt("active_kcal") as? Number)?.toInt()
    }.getOrNull() ?: cardio.takeIf { it.isNotEmpty() }?.sumOf { it.kcal })?.takeIf { it > 0 }
    val recordedHeart = cardio.filter { it.averageBpm != null && it.elapsedMs > 0 }
    val recordedAverage = if (recordedHeart.isEmpty()) null else
        (recordedHeart.sumOf { it.averageBpm!! * it.elapsedMs.toDouble() } / recordedHeart.sumOf { it.elapsedMs }).toInt()
    val avgHeart = (single?.averageBpm ?: heart.average?.toInt() ?: recordedAverage)?.toString() ?: "—"
    val vitals = buildList {
        if (avgHeart != "—") add("${context.getString(R.string.result_avg_hr)} $avgHeart bpm")
        heart.maximum?.let { add("${context.getString(R.string.result_max_hr)} $it bpm") }
        kcal?.let { add(context.getString(R.string.result_approx_kcal, it)) }
    }.joinToString(" · ")
    val wearing = WorkoutWearingStore(context)
    val catalog = WorkoutData.catalog.associateBy { it.id }
    val progress = muscleProgress(current, records, catalog,
        frozenWeightOf = { wearing.frozenBodyProfile(it, null).getOrNull()?.weightKg })
    val muscleLines = progress.filter { it.hasGrowth() }.map { it.summaryLine(context) }
    val progressionSettings = ProgressionSettingsStore(context).load().getOrDefault(ProgressionSettings())
    // A day the user keeps out of the routine changes no next target.
    val nextGoals = if (progressionSettings.enabled && CarryOverStore(context).carries(sessionId)) {
        val currentDay = evidence.epochDay ?: date.toLocalDate().toEpochDay()
        val currentLogs = ProgressionPlanStore(context).logs(current, currentDay, analyses)
        val earlierHistory = store.historyForRecords().all.filter {
            it.sessionId != current.sessionId && (it.startedAtMs == 0L || it.startedAtMs < current.startedAtMs)
        }
        resultNextGoals(context, current, currentLogs, earlierHistory, progressionSettings, catalog, locale, pounds, poundExercises,
            RoutineLibraryStore(context).load().getOrNull()?.routines?.firstOrNull { it.id == current.routineId })
    } else emptyList()
    return ResultPresentation(single?.title(context) ?: DisplayLabels.title(context, evidence.title), LocaleFormat.formatFullDateTime(date, locale),
        date.format(DateTimeFormatter.ofPattern("MM.dd EEE", locale)).uppercase(locale),
        if (onlyCardio) cardioMinutes(cardio.sumOf { it.elapsedMs }).toInt() else evidence.minutes,
        if (onlyCardio) "" else finishedVolume(current).totalKg.let { volumeText(volumeUnit.fromKg(it ?: 0.0), it != null, locale) }, exercises,
        vitals, hits.size,
        avgHeart, heart.maximum?.toString() ?: "—", kcal?.toString() ?: "—", heart.points.map { it.receivedAtMs to it.bpm }, muscleLines,
        shortDate = LocaleFormat.formatShortDateTime(date, locale),
        muscleLevels = muscleLevels(current, catalog),
        records = recordItems,
        sessionDelta = sessionDelta,
        nextGoals = nextGoals,
        volumeUnit = volumeUnit.label)
}
