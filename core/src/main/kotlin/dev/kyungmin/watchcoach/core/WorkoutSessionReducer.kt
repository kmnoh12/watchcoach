package dev.kyungmin.watchcoach.core

data class SetCompletionEvent(
    val sessionId: String,
    val exerciseId: String,
    val setIndex: Int,
    val reps: Int,
    val restEndAtMs: Long,
    val sequence: Long,
    val repSource: SetRepSource = SetRepSource.MANUAL,
    val setId: String = "",
    val attemptId: String = "",
    val firstSideDurationMs: Long? = null,
    val completedAtMs: Long? = null,
    /** False when nobody counted the set: [reps] is then only a placeholder and the set completes without a count. */
    val repsKnown: Boolean = true,
) {
    val completionKey: String = if (setId.isBlank()) "$sessionId:$exerciseId:$setIndex" else "$sessionId:$setId:$attemptId"
}

sealed interface SetCompletionResult {
    val snapshot: WorkoutSnapshot

    data class Applied(override val snapshot: WorkoutSnapshot) : SetCompletionResult
    data class Duplicate(override val snapshot: WorkoutSnapshot) : SetCompletionResult
    data class Rejected(
        override val snapshot: WorkoutSnapshot,
        val reason: String,
    ) : SetCompletionResult
}

object WorkoutSessionReducer {
    fun nextPendingSet(snapshot: WorkoutSnapshot): PlannedSetSnapshot? = Supersets.nextSet(snapshot)

    fun advanceAfterRest(snapshot: WorkoutSnapshot, nowMs: Long, skip: Boolean = false): WorkoutSnapshot? {
        // A rest that was paused can still be skipped; skipping also ends the pause.
        val pausedRest = snapshot.paused && snapshot.pausedRestRemainingMs > 0
        if (snapshot.paused && !(skip && pausedRest) || snapshot.phase != WorkoutPhase.RESTING && !pausedRest ||
            (!skip && nowMs < snapshot.restEndAtMs)) return null
        val pending = nextPendingSet(snapshot)
        val finishedIndex = (snapshot.plannedSets.maxOfOrNull { it.exerciseIndex } ?: snapshot.exerciseIndex) + 1
        return snapshot.copy(exerciseIndex = pending?.exerciseIndex ?: finishedIndex, setIndex = pending?.setIndex ?: 0,
            phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, pausedSinceMs = 0)
    }

    fun completeSet(
        snapshot: WorkoutSnapshot,
        event: SetCompletionEvent,
        firstSidePolicy: UnilateralFirstSidePolicy = UnilateralFirstSidePolicy.ASK,
    ): SetCompletionResult {
        if (event.sessionId != snapshot.sessionId) {
            return SetCompletionResult.Rejected(snapshot, "unknown_session")
        }
        if (event.exerciseId.isBlank() || event.setIndex < 0 || event.reps < 0) {
            return SetCompletionResult.Rejected(snapshot, "invalid_completion_fields")
        }
        if (event.restEndAtMs < 0L || event.sequence < 0L) {
            return SetCompletionResult.Rejected(snapshot, "invalid_completion_timing")
        }
        val completedSet = SetIdentity.resolve(snapshot, event.exerciseId, event.setIndex, event.setId, event.attemptId)
            ?: return SetCompletionResult.Rejected(snapshot, when {
                event.setId.isNotBlank() || event.attemptId.isNotBlank() || snapshot.plannedSets.any { it.exerciseId == event.exerciseId && it.setIndex == event.setIndex && it.identityRequired } -> "unmatched_set_identity"
                snapshot.plannedSets.none { it.exerciseId == event.exerciseId } -> "wrong_exercise"
                else -> "invalid_set_index"
            })
        if (SetClock.isHold(completedSet) && event.repSource != SetRepSource.MANUAL) return SetCompletionResult.Rejected(snapshot, "hold_requires_manual_completion")
        val completionKey = SetIdentity.completionKey(snapshot.sessionId, completedSet)
        if (completedSet.completed) return SetCompletionResult.Duplicate(snapshot)
        if (snapshot.lastCompletedSetKey == completionKey) return SetCompletionResult.Duplicate(snapshot)
        if (event.sequence > 0L && event.sequence <= snapshot.lastSequence) return SetCompletionResult.Rejected(snapshot, "stale_sequence")
        // Commands advertise nextPendingSet, which can differ from a saturated cursor after
        // appending to a completed exercise. Accept exactly that attempt, never an arbitrary future set.
        val scheduled = nextPendingSet(snapshot)
        if (completedSet.exerciseIndex != scheduled?.exerciseIndex) return SetCompletionResult.Rejected(snapshot, "wrong_exercise")
        if (completedSet.setIndex != scheduled.setIndex) return SetCompletionResult.Rejected(snapshot, "out_of_order_set")
        val unilateral = completedSet.unilateral
        if (unilateral?.holdsRest == true) return SetCompletionResult.Duplicate(snapshot)
        if (unilateral?.stage == UnilateralStage.WATCH_SIDE_WORKING) {
            if (event.reps > 9_999) return SetCompletionResult.Rejected(snapshot, "invalid_unilateral_reps")
            if (firstSidePolicy == UnilateralFirstSidePolicy.WATCH_SIDE_ONLY) {
                return completeSet(snapshot.copy(plannedSets = snapshot.plannedSets.map {
                    if (it === completedSet) it.copy(unilateral = UnilateralProgress(
                        UnilateralStage.WATCH_SIDE_ONLY, event.reps, event.repSource)) else it
                }), event)
            }
            return SetCompletionResult.Applied(snapshot.copy(
                exerciseIndex = completedSet.exerciseIndex,
                setIndex = completedSet.setIndex,
                plannedSets = snapshot.plannedSets.map { if (it === completedSet) it.copy(
                    unilateral = UnilateralProgress(if (firstSidePolicy == UnilateralFirstSidePolicy.BOTH_SIDES)
                        UnilateralStage.OTHER_SIDE_WORKING else UnilateralStage.AWAITING_OTHER_SIDE, event.reps, event.repSource,
                        firstSideDurationMs = event.firstSideDurationMs,
                        otherStartedAtMs = if (firstSidePolicy == UnilateralFirstSidePolicy.BOTH_SIDES) event.completedAtMs else null,
                        pausedAtOtherStartMs = snapshot.totalPausedMs + if (snapshot.paused) ((event.completedAtMs ?: snapshot.pausedSinceMs) - snapshot.pausedSinceMs).coerceAtLeast(0) else 0)) else it },
                restEndAtMs = 0, pausedRestRemainingMs = 0,
                lastSequence = maxOf(snapshot.lastSequence, event.sequence)))
        }
        val matchingSets = snapshot.plannedSets.filter { it.exerciseIndex == completedSet.exerciseIndex }
        val completionAtMs = event.completedAtMs ?: (event.restEndAtMs - Supersets.restSeconds(snapshot, completedSet) * 1000L)
        val completionActiveMs = if (completionAtMs >= snapshot.startedAtMs && completionAtMs >= 0L)
            WorkoutElapsed.activeMsAt(snapshot, completionAtMs) else -1L
        val updatedSets = snapshot.plannedSets.map { set ->
            if (set === completedSet) {
                set.copy(
                    performedReps = if (set.cardioSettings != null) null else if (SetClock.isHold(set)) 0 else event.reps.takeIf { event.repsKnown },
                    repSource = if (set.cardioSettings != null) null else if (SetClock.isHold(set)) SetRepSource.MANUAL else event.repSource.takeIf { event.repsKnown },
                    // A check in the same second the set clock started (it started the workout, or cut the countdown
                    // short), or a hold finished before its clock started, records the target rather than 0 / empty.
                    durationSeconds = if (set.cardioSettings != null) {
                        if (set.workingStartedAtMs > 0) (SetClock.elapsed(snapshot, set, completionAtMs) / 1000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                        else set.durationSeconds ?: 0
                    } else if (SetClock.isHold(set)) {
                        (if (set.workingStartedAtMs > 0) (SetClock.elapsed(snapshot, set, completionAtMs) / 1000).toInt() else 0)
                            .takeIf { it > 0 } ?: set.durationSeconds ?: set.targetDurationSeconds
                    } else set.durationSeconds,
                    completed = true,
                    completedDurationMs = if (set.workingStartedAtMs > 0) SetClock.elapsed(snapshot, set,
                        completionAtMs) else set.completedDurationMs,
                    completedActiveMs = completionActiveMs,
                )
            } else {
                set
            }
        }
        val maxSetIndex = matchingSets.maxOf { it.setIndex }
        val updatedReps = snapshot.performedReps.toMutableMap().apply {
            if (completedSet.cardioSettings == null) this[event.exerciseId] = (this[event.exerciseId] ?: 0) + if (SetClock.isHold(completedSet) || !event.repsKnown) 0 else event.reps
        }
        return SetCompletionResult.Applied(
            snapshot.copy(
                exerciseIndex = completedSet.exerciseIndex,
                setIndex = (completedSet.setIndex + 1).coerceAtMost(maxSetIndex),
                plannedSets = updatedSets,
                performedReps = updatedReps,
                phase = WorkoutPhase.RESTING,
                restEndAtMs = event.restEndAtMs,
                pausedRestRemainingMs = 0L,
                paused = false,
                lastSequence = maxOf(snapshot.lastSequence, event.sequence),
                lastCompletedSetKey = completionKey,
            ),
        )
    }

    /** Finishing with save keeps current cardio and suspended attempts with at least a minute of exercise. */
    fun completeCardioForSave(snapshot: WorkoutSnapshot, nowMs: Long): WorkoutSnapshot {
        val ended = endRunningCardio(snapshot, nowMs)
        val sets = ended.plannedSets.map { set ->
            val elapsed = set.completedDurationMs
            if (set.completed || set.cardioSettings == null || set.workingStartedAtMs <= 0L ||
                elapsed == null || elapsed < 60_000L) return@map set
            // The clock offset includes the pauses and time spent on other exercises before resuming.
            val activeAtSwitch = set.workingStartedAtMs - snapshot.startedAtMs - set.workingPausedAtStartMs + elapsed
            set.copy(
                completed = true,
                durationSeconds = (elapsed / 1_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                completedActiveMs = activeAtSwitch.coerceAtLeast(0L),
            )
        }
        return if (sets == ended.plannedSets) ended else ended.copy(plannedSets = sets)
    }

    private fun endRunningCardio(snapshot: WorkoutSnapshot, nowMs: Long): WorkoutSnapshot {
        val set = nextPendingSet(snapshot)?.takeIf { it.cardioSettings != null && it.completedDurationMs == null }
            ?: return snapshot
        if ((SetClock.holdElapsedMs(snapshot, nowMs) ?: 0L) < 1_000L) return snapshot
        val event = SetCompletionEvent(snapshot.sessionId, set.exerciseId, set.setIndex, 0, 0, 0, setId = set.setId,
            attemptId = set.attemptId, completedAtMs = nowMs)
        val ended = (completeSet(snapshot, event) as? SetCompletionResult.Applied)?.snapshot ?: return snapshot
        return ended.copy(pausedSinceMs = 0, totalPausedMs = snapshot.totalPausedMs + WorkoutElapsed.excludedPauseMs(snapshot, nowMs))
    }

    /** Confirmed native analysis replaces a watch estimate, never an explicit manual entry. */
    fun confirmReps(snapshot: WorkoutSnapshot, exerciseId: String, setIndex: Int, reps: Int?, setId: String = "", attemptId: String = ""): WorkoutSnapshot {
        if (reps == null || reps !in 0..9_999) return snapshot
        if (CardioMachine.fromId(exerciseId) != null) return snapshot
        val set = SetIdentity.resolve(snapshot, exerciseId, setIndex, setId, attemptId)?.takeIf { it.completed || it.unilateral?.holdsRest == true }
            ?: return snapshot
        if (set.repSource == SetRepSource.ESTIMATED || set.repSource == SetRepSource.MANUAL || set.unilateral?.watchRepSource == SetRepSource.MANUAL) return snapshot
        return withMeasuredReps(snapshot, set, reps, SetRepSource.PHONE_ANALYSIS)
    }

    /** A late watch completion fills a set the phone finished without a count. A count that is already known stays. */
    fun fillUnknownReps(snapshot: WorkoutSnapshot, event: SetCompletionEvent): WorkoutSnapshot {
        if (event.sessionId != snapshot.sessionId || event.reps !in 1..9_999) return snapshot
        val set = SetIdentity.resolve(snapshot, event.exerciseId, event.setIndex, event.setId, event.attemptId) ?: return snapshot
        val unknown = if (set.completed) set.performedReps == null && !SetClock.isHold(set)
            else set.unilateral?.holdsRest == true && set.unilateral.watchRepSource == SetRepSource.ESTIMATED
        return if (unknown) withMeasuredReps(snapshot, set, event.reps, event.repSource) else snapshot
    }

    private fun withMeasuredReps(snapshot: WorkoutSnapshot, set: PlannedSetSnapshot, reps: Int, source: SetRepSource): WorkoutSnapshot {
        val updated = snapshot.plannedSets.map {
            if (it === set) it.copy(performedReps = if (it.completed) reps else null, repSource = if (it.completed) source else null,
                unilateral = it.unilateral?.withWatchReps(reps, source)) else it
        }
        return snapshot.copy(plannedSets = updated, performedReps = updated.filter { it.completed && it.cardioSettings == null }
            .groupBy { it.exerciseId }.mapValues { (_, sets) -> sets.sumOf { it.performedReps ?: 0 } })
    }

}
