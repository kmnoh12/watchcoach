package dev.kyungmin.watchcoach.core

/** First always means the watch-wearing arm, not necessarily the left arm. */
enum class UnilateralStage { WATCH_SIDE_WORKING, AWAITING_OTHER_SIDE, OTHER_SIDE_WORKING, WATCH_SIDE_ONLY, BOTH_COMPLETE }
enum class UnilateralAction { START_OTHER_SIDE, FINISH_WATCH_SIDE_ONLY, COMPLETE_OTHER_SIDE }
/** ASK is retained for callers restoring the legacy explicit-choice flow. */
enum class UnilateralFirstSidePolicy { ASK, BOTH_SIDES, WATCH_SIDE_ONLY }

data class UnilateralProgress(
    val stage: UnilateralStage = UnilateralStage.WATCH_SIDE_WORKING,
    val watchReps: Int? = null,
    val watchRepSource: SetRepSource? = null,
    val otherReps: Int? = null,
    // Retained in the saved/wire schema for compatibility; matched opposite reps are not estimates.
    val otherRepSource: SetRepSource? = null,
    val firstSideDurationMs: Long? = null,
    val otherStartedAtMs: Long? = null,
    val pausedAtOtherStartMs: Long = 0,

) {
    init {
        require(firstSideDurationMs == null || firstSideDurationMs >= 0)
        require(otherStartedAtMs == null || otherStartedAtMs >= 0)
        require(pausedAtOtherStartMs >= 0)
        require(watchReps == null || watchReps in 0..9_999)
        require(otherReps == null || otherReps in 0..9_999)
        require((watchReps == null) == (watchRepSource == null))
        require((stage == UnilateralStage.WATCH_SIDE_WORKING) == (watchReps == null))
        require((stage == UnilateralStage.BOTH_COMPLETE) == (otherReps != null))
    }
    fun withWatchReps(reps: Int, source: SetRepSource): UnilateralProgress = copy(
        watchReps = reps, watchRepSource = source,
        // Follow the matched count, but preserve a separately corrected opposite count.
        otherReps = if (stage == UnilateralStage.BOTH_COMPLETE && otherReps == watchReps) reps else otherReps,
    )
    fun confirmOther(reps: Int): UnilateralProgress {
        require(stage == UnilateralStage.BOTH_COMPLETE && reps in 0..9_999)
        return copy(otherReps = reps, otherRepSource = SetRepSource.MANUAL)
    }
    /** The set recorded in one go from typed counts. A side without a count, or with 0, was not done and gets none. */
    fun recorded(first: Int, source: SetRepSource, other: Int?): UnilateralProgress {
        val both = other != null && other > 0
        return copy(stage = if (both) UnilateralStage.BOTH_COMPLETE else UnilateralStage.WATCH_SIDE_ONLY,
            watchReps = first, watchRepSource = source, otherReps = other.takeIf { both },
            otherRepSource = SetRepSource.MANUAL.takeIf { both }, otherStartedAtMs = null)
    }
    val holdsRest: Boolean get() = stage in setOf(UnilateralStage.AWAITING_OTHER_SIDE, UnilateralStage.OTHER_SIDE_WORKING)
    fun encode(): String = listOf(stage.name, watchReps?.toString().orEmpty(), watchRepSource?.name.orEmpty(), otherReps?.toString().orEmpty(), otherRepSource?.name.orEmpty(), firstSideDurationMs?.toString().orEmpty(), otherStartedAtMs?.toString().orEmpty(), pausedAtOtherStartMs.toString()).joinToString(",")
    companion object {
        fun decode(value: String): UnilateralProgress? {
            if (value.isEmpty()) return null
            val fields = value.split(',')
            require(fields.size == 4 || fields.size == 8)
            val stage = UnilateralStage.valueOf(fields[0])
            return UnilateralProgress(stage, fields[1].takeIf { it.isNotEmpty() }?.toInt(),
                fields[2].takeIf { it.isNotEmpty() }?.let(SetRepSource::valueOf), fields[3].takeIf { it.isNotEmpty() }?.toInt(),
                fields.getOrNull(4)?.takeIf { it.isNotEmpty() }?.let(SetRepSource::valueOf)
                    ?.takeUnless { it == SetRepSource.ESTIMATED }
                    ?: if (stage == UnilateralStage.BOTH_COMPLETE) SetRepSource.MANUAL else null,
                fields.getOrNull(5)?.toLongOrNull(), fields.getOrNull(6)?.toLongOrNull(), fields.getOrNull(7)?.toLongOrNull() ?: 0)
        }
    }
}

/** Only explicit one-arm variants opt in. Bilateral rows/machines must not be inferred from wrist silence. */
object UnilateralExercises {
    val ids: Set<String> = setOf("kickback_cable", "one_arm_lat_pull_down", "one_arm_dumbbell_row", "one_arm_cable_lateral",
        "one_arm_cable_row", "single_arm_dumbbell_bench_press", "single_arm_dumbbell_shoulder_press",
        "single_arm_cable_pushdown", "concentration_curl",
        "single_arm_cable_external_rotation",
        "single_arm_cable_reverse_fly",
        "single_arm_machine_seated_row",
        "single_arm_cable_seated_row",
        "single_arm_high_row_machine",
        "single_arm_plate_loaded_row",
        "single_arm_machine_lat_pulldown", // Historical unspecified machine; never migrate it to pin/plate automatically.
        "single_arm_machine_pulldown_pin",
        "single_arm_machine_pulldown_plate",
        "single_arm_reverse_pec_deck",
        "single_arm_cable_overhead_extension",
        "single_arm_cable_curl",
        "single_arm_dumbbell_preacher_curl",
        "single_arm_incline_bench_curl",
        "single_arm_dumbbell_curl",
        "single_arm_hammer_curl",
        "single_arm_bayesian_curl",
        "single_arm_dumbbell_kickback",
        "single_arm_chest_supported_dumbbell_row",
        "single_arm_machine_lateral_raise",
        "single_arm_dumbbell_lateral_raise",
        "single_arm_cable_front_raise",
        "single_arm_landmine_press",
        "cable_kickback_glute", "cable_glute_kickback", "machine_glute_kickback", // One leg kicks at a time; the other side follows after the watch side.
        "standing_leg_curl", // The lever is single-leg by design: the other leg stands on the step, so the other side follows after the watch side.
        "meadows_row", // Always one arm at a time (landmine bar sleeve), so the other side follows after the watch side.
    )
    fun initial(exerciseId: String, completed: Boolean = false): UnilateralProgress? =
        if (!completed && ExerciseMotionCatalog.normalizeExerciseId(exerciseId) in ids) UnilateralProgress() else null

    /** Movements of the legs. A one-side exercise the wrist cannot count at all (MANUAL) is leg work too: the arm only holds on. */
    private val legRecipes = setOf(MeasurementRecipe.MANUAL, MeasurementRecipe.SQUAT, MeasurementRecipe.LOADED_LUNGE,
        MeasurementRecipe.LOADED_HINGE, MeasurementRecipe.HIP_EXTENSION)

    /** True when the exercise works one leg at a time rather than one arm. */
    fun isLegExercise(exerciseId: String): Boolean =
        ExerciseMeasurementContracts.resolve(exerciseId).recipe in legRecipes

    /** What the side after the watch side is called on the phone and the watch, from the exercise's movement. */
    fun otherSideName(exerciseId: String): String =
        if (isLegExercise(exerciseId)) "반대쪽 다리" else "반대손"
}

object UnilateralSetReducer {
    /** Persisted active-time clock: pauses and process recreation do not restart it. */
    fun autoComplete(snapshot: WorkoutSnapshot, nowMs: Long): WorkoutSnapshot? {
        if (snapshot.paused || snapshot.phase != WorkoutPhase.WORKING) return null
        val set = WorkoutSessionReducer.nextPendingSet(snapshot) ?: return null
        if (set.exerciseId !in UnilateralExercises.ids) return null
        val progress = set.unilateral ?: return null
        if (progress.stage != UnilateralStage.OTHER_SIDE_WORKING) return null
        val duration = progress.firstSideDurationMs ?: return null
        val start = progress.otherStartedAtMs ?: return null
        val elapsed = nowMs - start - (snapshot.totalPausedMs - progress.pausedAtOtherStartMs).coerceAtLeast(0)
        if (elapsed < duration + 15_000L + set.setTimerAdjustmentMs) return null
        val result = apply(snapshot, snapshot.sessionId, set.setId, set.attemptId,
            UnilateralAction.COMPLETE_OTHER_SIDE, nowMs, progress.watchReps)
        if (result !is SetCompletionResult.Applied) return null
        return result.snapshot
    }

    /** Completion uses the configured matching count unless explicitly edited; it is never sensor evidence. */
    fun apply(snapshot: WorkoutSnapshot, sessionId: String, setId: String, attemptId: String,
              action: UnilateralAction, nowMs: Long, otherReps: Int? = null): SetCompletionResult {
        fun reject(reason: String) = SetCompletionResult.Rejected(snapshot, reason)
        if (snapshot.sessionId != sessionId) return reject("unknown_session")
        if (nowMs < 0 || otherReps != null && otherReps !in 0..9_999) return reject("invalid_unilateral_fields")
        val set = snapshot.plannedSets.singleOrNull { it.setId == setId && it.attemptId == attemptId && setId.isNotBlank() }
            ?: return reject("unmatched_set_identity")
        val progress = set.unilateral ?: return reject("not_unilateral")
        if (set.completed) return SetCompletionResult.Duplicate(snapshot)
        // The set to do, not the cursor: that can stand on a finished exercise the user is looking at.
        if (snapshot.paused || snapshot.phase != WorkoutPhase.WORKING || WorkoutSessionReducer.nextPendingSet(snapshot) !== set) return reject("inactive_unilateral_set")
        if (action == UnilateralAction.START_OTHER_SIDE && progress.stage == UnilateralStage.OTHER_SIDE_WORKING)
            return SetCompletionResult.Duplicate(snapshot)
        val stage = when (action) {
            UnilateralAction.START_OTHER_SIDE -> UnilateralStage.OTHER_SIDE_WORKING
            UnilateralAction.FINISH_WATCH_SIDE_ONLY -> UnilateralStage.WATCH_SIDE_ONLY
            UnilateralAction.COMPLETE_OTHER_SIDE -> UnilateralStage.BOTH_COMPLETE
        }
        val expected = if (action == UnilateralAction.COMPLETE_OTHER_SIDE) UnilateralStage.OTHER_SIDE_WORKING else UnilateralStage.AWAITING_OTHER_SIDE
        val skipOther = action == UnilateralAction.FINISH_WATCH_SIDE_ONLY && progress.stage == UnilateralStage.OTHER_SIDE_WORKING
        if (progress.stage != expected && !skipOther || action != UnilateralAction.COMPLETE_OTHER_SIDE && otherReps != null)
            return reject("invalid_unilateral_transition")
        // Timer and button completion share the user's same-count policy. Explicit corrections still win.
        val updated = progress.copy(stage = stage, otherReps = if (stage == UnilateralStage.BOTH_COMPLETE) otherReps ?: progress.watchReps else null,
            otherRepSource = if (stage == UnilateralStage.BOTH_COMPLETE) SetRepSource.MANUAL else null,
            otherStartedAtMs = if (stage == UnilateralStage.OTHER_SIDE_WORKING) nowMs else null,
            pausedAtOtherStartMs = snapshot.totalPausedMs)
        val candidate = snapshot.copy(plannedSets = snapshot.plannedSets.map { if (it === set) it.copy(unilateral = updated) else it })
        if (action == UnilateralAction.START_OTHER_SIDE) return SetCompletionResult.Applied(candidate)
        return WorkoutSessionReducer.completeSet(candidate, SetCompletionEvent(sessionId, set.exerciseId, set.setIndex,
            requireNotNull(progress.watchReps), Math.addExact(nowMs, Math.multiplyExact(Supersets.restSeconds(snapshot, set).toLong(), 1_000L)), 0,
            requireNotNull(progress.watchRepSource), setId, attemptId,
            // Without a measurement the arm carries its target only as a placeholder; the set itself stays without a count.
            repsKnown = progress.watchRepSource != SetRepSource.ESTIMATED))
    }
}
