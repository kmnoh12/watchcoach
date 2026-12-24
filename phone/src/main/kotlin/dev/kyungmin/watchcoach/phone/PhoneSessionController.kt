package dev.kyungmin.watchcoach.phone

import android.util.Log
import dev.kyungmin.watchcoach.core.*

/** Plan changes use immutable candidates; a rejected save cannot leak a partial UI edit. */
sealed interface PhonePlanEdit {
    data class AddSet(val exerciseIndex: Int) : PhonePlanEdit
    data class DuplicateSet(val exerciseIndex: Int, val setIndex: Int) : PhonePlanEdit
    data class RemoveSet(val exerciseIndex: Int, val setIndex: Int) : PhonePlanEdit
    /**
     * [wasNext]: it was the set to do when it was removed. [wasWorking]: and it was already being done, not rested for.
     * [partners]: the sets of its superset then; a group left with one exercise is taken apart, and undo links it again.
     */
    data class RestoreSet(val set: PlannedSetSnapshot, val wasNext: Boolean = false, val wasWorking: Boolean = false,
        val partners: Set<String> = emptySet()) : PhonePlanEdit
    data class SetRest(val exerciseIndex: Int, val setIndex: Int, val seconds: Int?) : PhonePlanEdit
    data class ExerciseRest(val exerciseIndex: Int, val seconds: Int) : PhonePlanEdit
}

data class PhonePlanEditResult(val snapshot: WorkoutSnapshot, val syncFailure: Throwable?)

/** Session transitions depend on persisted state, never on whether a screen is open. */
class PhoneSessionController(private val store: SessionStore, private val send: (String, String) -> Unit) {
    /** Rebase explicit edits by identity; an older screen must never replace a newer result. */
    fun editPlan(buildSnapshot: () -> WorkoutSnapshot, edit: PhonePlanEdit): Result<PhonePlanEditResult> = runCatching {
        val before = buildSnapshot()
        val latest = requireNotNull(store.loadActive().getOrThrow()) { "Session no longer active" }
        require(latest.sessionId == before.sessionId) { "Session changed" }
        val candidate = reducePlan(latest, rebaseEdit(before, latest, edit))
        val saved = store.savePlan(candidate).getOrThrow()
        // Persistence has succeeded. A transport error must not roll the UI back to an unsaved plan.
        val syncFailure = runCatching { syncSnapshot(saved) }.exceptionOrNull()
        if (syncFailure != null) Log.e("WatchCoachEvent", "saved plan watch sync failed", syncFailure)
        PhonePlanEditResult(saved, syncFailure)
    }.onFailure { Log.e("WatchCoachEvent", "plan edit rejected; previous state retained", it) }

    private fun rebaseEdit(before: WorkoutSnapshot, latest: WorkoutSnapshot, edit: PhonePlanEdit): PhonePlanEdit {
        if (before == latest) return edit
        fun currentSet(exerciseIndex: Int, setIndex: Int): PlannedSetSnapshot {
            val original = before.plannedSets.single { it.exerciseIndex == exerciseIndex && it.setIndex == setIndex }
            require(original.setId.isNotBlank()) { "Edit needs a stable set identity" }
            return latest.plannedSets.single { it.setId == original.setId && it.exerciseId == original.exerciseId }
        }
        fun currentExercise(index: Int): Int {
            val originals = before.plannedSets.filter { it.exerciseIndex == index }
            require(originals.isNotEmpty() && originals.all { it.setId.isNotBlank() })
            val survivors = latest.plannedSets.filter { saved -> originals.any { it.setId == saved.setId && it.exerciseId == saved.exerciseId } }
            return survivors.map { it.exerciseIndex }.distinct().single()
        }
        return when (edit) {
            is PhonePlanEdit.AddSet -> edit.copy(exerciseIndex = currentExercise(edit.exerciseIndex))
            is PhonePlanEdit.ExerciseRest -> edit.copy(exerciseIndex = currentExercise(edit.exerciseIndex))
            is PhonePlanEdit.DuplicateSet -> currentSet(edit.exerciseIndex, edit.setIndex).let { edit.copy(exerciseIndex = it.exerciseIndex, setIndex = it.setIndex) }
            is PhonePlanEdit.RemoveSet -> currentSet(edit.exerciseIndex, edit.setIndex).let { edit.copy(exerciseIndex = it.exerciseIndex, setIndex = it.setIndex) }
            is PhonePlanEdit.SetRest -> currentSet(edit.exerciseIndex, edit.setIndex).let { edit.copy(exerciseIndex = it.exerciseIndex, setIndex = it.setIndex) }
            is PhonePlanEdit.RestoreSet -> {
                val index = currentExercise(edit.set.exerciseIndex)
                // Undo has a positional insertion point: do not guess after another layout edit.
                require(before.plannedSets.filter { it.exerciseIndex == edit.set.exerciseIndex }.map { it.setId } ==
                    latest.plannedSets.filter { it.exerciseIndex == index }.map { it.setId }) { "Undo layout changed" }
                edit.copy(set = edit.set.copy(exerciseIndex = index))
            }
        }
    }

    private fun reducePlan(before: WorkoutSnapshot, edit: PhonePlanEdit): WorkoutSnapshot {
        val sets = before.plannedSets.toMutableList()
        fun exercise(index: Int) = sets.filter { it.exerciseIndex == index }.also { require(it.isNotEmpty()) }
        var cursor = before.setIndex
        when (edit) {
            is PhonePlanEdit.AddSet -> {
                val source = exercise(edit.exerciseIndex).last()
                val added = source.copy(setIndex = source.setIndex + 1, completed = false, durationSeconds = null,
                    performedReps = null, repSource = null, workingStartedAtMs = 0, workingPausedAtStartMs = 0, completedDurationMs = null, setTimerLimitMs = null, setTimerAdjustmentMs = 0, unilateral = UnilateralExercises.initial(source.exerciseId), setType = "NORMAL", rpe = null,
                    setId = java.util.UUID.randomUUID().toString(), attemptId = java.util.UUID.randomUUID().toString(), identityRequired = true)
                sets.add(sets.indexOf(source) + 1, added)
            }
            is PhonePlanEdit.DuplicateSet -> {
                val source = exercise(edit.exerciseIndex).single { it.setIndex == edit.setIndex }
                val insertion = source.setIndex + 1
                val copy = source.copy(setIndex = insertion,
                    targetReps = if (source.completed && source.exerciseKind != ExerciseKind.HOLD) source.performedReps ?: source.targetReps else source.targetReps,
                    targetDurationSeconds = if (source.completed && source.exerciseKind == ExerciseKind.HOLD) source.durationSeconds ?: source.targetDurationSeconds else source.targetDurationSeconds,
                    completed = false, durationSeconds = null, performedReps = null,
                    repSource = null, rpe = null, workingStartedAtMs = 0, workingPausedAtStartMs = 0, completedDurationMs = null, setTimerLimitMs = null, setTimerAdjustmentMs = 0, unilateral = UnilateralExercises.initial(source.exerciseId),
                    setId = java.util.UUID.randomUUID().toString(), attemptId = java.util.UUID.randomUUID().toString(), identityRequired = true)
                sets.add(sets.indexOf(source) + 1, copy)
                // Rest may schedule the copy next; a measuring/paused working set keeps its identity.
                val resting = before.restEndAtMs > 0L || before.pausedRestRemainingMs > 0L
                if (before.exerciseIndex == edit.exerciseIndex &&
                    (cursor > insertion || cursor == insertion && !resting)) cursor++
            }
            is PhonePlanEdit.RemoveSet -> {
                val group = exercise(edit.exerciseIndex)
                require(group.size > 1) { "Cannot remove the last set" }
                val removed = group.single { it.setIndex == edit.setIndex }
                sets.remove(removed)
                // An exercise that joined its superset midway may lose its only linked set. If the group fell apart then, the
                // open sets of the exercises before it would never be offered again, so its finished sets hold the link.
                if (removed.superset != null && group.none { it !== removed && it.superset != null } &&
                    sets.any { !it.completed && it.superset == removed.superset && it.exerciseIndex < removed.exerciseIndex })
                    group.last { it !== removed }.let { sets[sets.indexOf(it)] = it.copy(superset = removed.superset) }
                if (before.exerciseIndex == edit.exerciseIndex) cursor = when {
                    cursor > edit.setIndex -> cursor - 1
                    cursor == edit.setIndex -> cursor.coerceAtMost(group.size - 2)
                    else -> cursor
                }
            }
            is PhonePlanEdit.RestoreSet -> {
                val group = exercise(edit.set.exerciseIndex)
                require(group.all { it.exerciseId == edit.set.exerciseId }) { "Exercise changed since removal" }
                require(sets.none { it.setId == edit.set.setId }) { "Set already restored" }
                val index = edit.set.setIndex.coerceIn(0, group.size)
                val insertAt = if (index == group.size) sets.indexOf(group.last()) + 1 else sets.indexOf(group[index])
                // The chain may have been tapped since: a set with an open one beside it belongs where that one is now.
                val beside = group.lastOrNull { !it.completed && (edit.set.superset == null || it.setId in edit.partners) }
                val restored = if (beside == null) edit.set
                    else edit.set.copy(superset = beside.superset.takeIf { !edit.set.completed || it == edit.set.superset })
                sets.add(insertAt, if (edit.wasNext && edit.wasWorking) restored.interrupted() else restored)
                // Rounds come back to an open linked set, so during a rest the cursor must not end up behind it.
                val ahead = restored.superset != null && !restored.completed && (before.restEndAtMs > 0L || before.pausedRestRemainingMs > 0L)
                if (before.exerciseIndex == edit.set.exerciseIndex && (cursor > index || cursor == index && !ahead)) cursor++
                if (beside == null && edit.set.superset != null) sets.replaceAll {
                    if (it.superset == null && it.setId in edit.partners) it.copy(superset = edit.set.superset) else it
                }
            }
            is PhonePlanEdit.SetRest -> {
                require(edit.seconds == null || edit.seconds >= 0)
                val target = exercise(edit.exerciseIndex).single { it.setIndex == edit.setIndex }
                sets[sets.indexOf(target)] = target.copy(restOverrideSeconds = edit.seconds,
                    restSeconds = edit.seconds ?: target.exerciseRestSeconds)
            }
            is PhonePlanEdit.ExerciseRest -> {
                require(edit.seconds >= 0)
                exercise(edit.exerciseIndex).forEach { target ->
                    sets[sets.indexOf(target)] = target.copy(exerciseRestSeconds = edit.seconds,
                        restSeconds = target.restOverrideSeconds ?: edit.seconds)
                }
            }
        }
        val layoutChanged = edit is PhonePlanEdit.AddSet || edit is PhonePlanEdit.DuplicateSet || edit is PhonePlanEdit.RemoveSet || edit is PhonePlanEdit.RestoreSet
        val indices = mutableMapOf<Int, Int>()
        val normalized = sets.map { set ->
            val index = indices.getOrDefault(set.exerciseIndex, 0)
            indices[set.exerciseIndex] = index + 1
            set.copy(setIndex = index, identityRequired = set.identityRequired || layoutChanged)
        }
        val result = before.copy(plannedSets = normalized, setIndex = cursor,
            performedReps = normalized.groupBy { it.exerciseId }.mapValues { (_, group) ->
                group.filter { it.completed }.sumOf { it.performedReps ?: 0 }
            }).withRepairedSupersets()
        return if (edit is PhonePlanEdit.RestoreSet && edit.wasNext) result.goingBackTo(edit.set.setId, before) else result
    }

    /** The set taken back is the one to do again; an ungrouped workout goes forward and would only come back to it at the end. */
    private fun WorkoutSnapshot.goingBackTo(setId: String, before: WorkoutSnapshot): WorkoutSnapshot {
        val restored = plannedSets.single { it.setId == setId }
        // Meanwhile an earlier set may have been opened again; going back past it would leave that one behind.
        val now = WorkoutSessionReducer.nextPendingSet(this)
        if (now != null && (now.superset == null || now.superset != restored.superset) &&
            compareValuesBy(now, restored, { it.exerciseIndex }, { it.setIndex }) < 0) return this
        val back = if (WorkoutSessionReducer.nextPendingSet(this)?.setId == setId) this
            else copy(exerciseIndex = restored.exerciseIndex, setIndex = restored.setIndex)
        val meanwhile = WorkoutSessionReducer.nextPendingSet(before) ?: return back
        if (before.phase == WorkoutPhase.RESTING || before.pausedRestRemainingMs > 0L) return back
        return back.copy(plannedSets = back.plannedSets.map {
            if (it.setId == meanwhile.setId && it.attemptId == meanwhile.attemptId) it.interrupted(keepClock = false) else it
        })
    }

    /** A set left while being done starts over as a new attempt. Without the watch counting, its own clock can go on. */
    private fun PlannedSetSnapshot.interrupted(keepClock: Boolean = true): PlannedSetSnapshot =
        if (completed || unilateral?.holdsRest == true || keepClock && SetClock.isManual(this)) this
        else copy(attemptId = java.util.UUID.randomUUID().toString(), identityRequired = true, workingStartedAtMs = 0,
            workingPausedAtStartMs = 0, setTimerLimitMs = null, setTimerAdjustmentMs = 0)

    fun receiveManual(payload: String, nowMs: Long): Result<ManualSetApplication> = runCatching {
        val command = ManualSetCommand.fromEnvelope(WireCodec.decode(payload))
        val applied = store.applyManualSet(command, nowMs, duringRest = true).getOrThrow().let { result ->
            if (result.ack.status != ManualSetStatus.NO_SESSION || !store.isSessionClosed(command.sessionId) ||
                !store.addToFinished(SetCompletionEvent(command.sessionId, command.exerciseId, command.setIndex, command.performedReps, 0, 0,
                    SetRepSource.MANUAL, command.setId, command.attemptId, completedAtMs = nowMs), null)) result
            else result.copy(ack = result.ack.copy(status = ManualSetStatus.APPLIED, currentRevision = 1, currentReps = command.performedReps))
        }
        send(WearSync.PATH_MANUAL_ACK, applied.ack.encode(android.os.SystemClock.elapsedRealtime(), nowMs))
        if (applied.ack.status == ManualSetStatus.APPLIED && !applied.restStarted &&
            applied.snapshot?.plannedSets?.any { it.unilateral?.holdsRest == true } == true) resync().getOrThrow()
        if (applied.restStarted) {
            val snapshot = requireNotNull(applied.snapshot)
            val set = SetIdentity.resolve(snapshot, command.exerciseId, command.setIndex, command.setId, command.attemptId)!!
            if (snapshot.paused) resync().getOrThrow()
            else send(WearSync.PATH_COMMAND, command(snapshot, "REST", Supersets.restSeconds(snapshot, set)))
        }
        applied
    }

    fun receiveCompletion(payload: String, nowMs: Long): Result<SetCompletionResult?> = runCatching {
        val fields = WearSync.parse(payload)
        require(fields.size >= 12 && fields[0] == "2" && fields[9] == "SET_COMPLETE") { "Invalid set completion payload" }
        val completionId = fields.getOrNull(16)?.takeIf { it.matches(Regex("[A-Za-z0-9-]{1,80}")) }
        val event = SetCompletionEvent(fields[1], fields[2], fields[4].toInt(), fields[5].toInt(), 0,
            if (completionId == null) fields[11].toLong() else 0L, setId = fields.getOrNull(17).orEmpty(), attemptId = fields.getOrNull(18).orEmpty(),
            firstSideDurationMs = fields.getOrNull(19)?.toLongOrNull()?.takeIf { it in 0..86_400_000L }, completedAtMs = nowMs)
        if (completionId != null && (store.hasCompletionReceipt(event.sessionId, completionId) || store.isSessionClosed(event.sessionId))) {
            if (store.isSessionClosed(event.sessionId)) store.addToFinished(event.copy(repSource = SetRepSource.WATCH), fields[11].toLongOrNull())
            send(WearSync.PATH_SET_ACK, WearSync.setAck(event.sessionId, event.exerciseId, event.setIndex, completionId, event.setId, event.attemptId))
            return@runCatching null
        }
        val active = store.loadActive().getOrThrow()
        if (completionId != null && (active == null || active.sessionId != event.sessionId)) {
            // A count for a session this phone does not have cannot be stored here; answering stops the watch resending it,
            // and any workout the phone does have stays as it is.
            send(WearSync.PATH_SET_ACK, WearSync.setAck(event.sessionId, event.exerciseId, event.setIndex, completionId, event.setId, event.attemptId))
            return@runCatching null
        }
        Log.i("WatchCoachEvent", WatchCoachEventTrace.format(WatchCoachEventMarker.SET_COMPLETE_RECEIVED, event.sessionId, event.exerciseId, event.setIndex))
        val result = store.completeWatchSet(event, nowMs, completionId).getOrThrow()
        if (result is SetCompletionResult.Applied) {
            Log.i("WatchCoachEvent", WatchCoachEventTrace.format(WatchCoachEventMarker.SNAPSHOT_SAVED, event.sessionId, event.exerciseId, event.setIndex))
            val completed = SetIdentity.resolve(result.snapshot, event.exerciseId, event.setIndex, event.setId, event.attemptId)!!
            if (result.snapshot.paused || result.snapshot.phase != WorkoutPhase.RESTING) resync().getOrThrow()
            else send(WearSync.PATH_COMMAND, command(result.snapshot, "REST", Supersets.restSeconds(result.snapshot, completed)))
            Log.i("WatchCoachEvent", WatchCoachEventTrace.format(WatchCoachEventMarker.REST_COMMAND_SENT, event.sessionId, event.exerciseId, event.setIndex,
                detail = if (result.snapshot.paused) "command=SYNC_PAUSED" else if (result.snapshot.phase != WorkoutPhase.RESTING) "command=SYNC_UNILATERAL" else "command=REST"))
        } else if (result is SetCompletionResult.Rejected) {
            Log.w("WatchCoachEvent", WatchCoachEventTrace.format(WatchCoachEventMarker.EVENT_FAILED, event.sessionId, event.exerciseId, event.setIndex, detail = "set_rejected:${result.reason}"))
        }
        if (completionId != null && !(result is SetCompletionResult.Rejected && result.reason == "unknown_session")) {
            if (result is SetCompletionResult.Rejected) check(store.rememberCompletionReceipt(event.sessionId, completionId))

            send(WearSync.PATH_SET_ACK, WearSync.setAck(event.sessionId, event.exerciseId, event.setIndex, completionId, event.setId, event.attemptId))
            if (result is SetCompletionResult.Rejected) resync().getOrThrow()
        }
        result
    }

    /**
     * What the watch did while this phone was out of reach, in one piece: the sets are stored in order, then the watch hears
     * where the workout stands now. After the finish they go into the record like any other late count.
     */
    fun receiveAway(payload: String, nowMs: Long): Result<WorkoutSnapshot?> = runCatching {
        val report = AwayReport.decode(payload)
        fun answer(here: Boolean) = send(WearSync.PATH_AWAY_ACK, AwayAck(report.sessionId, report.seq, here).encode())
        if (store.isSessionClosed(report.sessionId)) {
            report.entries.forEachIndexed { index, done ->
                if (done !is AwayEntry.Done) return@forEachIndexed
                val typed = report.entries.drop(index + 1).filterIsInstance<AwayEntry.Edit>()
                    .lastOrNull { it.previous && it.setId == done.setId && it.reps != null }?.reps
                val source = if (typed != null) SetRepSource.MANUAL else done.source ?: SetRepSource.WATCH
                val added = store.addToFinished(SetCompletionEvent(report.sessionId, done.exerciseId, done.setIndex, typed ?: done.reps ?: 0, 0, 0,
                    source, done.setId, done.attemptId, completedAtMs = done.atMs), done.atMs.takeIf { source != SetRepSource.MANUAL })
                if (!added) Log.w("WatchCoachEvent", "set done away not added to the finished workout set=${done.setId}")
            }
            answer(true)
            return@runCatching null
        }
        val applied = store.applyAway(report, nowMs).getOrThrow()
        answer(applied?.second ?: true) // A workout this phone does not have: answered, so the watch stops resending it.
        if (applied != null) resync().getOrThrow()
        applied?.first
    }

    /** UI calls this with the visible set identity. No views, timers or automatic side transitions here. */
    fun unilateralAction(sessionId: String, setId: String, attemptId: String, action: UnilateralAction,
                         nowMs: Long, otherReps: Int? = null, commandId: String = java.util.UUID.randomUUID().toString()): Result<WatchWorkoutApplication> = runCatching {
        val command = WatchWorkoutControl(commandId, WatchWorkoutAction.valueOf(action.name), sessionId, setId, attemptId,
            reps = otherReps ?: -1)
        val applied = store.applyWatchControl(command, nowMs).getOrThrow()
        if (applied.snapshot != null) syncSnapshot(applied.snapshot)
        applied
    }

    fun resync(restSkipped: Boolean = false): Result<Unit> = runCatching {
        val snapshot = store.loadActive().getOrThrow() ?: return@runCatching
        syncSnapshot(snapshot, restSkipped = restSkipped)
    }

    private fun syncSnapshot(snapshot: WorkoutSnapshot, restSkipped: Boolean = false) {
        val target = WorkoutSessionReducer.nextPendingSet(snapshot)
        if (target == null && snapshot.phase == WorkoutPhase.WORKING) {
            send(WearSync.PATH_COMMAND, WearSync.complete(snapshot, mayGoOn = true))
            return
        }
        val restSeconds = snapshot.plannedSets.firstOrNull {
            SetIdentity.completionKey(snapshot.sessionId, it) == snapshot.lastCompletedSetKey
        }?.let { Supersets.restSeconds(snapshot, it) }
            ?: StartCountdown.SECONDS.takeIf { StartCountdown.isRunning(snapshot) } ?: target?.restSeconds ?: 90
        val fields = WearSync.parse(command(snapshot, "SYNC",
            if (snapshot.phase == WorkoutPhase.RESTING || snapshot.pausedRestRemainingMs > 0) restSeconds else target?.let { Supersets.restSeconds(snapshot, it) } ?: 90)).toMutableList()
        while (fields.size < 13) fields.add("")
        fields[10] = "0"
        fields[11] = snapshot.phase.name
        fields[12] = snapshot.pausedRestRemainingMs.toString()
        val payload = fields.joinToString("|").let { if (restSkipped) WearSync.withRestSkipped(it) else it }
        send(WearSync.PATH_COMMAND, payload)
    }

    fun adjustRest(sessionId: String, seconds: Int, nowMs: Long, toSeconds: Int? = null): Result<WorkoutSnapshot?> = runCatching {
        store.adjustRestDuration(sessionId, seconds, nowMs, toSeconds).getOrThrow()?.also(::syncSnapshot)
    }

    fun setPaused(sessionId: String, paused: Boolean, nowMs: Long): Result<WorkoutSnapshot?> = runCatching {
        store.setPaused(sessionId, paused, nowMs).getOrThrow()?.also { snapshot ->
            val target = WorkoutSessionReducer.nextPendingSet(snapshot)
            if (!snapshot.paused && snapshot.phase == WorkoutPhase.WORKING && target?.unilateral?.holdsRest != true)
                send(WearSync.PATH_COMMAND, command(snapshot, "SET"))
            else syncSnapshot(snapshot)
        }
    }

    fun advanceRest(nowMs: Long, skip: Boolean = false, expectedSessionId: String? = null): Result<WorkoutSnapshot?> = runCatching {
        val auto = if (skip) null else store.advanceOtherSide(nowMs).getOrThrow()
        if (auto != null) {
            send(WearSync.PATH_COMMAND, command(auto, "REST",
                Supersets.restingSet(auto)?.takeIf { it.superset != null }?.let { Supersets.restSeconds(auto, it) }))
            return@runCatching auto
        }
        val next = store.advanceAfterRest(nowMs, skip, expectedSessionId).getOrThrow() ?: return@runCatching null
        val payload = command(next, "SET").let { if (skip) WearSync.withRestSkipped(it) else it }
        send(WearSync.PATH_COMMAND, payload)
        next
    }

    companion object {
        fun command(snapshot: WorkoutSnapshot, type: String, restSeconds: Int? = null): String =
            WearSync.workoutCommand(snapshot, type, restSeconds, System.currentTimeMillis())
    }
}
