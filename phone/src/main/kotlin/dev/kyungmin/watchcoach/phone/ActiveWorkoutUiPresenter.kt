package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.util.Log
import dev.kyungmin.watchcoach.core.AssistedExercise
import dev.kyungmin.watchcoach.core.BodyLoad
import dev.kyungmin.watchcoach.core.ExerciseHistory
import dev.kyungmin.watchcoach.core.ExerciseKind
import dev.kyungmin.watchcoach.core.ExerciseLog
import dev.kyungmin.watchcoach.core.ExerciseMeasurementContracts
import dev.kyungmin.watchcoach.core.ExerciseTaxonomy
import dev.kyungmin.watchcoach.core.ExerciseTrackingProfiles
import dev.kyungmin.watchcoach.core.HoldExercise
import dev.kyungmin.watchcoach.core.MeasurementRecipe
import dev.kyungmin.watchcoach.core.POUNDS_PER_KG
import dev.kyungmin.watchcoach.core.PersonalCalibrationProfileCodec
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.SetClock
import dev.kyungmin.watchcoach.core.SetIdentity
import dev.kyungmin.watchcoach.core.SetRepSource
import dev.kyungmin.watchcoach.core.TrackingMode
import dev.kyungmin.watchcoach.core.UnilateralStage
import dev.kyungmin.watchcoach.core.WeightUnit
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import dev.kyungmin.watchcoach.core.WorkoutVolume
import dev.kyungmin.watchcoach.core.cleanWeightText
import dev.kyungmin.watchcoach.core.needsPositionMatching
import dev.kyungmin.watchcoach.phone.ui.CalibrationUi
import dev.kyungmin.watchcoach.phone.ui.ExerciseRecordUi
import dev.kyungmin.watchcoach.phone.ui.ExerciseUi
import dev.kyungmin.watchcoach.phone.ui.HistoryUi
import dev.kyungmin.watchcoach.phone.ui.LibraryEntry
import dev.kyungmin.watchcoach.phone.ui.RecentLogUi
import dev.kyungmin.watchcoach.phone.ui.RecordBannerUi
import dev.kyungmin.watchcoach.phone.ui.RecordSetUi
import dev.kyungmin.watchcoach.phone.ui.SetUi
import dev.kyungmin.watchcoach.phone.ui.StatsUi
import dev.kyungmin.watchcoach.phone.ui.WorkoutUiModel
import dev.kyungmin.watchcoach.phone.ui.resultNumber
import java.time.LocalDate
import java.time.YearMonth

/**
 * Pure UI-model builder and status formatter for active workouts, stats,
 * exercise records, calibration catalog, and watch status lines.
 */
internal object ActiveWorkoutUiPresenter {
    private const val EVENT_TAG = "WatchCoachEvent"
    private const val WEAR_SYNC_PREFS = "wear-sync"

    fun effectiveRestSeconds(routineExercise: RoutineExercise, setIndex: Int): Int =
        routineExercise.sets.getOrNull(setIndex)?.restSeconds ?: routineExercise.restSeconds

    fun formatActiveWeight(context: Context, weightKg: Double?, usePounds: Boolean): String {
        if (weightKg == null) return "-"
        return LocaleFormat.localizeDecimalString(
            (if (usePounds) WeightUnit.LB else WeightUnit.KG).text(weightKg),
            LocaleFormat.activeLocale(context),
        )
    }

    fun historyUi(
        context: Context,
        item: RoutineExercise,
        workout: MainActivity.ActiveWorkout,
        last: ExerciseLog?,
    ): HistoryUi? {
        last ?: return null
        val performed = last.sets.filter { it.completed && it.repsEntered }
        if (performed.isEmpty()) return null
        val pounds = item.exercise.id in workout.poundExercises
        val volumeUnit = if (pounds) POUNDS_PER_KG else 1.0
        val lastSets = performed.take(4).joinToString(" · ") { set ->
            // This exercise's own unit (the rest of the card shows it), not "any exercise in pounds".
            val unit = if (pounds) "lb" else "kg"
            if (set.durationSeconds != null) {
                set.weightKg?.let { "${formatActiveWeight(context, it, pounds)}$unit × " }.orEmpty() +
                    HoldExercise.time(requireNotNull(set.durationSeconds))
            } else if (set.weightKg == null) {
                context.countText(R.plurals.count_reps, set.reps)
            } else {
                "${formatActiveWeight(context, set.weightKg, pounds)}×${set.reps}"
            }
        } + if (performed.size > 4) " …" else ""
        return HistoryUi(
            context.getString(R.string.workout_last_line, lastSets),
            WorkoutVolume.display(last.volume.totalKg ?: 0.0, volumeUnit),
            null,
            null,
            false,
        )
    }

    fun buildWorkoutModel(
        context: Context,
        workout: MainActivity.ActiveWorkout,
        isActive: Boolean,
        activeRestStartAtMs: Long,
        activeRestEndAtMs: Long,
        pausedRestRemainingMs: Long,
        carryHistory: ExerciseHistory,
        nextTarget: PlannedSetSnapshot?,
        supersetRest: Pair<Int, Boolean>?,
        recordBanner: RecordBannerUi?,
        clockSnapshot: WorkoutSnapshot? = if (isActive) SessionStore(context).loadActive().getOrNull()?.takeIf { it.sessionId == workout.sessionId } else null,
    ): WorkoutUiModel {
        fun usesPounds(exerciseId: String) = exerciseId in workout.poundExercises
        fun volumeUnit(exerciseId: String) = if (usesPounds(exerciseId)) POUNDS_PER_KG else 1.0

        val next = if (isActive) nextTarget else null
        val nextText = next?.takeIf { it.exerciseId.isNotEmpty() }?.let { target ->
            if (target.cardioSettings != null) {
                return@let (listOf(DisplayLabels.exerciseName(context, target.exerciseId, target.exerciseName)) +
                    target.cardioSettings!!.metrics(context, true).map { it.second }).joinToString(" · ")
            }
            val exercise = workout.routine.exercises.getOrNull(target.exerciseIndex)
            val setLabel = exercise?.sets?.workSetLabel(target.setIndex)?.let {
                if (it == "W") context.getString(R.string.set_type_warmup)
                else context.getString(R.string.set_number_label, it)
            }.orEmpty()
            val pounds = usesPounds(target.exerciseId)
            val weight = target.weightKg?.let {
                "${formatActiveWeight(context, it, pounds)}${if (pounds) "lb" else "kg"} × "
            }.orEmpty()
            context.getString(
                R.string.workout_next_line,
                DisplayLabels.exerciseName(context, target.exerciseId, target.exerciseName),
                setLabel,
                weight,
                if (target.exerciseKind == ExerciseKind.HOLD) HoldExercise.time(target.targetDurationSeconds ?: 30)
                else context.countText(R.plurals.count_reps, target.targetReps),
            )
        }
        val activeSupersetRest = if (isActive) supersetRest else null
        val restingSet = if (isActive && (activeRestEndAtMs > 0L || pausedRestRemainingMs > 0L)) {
            workout.routine.exercises.flatMapIndexed { exerciseIndex, exercise ->
                exercise.sets.mapIndexedNotNull { setIndex, set ->
                    val key = "${workout.sessionId}:${SetIdentity.key(exercise.exercise.id, setIndex, set.setId, set.attemptId)}"
                    if (set.completed && key == workout.lastCompletedSetKey) exerciseIndex to setIndex else null
                }
            }.singleOrNull()
        } else null
        val clockNow = System.currentTimeMillis()
        // Use the persisted clock, even when the in-memory plan has unsaved edits.
        val clockRemaining = clockSnapshot?.let { SetClock.remainingMs(it, clockNow, ManualAutoFinishSetting.isEnabled(context)) }
        return WorkoutUiModel(
            routineName = workout.routine.name,
            isPreview = !isActive,
            paused = workout.paused,
            startedAtMs = workout.startedAtMs,
            totalPausedMs = workout.totalPausedMs,
            pausedSinceMs = workout.pausedSinceMs,
            exerciseIndex = workout.restingPageIndex ?: workout.exerciseIndex,
            setClockEndAtMs = clockRemaining?.takeIf { clockSnapshot?.paused == false }?.plus(clockNow),
            pausedSetClockMs = clockRemaining?.takeIf { clockSnapshot?.paused == true },
            holdElapsedMs = clockSnapshot?.let { SetClock.holdElapsedMs(it, clockNow) },
            holdReadAtMs = clockNow,
            restStartAtMs = activeRestStartAtMs,
            restEndAtMs = activeRestEndAtMs,
            pausedRestRemainingMs = pausedRestRemainingMs,
            nextSetText = nextText,
            supersetRestSeconds = activeSupersetRest?.first,
            supersetMove = activeSupersetRest?.second == true,
            preparing = isActive && workout.lastCompletedSetKey == null &&
                (activeRestEndAtMs > 0L || pausedRestRemainingMs > 0L),
            recordBanner = recordBanner,
            restingSet = restingSet,
            nextSet = if (restingSet != null) next?.takeIf { it.exerciseId.isNotEmpty() }?.let { it.exerciseIndex to it.setIndex } else null,
            nextSetShort = next?.takeIf { restingSet != null && it.exerciseId.isNotEmpty() }?.let { target ->
                // Another exercise (a superset) is named in full; the same one needs only the set and its numbers.
                if (target.exerciseIndex != restingSet?.first) nextText else {
                    val exercise = workout.routine.exercises[target.exerciseIndex]
                    val pounds = usesPounds(target.exerciseId)
                    val label = exercise.sets.workSetLabel(target.setIndex).let {
                        if (it == "W") context.getString(R.string.set_type_warmup)
                        else context.getString(R.string.set_number_label, it)
                    }
                    val value = if (target.exerciseKind == ExerciseKind.HOLD) HoldExercise.time(target.targetDurationSeconds ?: 30) else "${target.targetReps}"
                    val weight = target.weightKg?.let { "${formatActiveWeight(context, it, pounds)}${if (pounds) "lb" else "kg"} × " }.orEmpty()
                    context.getString(R.string.rest_next_short, label, weight + value)
                }
            },
            exercises = workout.routine.exercises.mapIndexed { exerciseIndex, routineExercise ->
                val currentSet = if (exerciseIndex == workout.exerciseIndex) workout.setIndex
                else routineExercise.groupedOpenSet() ?: workout.setIndexByExercise[ActiveWorkoutSnapshotMapper.workoutExerciseKey(routineExercise)]
                    ?: routineExercise.sets.indexOfFirst { !it.completed }.coerceAtLeast(0)
                val last = carryHistory.lastDone(routineExercise.exercise.id, workout.routine.id, exerciseIndex, routineExercise.exercise.equipment,
                    workout.routine.otherSlots(exerciseIndex))
                // A temporary drop or an inserted set can shift the work order. Match the same
                // saved positions as progression when the work order changed and IDs survived.
                val previousByType = last?.sets.orEmpty().groupBy { it.isWarmup }
                val previousWork = previousByType[false].orEmpty()
                val workByPosition = previousWork.filter { it.positionKey.isNotEmpty() }.associateBy { it.positionKey }
                val positions = routineExercise.sets.filterNot { it.setType == SetType.WARMUP }.map { it.positionKey() }
                val assisted = AssistedExercise.matches(routineExercise.exercise.id, routineExercise.exercise.name)
                val matchPositions = previousWork.needsPositionMatching(positions, assisted) && positions.any { it in workByPosition }
                val previousInOrder = previousByType.mapValues { it.value.iterator() }
                val exercisePounds = usesPounds(routineExercise.exercise.id)
                ExerciseUi(
                    id = routineExercise.exercise.id,
                    name = DisplayLabels.exerciseName(context, routineExercise.exercise),
                    muscles = DisplayLabels.muscleLine(context, routineExercise.exercise.muscles),
                    cardio = routineExercise.sets.firstOrNull()?.cardioSettings,
                    attemptId = routineExercise.sets.getOrNull(currentSet)?.attemptId.orEmpty(),
                    weighted = routineExercise.exercise.cardioMachine == null && routineExercise.exercise.equipment != "맨몸",
                    restSeconds = routineExercise.restSeconds,
                    superset = routineExercise.sets.lastOrNull()?.superset != null,
                    hold = routineExercise.exercise.kind == ExerciseKind.HOLD,
                    manual = routineExercise.exercise.cardioMachine == null && routineExercise.exercise.kind != ExerciseKind.HOLD &&
                        ExerciseTrackingProfiles.resolve(routineExercise.exercise.id, routineExercise.exercise.name).mode == TrackingMode.MANUAL_REQUIRED,
                    usePounds = exercisePounds,
                    viewerLoadKg = routineExercise.sets.getOrNull(currentSet)?.weightKg,
                    targetReps = routineExercise.sets.sumOf { if (routineExercise.exercise.kind == ExerciseKind.HOLD) it.targetDurationSeconds ?: 30 else it.targetReps },
                    performedReps = routineExercise.sets.filter { it.completed }.sumOf { if (routineExercise.exercise.kind == ExerciseKind.HOLD) it.durationSeconds ?: 0 else it.performedReps ?: 0 },
                    completedWorkSets = routineExercise.sets.completedWorkSetCount(),
                    workSetCount = routineExercise.sets.workSetCount(),
                    currentSetIndex = currentSet,
                    volumeDone = if (routineExercise.exercise.kind == ExerciseKind.HOLD || assisted) 0 else WorkoutVolume.display(
                        routineExercise.sets.filter { it.completed && it.setType != SetType.ASSISTED }.sumOf { (it.weightKg ?: 0.0) * (it.performedReps ?: 0) },
                        volumeUnit(routineExercise.exercise.id),
                    ),
                    volumeTarget = if (routineExercise.exercise.kind == ExerciseKind.HOLD || assisted) 0 else WorkoutVolume.display(
                        routineExercise.sets.filter { it.setType != SetType.ASSISTED }.sumOf { (it.weightKg ?: 0.0) * it.targetReps },
                        volumeUnit(routineExercise.exercise.id),
                    ),
                    history = historyUi(context, routineExercise, workout, last),
                    sets = routineExercise.sets.mapIndexed { setIndex, set ->
                        SetUi(
                            uid = System.identityHashCode(set),
                            label = routineExercise.sets.workSetLabel(setIndex),
                            weightText = formatActiveWeight(context, set.weightKg, exercisePounds),
                            hold = routineExercise.exercise.kind == ExerciseKind.HOLD,
                            reps = if (routineExercise.exercise.cardioMachine != null) {
                                if (set.completed) set.durationSeconds else null
                            } else if (routineExercise.exercise.kind == ExerciseKind.HOLD) {
                                if (set.completed) set.durationSeconds else set.targetDurationSeconds ?: 30
                            } else if (set.completed) set.performedReps else set.targetReps,
                            completed = set.completed,
                            estimated = set.repSource == SetRepSource.ESTIMATED,
                            halfDone = !set.completed && set.unilateral?.holdsRest == true,
                            otherSideWorking = !set.completed && set.unilateral?.stage == UnilateralStage.OTHER_SIDE_WORKING,
                            warmup = set.setType == SetType.WARMUP,
                            grip = set.gripType,
                            restSeconds = effectiveRestSeconds(routineExercise, setIndex),
                            customRest = set.restSeconds != null,
                            insight = (workout.analyses[SetIdentity.key(routineExercise.exercise.id, setIndex, set.setId, set.attemptId)]
                                ?: if (!set.identityRequired) workout.analyses["${routineExercise.exercise.id}:$setIndex"] else null)
                                ?.let { CoreLocalizedLabels.setInsight(context, it.tempoConsistency, it.lateDrift) },
                            previous = (if (matchPositions && set.setType != SetType.WARMUP) {
                                workByPosition[set.positionKey()]
                            } else {
                                previousInOrder[set.setType == SetType.WARMUP]?.takeIf { it.hasNext() }?.next()
                            })
                                ?.takeIf { it.durationSeconds != null || it.repsEntered }?.let { prev ->
                                val weight = prev.weightKg
                                if (prev.durationSeconds != null) {
                                    weight?.let { "${formatActiveWeight(context, it, exercisePounds)}${if (exercisePounds) "lb" else "kg"} × " }.orEmpty() +
                                        HoldExercise.time(requireNotNull(prev.durationSeconds))
                                } else if (weight == null) {
                                    context.countText(R.plurals.count_reps, prev.reps)
                                } else {
                                    "${formatActiveWeight(context, weight, exercisePounds)}×${prev.reps}"
                                }
                            },
                        )
                    },
                )
            },
        )
    }

    fun buildStatsUi(
        context: Context,
        workoutLogStore: WorkoutLogStore,
        fallbackHistory: () -> ExerciseHistory,
        figure: () -> Exercise3DView,
    ): StatsUi {
        val today = LocalDate.now()
        val month = YearMonth.from(today)
        val logs = workoutLogStore.load()
        val catalog = WorkoutData.catalog
        return StatsUi(
            monthLabel = LocaleFormat.formatMonthShort(month.monthValue, LocaleFormat.activeLocale(context)),
            workouts = logs,
            // Whole owned history: the fast cache keeps 20 sessions per routine slot, so 90-day/all-time volume came out
            // short and an evicted best let a lower lift show as a new record.
            history = runCatching { FinishedWorkoutStore(context).historyForRecords().all }.getOrElse {
                Log.w(EVENT_TAG, "stats history fell back to the cache", it)
                fallbackHistory().all
            },
            bodies = catalog.associate { it.id to it.bodyCategory },
            weights = catalog.associate { it.id to BodyLoad.partWeights(it.bodyCategory, it.pattern, it.id) },
            names = catalog.associate { it.id to DisplayLabels.exerciseName(context, it) },
            figure = { figure() },
        )
    }

    fun buildExerciseRecordUi(
        context: Context,
        routine: WorkoutRoutine,
        index: Int,
        active: MainActivity.ActiveWorkout?,
        fallbackHistory: () -> ExerciseHistory,
    ): ExerciseRecordUi? {
        val routineExercise = routine.exercises.getOrNull(index) ?: return null
        // Same whole history as the exercise info card; the cache drops old bests and still holds skipped "0회" days.
        val history = runCatching { FinishedWorkoutStore(context).historyForRecords() }.getOrElse { fallbackHistory() }
        val unit = if (active?.poundExercises?.contains(routineExercise.exercise.id)
                ?: WorkoutUnitStore(context).defaultUnitIsPounds()) WeightUnit.LB else WeightUnit.KG
        val locale = LocaleFormat.activeLocale(context)
        fun weightText(kg: Double) = LocaleFormat.localizeDecimalString(unit.text(kg), locale) + unit.label
        return ExerciseRecordUi(
            name = DisplayLabels.exerciseName(context, routineExercise.exercise),
            hold = routineExercise.exercise.kind == ExerciseKind.HOLD,
            muscles = DisplayLabels.muscleLine(context, routineExercise.exercise.muscles),
            targetTotal = routineExercise.sets.sumOf {
                if (routineExercise.exercise.kind == ExerciseKind.HOLD) it.targetDurationSeconds ?: 30 else it.targetReps
            },
            performed = if (routineExercise.exercise.kind == ExerciseKind.HOLD) {
                routineExercise.sets.sumOf { it.durationSeconds ?: 0 }
            } else {
                active?.performedRepsByExercise?.get(routineExercise.exercise.id) ?: 0
            },
            sets = routineExercise.sets.mapIndexed { setIndex, set ->
                RecordSetUi(
                    setIndex,
                    if (routineExercise.exercise.kind == ExerciseKind.HOLD) set.durationSeconds ?: set.targetDurationSeconds ?: 30 else set.targetReps,
                    active != null && setIndex < active.completedSets && active.routine === routine && active.exerciseIndex > index,
                )
            },
            restSeconds = routineExercise.restSeconds,
            recent = history.recent(routineExercise.exercise.id, 4).map { log ->
                RecentLogUi(
                    date = LocaleFormat.formatMonthDay(LocalDate.ofEpochDay(log.epochDay), locale),
                    lines = log.sets.mapIndexed { i, set ->
                        val weight = set.weightKg
                        "${i + 1}  ${weight?.let { weightText(it) + " × " }.orEmpty()}${set.durationSeconds?.let(HoldExercise::time) ?: context.countText(R.plurals.count_reps, set.reps)}"
                    }.take(5).joinToString("\n"),
                )
            },
            best = buildList {
                history.heaviestSet(routineExercise.exercise.id)?.let { (_, set) ->
                    add(
                        context.getString(R.string.exercise_best_weight) to
                            context.getString(R.string.result_weight_reps, weightText(set.weightKg!!), set.reps.toString()),
                    )
                }
                history.bestVolume(routineExercise.exercise.id)?.let {
                    add(context.getString(R.string.exercise_best_volume) to "${resultNumber(kotlin.math.round(unit.fromKg(it.volumeKg)))}${unit.label}")
                }
            },
        )
    }

    fun calibrationExercises(): List<ExerciseDefinition> = WorkoutData.catalog.filter { it.cardioMachine == null }

    fun hasPersonalProfile(context: Context, exerciseId: String): Boolean =
        context.getSharedPreferences(WEAR_SYNC_PREFS, Context.MODE_PRIVATE)
            .getString("personalProfile:$exerciseId", null)
            ?.let { runCatching { PersonalCalibrationProfileCodec.decode(it) }.getOrNull() } != null

    fun buildCalibrationUi(context: Context, selectable: List<ExerciseDefinition>): CalibrationUi {
        val calibrationPrefs = context.getSharedPreferences(WEAR_SYNC_PREFS, Context.MODE_PRIVATE)
        fun hasProfile(id: String) = hasPersonalProfile(context, id)
        fun canCapture(exercise: ExerciseDefinition) =
            ExerciseTrackingProfiles.resolve(exercise.id, exercise.name).mode != TrackingMode.MANUAL_REQUIRED ||
                ExerciseMeasurementContracts.resolve(exercise.id).recipe == MeasurementRecipe.SQUAT
        return CalibrationUi(
            catalog = selectable.map { exercise ->
                val (order, title) = ExerciseTaxonomy.section(exercise.bodyCategory, exercise.pattern)
                LibraryEntry(exercise, order, title, ExerciseTaxonomy.bodyRank(exercise.bodyCategory))
            },
            instructions = lab("워치와 폰 셀카 카메라로 내 동작을 함께 기록합니다.\n", "The watch and the phone's selfie camera record your movement together.\n") +
                lab("확인·검증한 기록으로 반복 시간과 손목 신호의 크기·방향 기준을 맞춥니다. 적용 범위는 측정 방식마다 다릅니다.\n", "Reviewed data sets your personal rep-time and wrist-signal size/direction references. How they apply depends on the measurement method.\n") +
                lab("워치 착용 위치 교정이나 자세 평가는 하지 않습니다.", "It doesn't correct watch placement or judge form."),
            selectableIds = selectable.filter(::canCapture).map { it.id }.toSet(),
            statuses = selectable.associate { exercise ->
                val status = when {
                    !canCapture(exercise) -> lab("수동 기록만", "Manual only")
                    hasProfile(exercise.id) -> lab("보정 저장됨 · 길게 눌러 삭제", "Calibration saved · hold to delete")
                    ExerciseMeasurementContracts.resolve(exercise.id).recipe == MeasurementRecipe.SQUAT -> lab("전신 촬영", "Full-body video")
                    else -> when (calibrationPrefs.getString("calibration:${exercise.id}:status", null)) {
                        "CALIBRATION_FAILED" -> lab("보정 실패 · 다시 촬영", "Calibration failed · record again")
                        "RAW_SAVED" -> lab("원본 저장됨 · 보정 처리 중", "Raw saved · processing")
                        else -> lab("촬영하여 보정", "Record to calibrate")
                    }
                }
                exercise.id to if (!canCapture(exercise) && hasProfile(exercise.id)) lab("$status · 보정 저장됨", "$status · calibrated") else status
            },
        )
    }

    fun formatCalibrationLivePhase(phase: String, reps: Int): String? = when (phase) {
        "BASELINE" -> lab("기준 자세 유지 중…", "Hold the start pose…")
        "CONTROLLED_REPS" -> lab("자연스러운 왕복 $reps/5회", "Natural reps $reps/5")
        "CALIBRATION_RESULT" -> lab("원본을 폰으로 전송 중…", "Sending raw data to phone…")
        else -> null
    }

    fun formatWatchStateText(context: Context, fields: List<String>): String {
        val reps = fields[4].toIntOrNull()
        val bpm = fields[5].toIntOrNull() ?: 0
        val heart = if (bpm in 20..240) context.getString(R.string.live_hr_bpm, bpm) else context.getString(R.string.live_hr_waiting)
        val active = fields[6].toBooleanStrictOrNull() == true
        return if (active && reps != null) {
            context.countText(R.plurals.workout_watch_count, reps, reps, heart)
        } else {
            context.getString(R.string.workout_watch_heart, heart)
        }
    }
}
