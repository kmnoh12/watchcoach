package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.os.SystemClock
import dev.kyungmin.watchcoach.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

data class ManualSetApplication(val ack: ManualSetAck, val snapshot: WorkoutSnapshot?, val restStarted: Boolean = false)
data class WatchWorkoutApplication(val ack: WatchWorkoutControlAck, val snapshot: WorkoutSnapshot?)

/** Atomic outcome of delivering a watch set completion under [WorkoutRuntimeLock.monitor]. */
internal sealed interface WatchCompletionOutcome {
    data object AlreadyHandled : WatchCompletionOutcome
    data object AddedToFinished : WatchCompletionOutcome
    data object UnknownSession : WatchCompletionOutcome
    data class Evaluated(val result: SetCompletionResult) : WatchCompletionOutcome
}

/** Atomic outcome of delivering a watch away report under [WorkoutRuntimeLock.monitor]. */
internal sealed interface AwayApplyOutcome {
    data object ClosedSession : AwayApplyOutcome
    data object UnknownSession : AwayApplyOutcome
    data class Applied(val snapshot: WorkoutSnapshot, val here: Boolean) : AwayApplyOutcome
}

/** Whether a watch cardio measurement was applied, permanently inapplicable (ACK to stop retries), or deferred. */
internal enum class CardioReceiveOutcome { SAVED, DISCARDED, RETRY }

/** [atMs] is when the last set's rest ran out; [pausedMs] is the pause total up to then. */
internal data class WorkoutEnd(val atMs: Long, val pausedMs: Long) {
    fun activeMs(startedAtMs: Long, nowMs: Long): Long = (minOf(nowMs, atMs) - startedAtMs - pausedMs).coerceAtLeast(0)
}

class SessionStore(private val context: Context, private val uptimeMs: () -> Long = android.os.SystemClock::elapsedRealtime) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val capturePrefs = context.getSharedPreferences("calibration-captures", Context.MODE_PRIVATE)

    private var observedRevision: Long? = null

    /** Prevent an old Activity from overwriting a completion committed by a service. */
    fun saveActive(snapshot: WorkoutSnapshot): Boolean = synchronized(lock) {
        if (capturePrefs.getString("active", null) != null || isSessionClosed(snapshot.sessionId)) return@synchronized false
        followClock() // A plan with times from before a clock change is then refused like any older revision.
        val revision = prefs.getLong(KEY_REVISION, 0)
        if (observedRevision != revision && (observedRevision != null || prefs.contains(KEY_ACTIVE_SNAPSHOT))) return@synchronized false
        commit(snapshot)
    }

    /** Return exactly the committed revision, including store-owned rest version fields. */
    fun savePlan(snapshot: WorkoutSnapshot): Result<WorkoutSnapshot> = synchronized(lock) {
        runCatching {
            check(saveActive(snapshot)) { "Plan save rejected (revision conflict or session unavailable)" }
            requireNotNull(read())
        }
    }

    fun loadActive(): Result<WorkoutSnapshot?> = synchronized(lock) { runCatching { read() } }

    /** Analysis matches set IDs in one saved snapshot, even while finishing holds the workout lock. */
    internal fun readActiveForAnalysis(sessionId: String): WorkoutSnapshot? =
        runCatching { readSavedActive()?.takeIf { it.sessionId == sessionId } }.getOrNull()

    /** The ring and deadline belong to the same committed revision, including after a cold start. */
    internal fun restoredRestRingMs(): Long = synchronized(lock) {
        if (observedRevision == prefs.getLong(KEY_REVISION, 0)) prefs.getLong(KEY_REST_RING_MS, 0) else 0L
    }

    /** Preview is a separate durable offer. It is never an active session or an elapsed-time origin. */
    fun prepareForWatch(snapshot: WorkoutSnapshot, nowMs: Long): Result<WatchWorkoutOffer> = synchronized(lock) {
        runCatching {
            require(nowMs >= 0 && capturePrefs.getString("active", null) == null && read() == null)
            require(snapshot.startedAtMs == 0L && snapshot.phase == WorkoutPhase.WORKING && !snapshot.paused &&
                snapshot.restEndAtMs == 0L && snapshot.performedReps.isEmpty() &&
                snapshot.plannedSets.all { !it.completed && it.performedReps == null && it.repSource == null && it.identityRequired })
            val target = requireNotNull(WorkoutSessionReducer.nextPendingSet(snapshot))
            val encoded = WorkoutSnapshotCodec.encode(snapshot)
            val offer = WatchWorkoutOffer(snapshot.sessionId, snapshot.routineName, target.exerciseName,
                target.setId, target.attemptId, SensorCaptureFormat.sha256(encoded.toByteArray()), Math.addExact(nowMs, 30 * 60_000L))
            check(prefs.edit().putString(KEY_PREPARED, JSONObject().put("snapshot", encoded).put("offer", offer.encode()).toString()).commit())
            offer
        }
    }

    fun preparedForWatch(nowMs: Long): Result<WatchWorkoutOffer?> = synchronized(lock) {
        runCatching {
            val json = prefs.getString(KEY_PREPARED, null)?.let(::JSONObject) ?: return@runCatching null
            val offer = WatchWorkoutOffer.decode(json.getString("offer"))
            require(SensorCaptureFormat.sha256(json.getString("snapshot").toByteArray()) == offer.planHash)
            offer.takeIf { nowMs >= 0 && nowMs <= it.expiresAtMs && read() == null && capturePrefs.getString("active", null) == null }
        }
    }

    /** Receipt and state transition are committed together; old NEXT retries cannot skip a later rest. */
    fun applyWatchControl(command: WatchWorkoutControl, nowMs: Long, ageMs: Long? = null): Result<WatchWorkoutApplication> = synchronized(lock) {
        runCatching {
            require(nowMs >= 0)
            val current = read()
            fun answer(status: WatchWorkoutControlStatus, snapshot: WorkoutSnapshot? = current) =
                WatchWorkoutApplication(WatchWorkoutControlAck(command.commandId, command.sessionId, command.setId, command.attemptId, status), snapshot)
            val receipts = JSONArray(prefs.getString(KEY_WATCH_CONTROLS, "[]")!!)
            for (index in 0 until receipts.length()) {
                val row = receipts.getJSONObject(index)
                if (row.getString("id") == command.commandId) {
                    if (row.getString("fingerprint") != controlFingerprint(command)) return@runCatching answer(WatchWorkoutControlStatus.REJECTED)
                    val ack = WatchWorkoutControlAck.decode(row.getString("ack"))
                    return@runCatching WatchWorkoutApplication(if (ack.status == WatchWorkoutControlStatus.APPLIED)
                        ack.copy(status = WatchWorkoutControlStatus.DUPLICATE) else ack, current)
                }
            }
            fun rejected(status: WatchWorkoutControlStatus): WatchWorkoutApplication {
                val result = answer(status)
                check(prefs.edit().putString(KEY_WATCH_CONTROLS, controlReceipts(command, result.ack)).commit())
                return result
            }
            if (capturePrefs.getString("active", null) != null) return@runCatching rejected(WatchWorkoutControlStatus.BUSY)
            var editOrder: String? = null
            val next = when (command.action) {
                WatchWorkoutAction.START_PREPARED -> {
                    if (current != null) return@runCatching rejected(WatchWorkoutControlStatus.BUSY)
                    val json = prefs.getString(KEY_PREPARED, null)?.let(::JSONObject)
                        ?: return@runCatching rejected(WatchWorkoutControlStatus.NO_PLAN)
                    val offer = preparedForWatch(nowMs).getOrThrow() ?: return@runCatching rejected(WatchWorkoutControlStatus.NO_PLAN)
                    if (command.sessionId != offer.sessionId || command.setId != offer.setId || command.attemptId != offer.attemptId ||
                        command.planHash != offer.planHash) return@runCatching rejected(WatchWorkoutControlStatus.STALE)
                    StartCountdown.begin(WorkoutSnapshotCodec.decode(json.getString("snapshot")).copy(startedAtMs = nowMs), nowMs)
                }
                WatchWorkoutAction.EDIT_SET -> {
                    if (current?.sessionId != command.sessionId) return@runCatching rejected(WatchWorkoutControlStatus.STALE)
                    // What was typed belongs to its set, not to the moment: the rest may have run out, the phone may have
                    // paused, and a set finished without a link delivers its count before the weight typed during it.
                    val named = current.plannedSets.singleOrNull { command.setId.isNotEmpty() && it.setId == command.setId && it.attemptId == command.attemptId }
                    val done = named?.takeIf { it.completed && command.which != "PREVIOUS" && command.weightKg != null }
                    val target = WorkoutSessionReducer.nextPendingSet(current)
                    val resting = current.phase == WorkoutPhase.RESTING || current.pausedRestRemainingMs > 0
                    if (done == null && (target?.setId.orEmpty() != command.setId || target?.attemptId.orEmpty() != command.attemptId ||
                            command.which == "CURRENT" && resting)) return@runCatching rejected(WatchWorkoutControlStatus.STALE)
                    // A newer watch names the set the edit was typed for, so another set checked on the phone meanwhile cannot take it.
                    val previous = if (command.which == "PREVIOUS" && command.editSetId != null)
                        current.plannedSets.singleOrNull { it.completed && it.setId == command.editSetId && it.attemptId == command.editAttemptId }
                    else current.plannedSets.singleOrNull {
                        SetIdentity.completionKey(current.sessionId, it) == current.lastCompletedSetKey && it.completed
                    }
                    // There is none in the countdown before the first set, or when it was deleted; the coming set can still be changed.
                    if (command.which == "PREVIOUS" && previous == null) return@runCatching rejected(WatchWorkoutControlStatus.STALE)
                    val edited = done ?: (if (command.which == "PREVIOUS") previous else target)
                        ?: return@runCatching rejected(WatchWorkoutControlStatus.REJECTED)
                    // Every tap on + or − is its own message; one that was lost arrives again after the later ones.
                    val cardio = command.cardioSettings
                    if (cardio != null || edited.cardioSettings != null) {
                        if (cardio == null || edited.cardioSettings?.machine != cardio.machine || edited.completed || current.paused)
                            return@runCatching rejected(WatchWorkoutControlStatus.REJECTED)
                        val order = editOrder(current.sessionId)
                        val key = "${edited.setId}:${edited.attemptId}:cardio"
                        if (command.seq > 0 && command.seq <= order.optLong(key))
                            return@runCatching rejected(WatchWorkoutControlStatus.DUPLICATE)
                        if (command.seq > 0) editOrder = order.put(key, command.seq).toString()
                        val updated = current.copy(plannedSets = current.plannedSets.map {
                            if (it === edited) it.copy(cardioSettings = cardio) else it
                        })
                        val result = answer(WatchWorkoutControlStatus.APPLIED, updated)
                        check(commit(updated, watchCommand = command, watchAck = result.ack, editOrder = editOrder))
                        return@runCatching result.copy(snapshot = read())
                    }
                    val order = editOrder(current.sessionId)
                    fun newer(field: String) = command.seq == 0L || command.seq > order.optLong("${edited.setId}:${edited.attemptId}:$field")
                    val reps = command.reps.takeIf { it >= 0 && done == null && newer("reps") }
                    val weightKg = command.weightKg?.takeIf { newer("weight") && !phoneWeightIsNewer(current.sessionId, edited, ageMs, done != null) }
                    if (reps == null && weightKg == null) return@runCatching rejected(WatchWorkoutControlStatus.DUPLICATE)
                    if (command.seq > 0) {
                        if (reps != null) order.put("${edited.setId}:${edited.attemptId}:reps", command.seq)
                        if (weightKg != null) order.put("${edited.setId}:${edited.attemptId}:weight", command.seq)
                    }
                    editOrder = order.toString()
                    val sets = current.plannedSets.map { set ->
                        if (set !== edited) set else set.copy(
                            weightKg = weightKg ?: set.weightKg,
                            targetReps = if (!set.completed && reps != null) reps else set.targetReps,
                            performedReps = if (set.completed && reps != null) reps else set.performedReps,
                            repSource = if (set.completed && reps != null) SetRepSource.MANUAL else set.repSource,
                            unilateral = if (set.completed && reps != null) set.unilateral?.withWatchReps(reps, SetRepSource.MANUAL) else set.unilateral)
                    }
                    current.copy(plannedSets = sets, performedReps = if (!edited.completed || reps == null) current.performedReps else
                        sets.filter { it.completed && it.cardioSettings == null }.groupBy { it.exerciseId }
                            .mapValues { (_, values) -> values.sumOf { it.performedReps ?: 0 } })
                }
                WatchWorkoutAction.REST_ADJUST, WatchWorkoutAction.REST_PAUSE, WatchWorkoutAction.REST_RESUME -> {
                    val resting = current?.phase == WorkoutPhase.RESTING || current?.let { it.paused && it.pausedRestRemainingMs > 0 } == true
                    // Rest expiry and a wrist pause can cross in transit. Apply that intent to the
                    // same next attempt instead of rejecting it just because the timer won the race.
                    val boundaryPause = command.action in setOf(WatchWorkoutAction.REST_PAUSE, WatchWorkoutAction.REST_RESUME) &&
                        current != null && current.restEndAtMs == 0L && current.pausedRestRemainingMs == 0L &&
                        current.phase in setOf(WorkoutPhase.WORKING, WorkoutPhase.PAUSED)
                    if (current?.sessionId != command.sessionId || !resting && !boundaryPause)
                        return@runCatching rejected(WatchWorkoutControlStatus.STALE)
                    if (command.seq <= current.watchRestSeq) return@runCatching rejected(WatchWorkoutControlStatus.STALE)
                    val target = WorkoutSessionReducer.nextPendingSet(current)
                    // REST/SYNC identifies the next set, including an empty identity after the final set.
                    if (target?.setId.orEmpty() != command.setId || target?.attemptId.orEmpty() != command.attemptId)
                        return@runCatching rejected(WatchWorkoutControlStatus.STALE)
                    val seconds = requireNotNull(command.restSeconds)
                    // Watch rest changes are one-off: only the timer deadline below changes, never the sets' rest values.
                    val pause = command.action == WatchWorkoutAction.REST_PAUSE ||
                        command.action == WatchWorkoutAction.REST_ADJUST && command.pausedRestRemainingMs != null
                    val remaining = if (pause) (command.pausedRestRemainingMs ?: 0L).coerceIn(1, 1_800_000L) else 0L
                    if (boundaryPause) current.copy(watchRestSeq = command.seq, paused = pause,
                        phase = if (pause) WorkoutPhase.PAUSED else WorkoutPhase.WORKING,
                        pausedSinceMs = if (pause) current.pausedSinceMs.takeIf { current.paused } ?: nowMs else 0,
                        totalPausedMs = current.totalPausedMs + if (pause) 0 else dev.kyungmin.watchcoach.core.WorkoutElapsed.excludedPauseMs(current, nowMs))
                    else current.copy(watchRestSeq = command.seq,
                        restEndAtMs = if (pause) 0 else requireNotNull(command.restEndAtMs).coerceIn(0, nowMs + 1_800_000L),
                        paused = pause, pausedRestRemainingMs = if (pause) remaining else 0,
                        phase = if (pause) WorkoutPhase.PAUSED else WorkoutPhase.RESTING,
                        pausedSinceMs = if (pause) current.pausedSinceMs.takeIf { current.paused } ?: nowMs else 0,
                        totalPausedMs = current.totalPausedMs + if (pause) 0 else dev.kyungmin.watchcoach.core.WorkoutElapsed.excludedPauseMs(current, nowMs))
                }
                WatchWorkoutAction.COMPLETE_MANUAL_SET -> {
                    if (current?.sessionId != command.sessionId || current.paused || current.phase != WorkoutPhase.WORKING)
                        return@runCatching rejected(WatchWorkoutControlStatus.STALE)
                    val target = WorkoutSessionReducer.nextPendingSet(current)
                    if (target?.setId != command.setId || target.attemptId != command.attemptId || !SetClock.isManual(target))
                        return@runCatching rejected(WatchWorkoutControlStatus.STALE)
                    // Tapped [ageMs] ago (a newer watch says so), never before the set began.
                    val doneAt = (nowMs - (ageMs ?: 0L)).coerceAtLeast(target.workingStartedAtMs.coerceAtMost(nowMs))
                    val result = WorkoutSessionReducer.completeSet(current, SetCompletionEvent(current.sessionId, target.exerciseId,
                        target.setIndex, if (SetClock.isHold(target)) 0 else target.targetReps, doneAt + Supersets.restSeconds(current, target) * 1000L, 0, if (SetClock.isHold(target)) SetRepSource.MANUAL else SetRepSource.ESTIMATED,
                        target.setId, target.attemptId, completedAtMs = doneAt))
                    (result as? SetCompletionResult.Applied)?.snapshot ?: return@runCatching rejected(WatchWorkoutControlStatus.REJECTED)
                }
                WatchWorkoutAction.SET_ADJUST -> {
                    if (current?.sessionId != command.sessionId) return@runCatching rejected(WatchWorkoutControlStatus.STALE)
                    val target = WorkoutSessionReducer.nextPendingSet(current)
                    if (target?.setId != command.setId || target.attemptId != command.attemptId)
                        return@runCatching rejected(WatchWorkoutControlStatus.STALE)
                    SetClock.adjust(current, requireNotNull(command.deltaSeconds), nowMs, ManualAutoFinishSetting.isEnabled(context))
                        ?: return@runCatching rejected(WatchWorkoutControlStatus.STALE)
                }
                WatchWorkoutAction.START_OTHER_SIDE, WatchWorkoutAction.FINISH_WATCH_SIDE_ONLY, WatchWorkoutAction.COMPLETE_OTHER_SIDE -> {
                    if (current == null) return@runCatching rejected(WatchWorkoutControlStatus.STALE)
                    val started = if (command.action != WatchWorkoutAction.COMPLETE_OTHER_SIDE) null else
                        current.plannedSets.singleOrNull { it.setId == command.setId && it.attemptId == command.attemptId }?.unilateral?.otherStartedAtMs
                    val result = UnilateralSetReducer.apply(current, command.sessionId, command.setId, command.attemptId,
                        UnilateralAction.valueOf(command.action.name),
                        started?.let { (nowMs - (ageMs ?: 0L)).coerceAtLeast(it.coerceAtMost(nowMs)) } ?: nowMs, command.reps.takeIf { it >= 0 })
                    when (result) {
                        is SetCompletionResult.Applied -> result.snapshot
                        is SetCompletionResult.Duplicate -> return@runCatching rejected(WatchWorkoutControlStatus.DUPLICATE)
                        is SetCompletionResult.Rejected -> return@runCatching rejected(WatchWorkoutControlStatus.REJECTED)
                    }
                }
                WatchWorkoutAction.WORKOUT_PAUSE, WatchWorkoutAction.WORKOUT_RESUME -> {
                    if (current?.sessionId != command.sessionId) return@runCatching rejected(WatchWorkoutControlStatus.STALE)
                    val target = WorkoutSessionReducer.nextPendingSet(current)
                    val pause = command.action == WatchWorkoutAction.WORKOUT_PAUSE
                    // Only the set screen: a rest has its own pause, and a paused rest resumes through REST_RESUME.
                    val allowed = if (pause) !current.paused && current.phase == WorkoutPhase.WORKING
                        else current.paused && current.pausedRestRemainingMs == 0L
                    if (target?.setId != command.setId || target.attemptId != command.attemptId || !allowed)
                        return@runCatching rejected(WatchWorkoutControlStatus.STALE)
                    current.copy(paused = pause, phase = if (pause) WorkoutPhase.PAUSED else WorkoutPhase.WORKING,
                        restEndAtMs = 0, pausedRestRemainingMs = 0, pausedSinceMs = if (pause) nowMs else 0,
                        totalPausedMs = current.totalPausedMs + if (pause) 0 else dev.kyungmin.watchcoach.core.WorkoutElapsed.excludedPauseMs(current, nowMs))
                }
                WatchWorkoutAction.NEXT_SET -> {
                    if (current?.sessionId != command.sessionId) return@runCatching rejected(WatchWorkoutControlStatus.STALE)
                    val target = WorkoutSessionReducer.nextPendingSet(current)
                    // Skipping works while resting and also while that rest is paused.
                    val resting = current.phase == WorkoutPhase.RESTING && !current.paused || current.paused && current.pausedRestRemainingMs > 0
                    if (target?.setId != command.setId || target.attemptId != command.attemptId || !resting)
                        return@runCatching rejected(WatchWorkoutControlStatus.STALE)
                    WorkoutSessionReducer.advanceAfterRest(current, nowMs, skip = true)
                        ?: return@runCatching rejected(WatchWorkoutControlStatus.REJECTED)
                }
            }
            val result = answer(WatchWorkoutControlStatus.APPLIED, next)
            check(commit(next, watchCommand = command, watchAck = result.ack, editOrder = editOrder))
            result.copy(snapshot = read())
        }
    }

    /** One-off rest change: only the running timer moves; no set, exercise or routine rest value is touched. */
    fun adjustRestDuration(sessionId: String, deltaSeconds: Int, nowMs: Long, toSeconds: Int? = null): Result<WorkoutSnapshot?> = synchronized(lock) {
        runCatching {
            val current = read()?.takeIf { it.sessionId == sessionId } ?: return@runCatching null
            if (current.restEndAtMs <= 0 && current.pausedRestRemainingMs <= 0) return@runCatching current
            val remainingMs = if (current.restEndAtMs > 0) (current.restEndAtMs - nowMs).coerceAtLeast(0) else current.pausedRestRemainingMs
            val deltaMs = if (toSeconds != null) toSeconds.toLong() * 1000 - remainingMs else deltaSeconds.toLong() * 1000
            val next = current.copy(
                restEndAtMs = if (current.restEndAtMs > 0) (current.restEndAtMs + deltaMs).coerceIn(nowMs, nowMs + 1_800_000L) else 0,
                pausedRestRemainingMs = if (current.pausedRestRemainingMs > 0) (current.pausedRestRemainingMs + deltaMs).coerceIn(1, 1_800_000L) else 0)
            check(commit(next)); read()
        }
    }

    fun setPaused(sessionId: String, pause: Boolean, nowMs: Long): Result<WorkoutSnapshot?> = synchronized(lock) {
        runCatching {
            val current = read()?.takeIf { it.sessionId == sessionId } ?: return@runCatching null
            if (current.paused == pause) return@runCatching current
            val remaining = if (pause) (current.restEndAtMs - nowMs).coerceAtLeast(
                if (current.phase == WorkoutPhase.RESTING) 1L else 0L) else current.pausedRestRemainingMs
            val next = current.copy(paused = pause,
                phase = if (pause) WorkoutPhase.PAUSED else if (remaining > 0) WorkoutPhase.RESTING else WorkoutPhase.WORKING,
                restEndAtMs = if (pause) 0 else if (remaining > 0) nowMs + remaining else 0,
                pausedRestRemainingMs = if (pause) remaining else 0,
                pausedSinceMs = if (pause) nowMs else 0,
                totalPausedMs = current.totalPausedMs + if (pause) 0 else dev.kyungmin.watchcoach.core.WorkoutElapsed.excludedPauseMs(current, nowMs))
            check(commit(next)); read()
        }
    }

    fun manualSetRevision(sessionId: String, setId: String, attemptId: String): Result<Long?> = synchronized(lock) {
        runCatching { read()?.takeIf { it.sessionId == sessionId }?.plannedSets
            ?.singleOrNull { it.setId == setId && it.attemptId == attemptId }?.let(::manualRevision) }
    }

    /**
     * The phone's check mark manually completes the set with the rep count shown in the set row
     * ([command.performedReps]), even if the watch has a different live auto-count. A count the user corrected by hand
     * during this attempt is not an auto-count, so it wins over the row's target.
     */
    fun completeChecked(command: ManualSetCommand, nowMs: Long): Result<ManualSetApplication> = synchronized(lock) {
        val corrected = runCatching {
            val current = read()?.takeIf { it.sessionId == command.sessionId } ?: return@runCatching null
            val set = SetIdentity.resolve(current, command.exerciseId, command.setIndex, command.setId, command.attemptId)
                ?.takeIf { !it.completed && !SetClock.isHold(it) && it.unilateral?.stage != UnilateralStage.OTHER_SIDE_WORKING }
                ?: return@runCatching null
            val live = WorkoutLiveCount(context)
            if ((live.correction(current, set) ?: 0) != 0) live.measuredCount(current, set) else null
        }.getOrNull()
        applyManualSet(if (corrected == null) command else command.copy(performedReps = corrected), nowMs, SetRepSource.MANUAL)
    }

    /**
     * The actual count, revision and receipt are one durable transaction. [source] is who counted an open set;
     * ESTIMATED means nobody did, so the set is completed without a count. [fromWatch] allows a strength set to have
     * moved in the plan in transit, or the watch to have started the next set while this phone still rests.
     */
    fun applyManualSet(command: ManualSetCommand, nowMs: Long, source: SetRepSource = SetRepSource.MANUAL,
                       fromWatch: Boolean = false): Result<ManualSetApplication> = synchronized(lock) {
        runCatching {
            require(nowMs >= 0)
            val current = read()
            val session = current?.takeIf { it.sessionId == command.sessionId }
            val resolvedSet = session?.let {
                SetIdentity.resolve(it, command.exerciseId, command.setIndex, command.setId, command.attemptId)
                    ?.takeIf { resolved -> resolved.setIndex == command.setIndex || fromWatch && resolved.cardioSettings == null }
            }
            val watchCompletion = fromWatch && command.operation == ManualSetOperation.COMPLETE
            val left = if (watchCompletion && session != null)
                leftSet(session, command.exerciseId, command.setId, command.attemptId) else null
            val set = left?.first ?: resolvedSet
            fun answer(status: ManualSetStatus, revision: Long = set?.let(::manualRevision) ?: 0,
                       reps: Int? = set?.performedReps) = ManualSetApplication(
                ManualSetAck(command.commandId, command.sessionId, command.setId, command.attemptId,
                    status, revision, reps), current)
            val fingerprint = fingerprint(command)
            val receipts = JSONArray(prefs.getString(KEY_MANUAL_RECEIPTS, "[]")!!)
            for (index in 0 until receipts.length()) {
                val receipt = receipts.getJSONObject(index)
                if (receipt.getString("id") != command.commandId) continue
                if (receipt.getString("fingerprint") != fingerprint) return@runCatching answer(ManualSetStatus.REJECTED)
                val saved = ManualSetAck.decode(receipt.getString("ack"))
                return@runCatching if (resolvedSet != null) answer(ManualSetStatus.DUPLICATE)
                    else ManualSetApplication(saved.copy(status = ManualSetStatus.DUPLICATE), current)
            }
            if (current == null || current.sessionId != command.sessionId) return@runCatching answer(ManualSetStatus.NO_SESSION)
            if (set == null) return@runCatching answer(ManualSetStatus.STALE)
            if (set.cardioSettings != null && (set.completed || current.paused || command.operation != ManualSetOperation.COMPLETE)) return@runCatching answer(ManualSetStatus.REJECTED)
            val revision = manualRevision(set)
            if (command.expectedRevision != revision) return@runCatching answer(ManualSetStatus.CONFLICT)
            val next: WorkoutSnapshot
            val restStarted: Boolean
            if (watchCompletion && set.completed) return@runCatching answer(ManualSetStatus.CONFLICT)
            if (left != null) {
                next = fillLeftSet(current, set, command.performedReps, source, left.second)
                restStarted = false
            } else if (set.completed) {
                val sets = current.plannedSets.map {
                    if (it === set) it.copy(performedReps = command.performedReps, repSource = SetRepSource.MANUAL,
                        unilateral = it.unilateral?.withWatchReps(command.performedReps, SetRepSource.MANUAL)) else it
                }
                next = current.copy(plannedSets = sets, performedReps = sets.filter { it.completed }
                    .groupBy { it.exerciseId }.mapValues { (_, values) -> values.sumOf { it.performedReps ?: 0 } })
                restStarted = false
            } else {
                val resting = current.phase == WorkoutPhase.RESTING || current.pausedRestRemainingMs > 0
                if (command.operation != ManualSetOperation.COMPLETE ||
                    resting && !(fromWatch && WorkoutSessionReducer.nextPendingSet(current)?.setId == set.setId))
                    return@runCatching answer(ManualSetStatus.REJECTED)
                val restMs = Math.multiplyExact(Supersets.restSeconds(current, set).toLong(), 1_000L)
                val result = if (set.unilateral?.stage == UnilateralStage.OTHER_SIDE_WORKING)
                    UnilateralSetReducer.apply(current, command.sessionId, command.setId, command.attemptId,
                        UnilateralAction.COMPLETE_OTHER_SIDE, nowMs, command.performedReps)
                else WorkoutSessionReducer.completeSet(current, SetCompletionEvent(command.sessionId,
                    command.exerciseId, set.setIndex, command.performedReps, Math.addExact(nowMs, restMs), 0,
                    source, command.setId, command.attemptId,
                        firstSideDurationMs = set.takeIf { it.workingStartedAtMs > 0 }?.let { SetClock.elapsed(current, it, nowMs) },
                        completedAtMs = nowMs, repsKnown = source != SetRepSource.ESTIMATED), OneArmSetting.policy(context))
                if (result !is SetCompletionResult.Applied) return@runCatching answer(ManualSetStatus.REJECTED)
                next = if (current.paused && result.snapshot.phase == WorkoutPhase.RESTING) result.snapshot.copy(paused = true, phase = WorkoutPhase.PAUSED,
                    restEndAtMs = 0, pausedRestRemainingMs = restMs) else result.snapshot
                restStarted = result.snapshot.phase == WorkoutPhase.RESTING
            }
            check(commit(next, manualCommand = command)) { "Failed to commit manual set" }
            val updated = SetIdentity.resolve(next, command.exerciseId, command.setIndex, set.setId, set.attemptId)!!
            ManualSetApplication(ManualSetAck(command.commandId, command.sessionId, command.setId, command.attemptId,
                ManualSetStatus.APPLIED, manualRevision(updated), updated.performedReps), read(), restStarted)
        }
    }

    fun completeSet(event: SetCompletionEvent): Result<SetCompletionResult> = synchronized(lock) {
        runCatching { complete(read() ?: error("Missing active workout snapshot"), event) }
    }

    fun completeWatchSet(event: SetCompletionEvent, nowMs: Long, completionId: String? = null): Result<SetCompletionResult> = synchronized(lock) {
        runCatching {
            val current = read() ?: error("Missing active workout snapshot")
            completeWatchSetLocked(current, event, nowMs, completionId)
        }
    }

    /**
     * Evaluates a watch set completion atomically under [lock] so a concurrent finish cannot leave a gap
     * between checking [isSessionClosed] and applying to the active session.
     */
    internal fun receiveWatchCompletion(
        event: SetCompletionEvent,
        nowMs: Long,
        completionId: String?,
        countedAtMs: Long?,
    ): Result<WatchCompletionOutcome> = synchronized(lock) {
        runCatching {
            if (completionId != null && hasCompletionReceipt(event.sessionId, completionId)) {
                return@runCatching WatchCompletionOutcome.AlreadyHandled
            }
            if (isSessionClosed(event.sessionId)) {
                addToFinished(event.copy(repSource = SetRepSource.WATCH), countedAtMs)
                return@runCatching WatchCompletionOutcome.AddedToFinished
            }
            val current = read()
            if (current == null) {
                return@runCatching if (completionId != null) WatchCompletionOutcome.UnknownSession
                else error("Missing active workout snapshot")
            }
            if (current.sessionId != event.sessionId) {
                return@runCatching if (completionId != null) WatchCompletionOutcome.UnknownSession
                else WatchCompletionOutcome.Evaluated(SetCompletionResult.Rejected(current, "unknown_session"))
            }
            completeLeftSet(current, event, countedAtMs, completionId)?.let { return@runCatching WatchCompletionOutcome.Evaluated(it) }
            val result = completeWatchSetLocked(current, event, nowMs, completionId)
            if (completionId != null && result is SetCompletionResult.Rejected && result.reason != "unknown_session") {
                check(rememberCompletionReceipt(event.sessionId, completionId))
            }
            WatchCompletionOutcome.Evaluated(result)
        }
    }

    /**
     * The count of a set the phone left for another exercise while the watch was still sending it. The set gets the
     * count; where the workout stands does not change.
     */
    private fun completeLeftSet(current: WorkoutSnapshot, event: SetCompletionEvent, countedAtMs: Long?, completionId: String?): SetCompletionResult? {
        if (event.reps !in 1..9_999 || event.setId.isBlank() || event.attemptId.isBlank()) return null
        val (set, leftAt) = leftSet(current, event.exerciseId, event.setId, event.attemptId) ?: return null
        if (countedAtMs != null && countedAtMs > leftAt + LEFT_COUNT_SLACK_MS) return null
        val filled = fillLeftSet(current, set, event.reps, SetRepSource.WATCH, countedAtMs ?: leftAt)
        check(commit(filled, completionId)) { "Failed to add the count of the set left behind" }
        return SetCompletionResult.Duplicate(requireNotNull(read()))
    }

    private fun leftSet(current: WorkoutSnapshot, exerciseId: String, setId: String, attemptId: String): Pair<PlannedSetSnapshot, Long>? {
        val set = current.plannedSets.singleOrNull { it.setId == setId && it.exerciseId == exerciseId }
            ?.takeUnless { it.completed || it === WorkoutSessionReducer.nextPendingSet(current) && it.attemptId == attemptId ||
                it.unilateral != null || it.cardioSettings != null || SetClock.isHold(it) } ?: return null
        val leftAt = prefs.getString(KEY_LEFT, "").orEmpty().lineSequence()
            .lastOrNull { it.startsWith("${current.sessionId},${set.setId},$attemptId,") }
            ?.substringAfterLast(',')?.toLongOrNull() ?: return null
        return set to leftAt
    }

    private fun fillLeftSet(current: WorkoutSnapshot, set: PlannedSetSnapshot, reps: Int, source: SetRepSource, atMs: Long): WorkoutSnapshot {
        val done = set.copy(completed = true, performedReps = reps, repSource = source,
            completedActiveMs = WorkoutElapsed.activeMsAt(current, atMs))
        val sets = current.plannedSets.map { if (it === set) done else it }
        return current.copy(plannedSets = sets, performedReps = sets.filter { it.completed && it.cardioSettings == null }.groupBy { it.exerciseId }
            .mapValues { (_, values) -> values.sumOf { it.performedReps ?: 0 } })
    }

    /** Remember the attempt an open set had when it was left, so a count still on its way can find the set. */
    private fun rememberLeftAttempts(edit: android.content.SharedPreferences.Editor, old: WorkoutSnapshot?, snapshot: WorkoutSnapshot) {
        if (old == null) return
        val now = System.currentTimeMillis()
        // With a finished exercise on screen the set being done is not the cursor's, so leaving it does not renew its attempt.
        val doing = WorkoutSessionReducer.nextPendingSet(old)?.takeIf { old.restEndAtMs <= 0 && old.pausedRestRemainingMs <= 0 }
        val passed = doing != null && WorkoutSessionReducer.nextPendingSet(snapshot)?.setId != doing.setId
        val left = old.plannedSets.filter { before ->
            !before.completed && before.setId.isNotBlank() && before.attemptId.isNotBlank() &&
                snapshot.plannedSets.any { it.setId == before.setId && !it.completed && (it.attemptId != before.attemptId || passed && before === doing) }
        }.map { "${snapshot.sessionId},${it.setId},${it.attemptId},$now" }
        if (left.isNotEmpty()) edit.putString(KEY_LEFT,
            (prefs.getString(KEY_LEFT, "").orEmpty().lines().filter { it.isNotBlank() } + left).takeLast(16).joinToString("\n"))
    }

    private fun completeWatchSetLocked(current: WorkoutSnapshot, event: SetCompletionEvent, nowMs: Long, completionId: String?): SetCompletionResult {
        val set = SetIdentity.resolve(current, event.exerciseId, event.setIndex, event.setId, event.attemptId)
        val filled = WorkoutSessionReducer.fillUnknownReps(current, event.copy(repSource = SetRepSource.WATCH))
        if (filled != current) {
            check(commit(filled, completionId)) { "Failed to fill a late watch count" }
            return SetCompletionResult.Duplicate(requireNotNull(read()))
        }
        if (event.sessionId == current.sessionId && completionId != null && set?.completed == true) {
            check(prefs.edit().putString(KEY_RECEIPTS, receiptList(event.sessionId, completionId)).commit())
            return SetCompletionResult.Duplicate(current)
        }
        val restMs = (set?.let { Supersets.restSeconds(current, it) } ?: 90) * 1_000L
        val correction = set?.takeUnless(SetClock::isHold)?.let { WorkoutLiveCount(context).completionOffset(current, it, event.reps)?.takeUnless { offset -> offset == 0 } }
        val corrected = event.copy(restEndAtMs = nowMs + restMs,
            reps = correction?.let { (event.reps + it).coerceIn(0, 9_999) } ?: event.reps,
            repSource = if (correction == null) SetRepSource.WATCH else SetRepSource.MANUAL)
        return complete(current, corrected, completionId, if (current.paused) restMs else null)
    }

    /**
     * Applies an away report atomically under [lock]: if the session finished right before this report arrived,
     * the sets done away are routed into [FinishedWorkoutStore] instead of being silently acknowledged and dropped.
     */
    internal fun applyAwayOrFinish(report: AwayReport, nowMs: Long): Result<AwayApplyOutcome> = synchronized(lock) {
        runCatching {
            if (isSessionClosed(report.sessionId)) {
                FinishedWorkoutStore(context).applyLateAway(report.sessionId, freshAwayEntries(report)) { snapshot, entry ->
                    when (entry) {
                        is AwayEntry.Done -> withAwaySet(snapshot, entry, finished = true)
                        is AwayEntry.Edit -> withAwayEdit(snapshot, entry, nowMs)
                    }
                }
                return@runCatching AwayApplyOutcome.ClosedSession
            }
            val applied = applyAway(report, nowMs).getOrThrow()
            if (applied == null) AwayApplyOutcome.UnknownSession
            else AwayApplyOutcome.Applied(applied.first, applied.second)
        }
    }

    fun receiveCardio(measurement: CardioMeasurement): Boolean =
        receiveCardioOutcome(measurement) == CardioReceiveOutcome.SAVED

    internal fun receiveCardioOutcome(measurement: CardioMeasurement): CardioReceiveOutcome = synchronized(lock) {
        val active = runCatching { read() }.getOrElse { return@synchronized CardioReceiveOutcome.RETRY }
        if (active?.sessionId == measurement.sessionId) {
            val set = active.plannedSets.singleOrNull { it.setId == measurement.setId && it.attemptId == measurement.attemptId }
                ?: return@synchronized CardioReceiveOutcome.DISCARDED
            val machine = measurement.record.settings.machine
            if (set.cardioSettings?.machine != machine) return@synchronized CardioReceiveOutcome.DISCARDED
            val saved = set.cardioRecord ?: return@synchronized CardioReceiveOutcome.RETRY
            if (saved.settings.machine != machine) return@synchronized CardioReceiveOutcome.DISCARDED
            val weight = UserProfileStore(context).workoutProfile()?.weightKg
            val updated = active.withMeasurement(measurement, weight) ?: return@synchronized CardioReceiveOutcome.DISCARDED
            return@synchronized if (updated == active || commit(updated)) CardioReceiveOutcome.SAVED else CardioReceiveOutcome.RETRY
        }
        FinishedWorkoutStore(context).receiveCardioOutcome(measurement, isSessionClosed(measurement.sessionId))
    }

    /** Changes with every saved step of the workout. */
    fun revision(): Long = prefs.getLong(KEY_REVISION, 0)

    /**
     * Everything the watch did out of reach, in one commit: each entry once, in order, then the phone goes to where the watch
     * is. What was done by hand here stands, and so does another next set chosen here. Second: whether both are at the
     * same set now. Null without this workout.
     */
    fun applyAway(report: AwayReport, nowMs: Long): Result<Pair<WorkoutSnapshot, Boolean>?> = synchronized(lock) {
        runCatching {
            val before = read()?.takeIf { it.sessionId == report.sessionId } ?: return@runCatching null
            val fresh = freshAwayEntries(report)
            var current = fresh.fold(before) { snapshot, entry -> when (entry) {
                is AwayEntry.Done -> withAwaySet(snapshot, entry)
                is AwayEntry.Edit -> withAwayEdit(snapshot, entry, nowMs)
            } }
            val (session, seq) = prefs.getString(KEY_AWAY, null)?.split(',')?.takeIf { it.size == 2 } ?: listOf("", "0")
            val newer = session != report.sessionId || report.seq > (seq.toLongOrNull() ?: 0)
            // A repeated report tells of a moment that is over.
            if (newer) current = atWatchPosition(current, report, nowMs, moved = fresh.any { it is AwayEntry.Done })
            if (newer || fresh.isNotEmpty()) check(commit(current, awayIds = fresh.map { it.id }, awaySeq = report.seq.takeIf { newer })) { "Failed to save the sets done away" }
            val saved = requireNotNull(read())
            val next = WorkoutSessionReducer.nextPendingSet(saved)
            saved to (next?.setId.orEmpty() == report.setId && next?.attemptId.orEmpty() == report.attemptId)
        }
    }

    private fun freshAwayEntries(report: AwayReport): List<AwayEntry> {
        fun receipts(key: String) = JSONArray(prefs.getString(key, "[]")!!).let { rows -> List(rows.length(), rows::getJSONObject) }
        val typed = receipts(KEY_MANUAL_RECEIPTS).map { it.getString("id") }.toSet()
        // Only what was carried out here: a refused tap that then ended a set on the watch still brings its count.
        val tapped = receipts(KEY_WATCH_CONTROLS).associate { it.getString("id") to (WatchWorkoutControlAck.decode(it.getString("ack")).status == WatchWorkoutControlStatus.APPLIED) }
        return report.entries.filter {
            !hasCompletionReceipt(report.sessionId, it.id) && it.id !in typed && (if (it is AwayEntry.Done) tapped[it.id] != true else it.id !in tapped)
        }
    }

    private fun withAwaySet(current: WorkoutSnapshot, entry: AwayEntry.Done, finished: Boolean = false): WorkoutSnapshot {
        // By set, not attempt: leaving the set here meanwhile gave it a new attempt, but it was still done.
        val set = current.plannedSets.singleOrNull { it.setId == entry.setId && it.exerciseId == entry.exerciseId }
        if (set == null) {
            android.util.Log.w("WatchCoachEvent", "set done away was removed on the phone set=${entry.setId} reps=${entry.reps}")
            return current
        }
        // Only a set nobody counted here (its timer closed it) takes the watch's count afterwards.
        if (set.completed && (SetClock.isHold(set) || set.performedReps != null && set.repSource != SetRepSource.ESTIMATED ||
                entry.reps == null || entry.source == SetRepSource.ESTIMATED)) return current
        val typedArm = set.unilateral?.takeIf { it.holdsRest && it.watchRepSource == SetRepSource.MANUAL && entry.source != SetRepSource.MANUAL }?.watchReps
        val correction = if (set.completed || entry.source != SetRepSource.WATCH || entry.reps == null || set.unilateral?.holdsRest == true) null
            else WorkoutLiveCount(context).completionOffset(current, set, entry.reps!!)?.takeUnless { it == 0 }
        val reps = typedArm ?: entry.reps?.let { (it + (correction ?: 0)).coerceIn(0, 9_999) }
        val source = if (typedArm != null || correction != null) SetRepSource.MANUAL else entry.source
        val done = set.copy(completed = true, performedReps = reps.takeIf { set.cardioSettings == null },
            repSource = source.takeIf { set.cardioSettings == null },
            unilateral = entry.unilateral?.let { if (reps == null || source == null || reps == entry.reps) it else it.withWatchReps(reps, source) } ?: set.unilateral,
            durationSeconds = entry.durationSeconds ?: set.durationSeconds, completedDurationMs = entry.completedDurationMs ?: set.completedDurationMs,
            completedActiveMs = if (set.completed) set.completedActiveMs else WorkoutElapsed.activeMsAt(current, entry.atMs))
        val scheduled = !finished && !set.completed && WorkoutSessionReducer.nextPendingSet(current)?.setId == set.setId
        val sets = current.plannedSets.map { if (it === set) done else it }
        val filled = current.copy(plannedSets = sets, performedReps = sets.filter { it.completed && it.cardioSettings == null }.groupBy { it.exerciseId }
            .mapValues { (_, values) -> values.sumOf { it.performedReps ?: 0 } })
        if (!scheduled) return filled // Another set was chosen here meanwhile: that choice stays.
        return filled.copy(exerciseIndex = set.exerciseIndex,
            setIndex = (set.setIndex + 1).coerceAtMost(sets.filter { it.exerciseIndex == set.exerciseIndex }.maxOf { it.setIndex }),
            phase = WorkoutPhase.RESTING, restEndAtMs = (entry.atMs + Supersets.restSeconds(current, set) * 1_000L).coerceAtLeast(1),
            pausedRestRemainingMs = 0, paused = false, pausedSinceMs = 0,
            totalPausedMs = current.totalPausedMs + dev.kyungmin.watchcoach.core.WorkoutElapsed.excludedPauseMs(current, entry.atMs),
            lastCompletedSetKey = SetIdentity.completionKey(current.sessionId, set))
    }

    private fun withAwayEdit(current: WorkoutSnapshot, entry: AwayEntry.Edit, nowMs: Long): WorkoutSnapshot {
        val set = current.plannedSets.singleOrNull { it.setId == entry.setId && (it.attemptId == entry.attemptId || !entry.previous) } ?: return current
        if (set.cardioSettings != null) return current
        val reps = entry.reps?.takeIf { entry.previous == set.completed && !SetClock.isHold(set) }
        val weightKg = entry.weightKg?.takeUnless { phoneWeightIsNewer(current.sessionId, set, (nowMs - entry.atMs).coerceAtLeast(0), set.completed) }
        val sets = current.plannedSets.map {
            if (it !== set) it else it.copy(weightKg = weightKg ?: it.weightKg, targetReps = if (!it.completed) reps ?: it.targetReps else it.targetReps,
                performedReps = if (it.completed) reps ?: it.performedReps else it.performedReps,
                repSource = if (it.completed && reps != null) SetRepSource.MANUAL else it.repSource,
                unilateral = if (it.completed && reps != null) it.unilateral?.withWatchReps(reps, SetRepSource.MANUAL) else it.unilateral)
        }
        return current.copy(plannedSets = sets, performedReps = sets.filter { it.completed && it.cardioSettings == null }.groupBy { it.exerciseId }
            .mapValues { (_, values) -> values.sumOf { it.performedReps ?: 0 } })
    }

    private fun atWatchPosition(current: WorkoutSnapshot, report: AwayReport, nowMs: Long, moved: Boolean): WorkoutSnapshot {
        val heard = current.copy(watchRestSeq = maxOf(current.watchRestSeq, report.watchRestSeq))
        val next = WorkoutSessionReducer.nextPendingSet(heard)
        if (next?.setId.orEmpty() != report.setId || next?.attemptId.orEmpty() != report.attemptId) return heard
        // Paused here while the watch only waits in the set: the pause was meant.
        if (current.paused && report.phase == AwayPhase.WORKING && report.reps == 0 && !moved) return heard
        val pausedMs = heard.totalPausedMs + dev.kyungmin.watchcoach.core.WorkoutElapsed.excludedPauseMs(heard, nowMs)
        val going = heard.copy(paused = false, pausedSinceMs = 0, totalPausedMs = pausedMs, pausedRestRemainingMs = 0, restEndAtMs = 0)
        val pausedRest = report.pausedRestRemainingMs.coerceAtMost(1_800_000L)
        return when (report.phase) {
            AwayPhase.WAITING -> heard
            AwayPhase.RESTING -> if (pausedRest > 0) going.copy(paused = true, phase = WorkoutPhase.PAUSED, pausedSinceMs = nowMs, pausedRestRemainingMs = pausedRest)
                else going.copy(phase = WorkoutPhase.RESTING, restEndAtMs = report.restEndAtMs.coerceIn(1, nowMs + 1_800_000L))
            AwayPhase.WORKING, AwayPhase.PAUSED -> {
                val set = next ?: return heard
                val paused = report.phase == AwayPhase.PAUSED
                going.copy(exerciseIndex = set.exerciseIndex, setIndex = set.setIndex, phase = if (paused) WorkoutPhase.PAUSED else WorkoutPhase.WORKING,
                    paused = paused, pausedSinceMs = if (paused) nowMs else 0,
                    plannedSets = going.plannedSets.map {
                        if (it !== set) it else it.copy(
                            // An arm counted or corrected here already stays.
                            unilateral = if (it.unilateral?.holdsRest == true && report.unilateral?.holdsRest != true) it.unilateral else report.unilateral ?: it.unilateral,
                            workingStartedAtMs = report.startedAtMs.takeIf { at -> at > 0 } ?: it.workingStartedAtMs,
                            workingPausedAtStartMs = if (report.startedAtMs > 0) pausedMs else it.workingPausedAtStartMs)
                    })
            }
        }
    }

    fun adjustSetClock(sessionId: String, deltaSeconds: Int, nowMs: Long): Result<WorkoutSnapshot?> = synchronized(lock) {
        runCatching {
            val current = read()?.takeIf { it.sessionId == sessionId } ?: return@runCatching null
            val next = SetClock.adjust(current, deltaSeconds, nowMs, ManualAutoFinishSetting.isEnabled(context)) ?: return@runCatching null
            check(commit(next))
            read()
        }
    }

    fun advanceOtherSide(nowMs: Long): Result<WorkoutSnapshot?> = advanceTimer { current ->
        SetClock.autoComplete(current, nowMs, ManualAutoFinishSetting.isEnabled(context))
    }

    /** Only one timer can claim a rest transition, including after a service restart. */
    fun advanceAfterRest(nowMs: Long, skip: Boolean = false, expectedSessionId: String? = null): Result<WorkoutSnapshot?> =
        advanceTimer { current ->
            if (expectedSessionId != null && current.sessionId != expectedSessionId) null
            else WorkoutSessionReducer.advanceAfterRest(current, nowMs, skip)
        }

    internal data class TimerAdvance(val snapshot: WorkoutSnapshot, val expiredRestAtMs: Long?)

    /** Check both deadlines against one revision. A set timeout takes priority over rest. */
    internal fun advanceTimers(nowMs: Long, expectedSessionId: String?): Result<TimerAdvance?> {
        var expiredRestAtMs: Long? = null
        return advanceTimer { current ->
            SetClock.autoComplete(current, nowMs, ManualAutoFinishSetting.isEnabled(context))
                ?: current.takeIf { expectedSessionId == null || it.sessionId == expectedSessionId }
                    ?.let { WorkoutSessionReducer.advanceAfterRest(it, nowMs) }
                    ?.also { expiredRestAtMs = current.restEndAtMs.takeIf { it > 0L } }
        }.map { next -> next?.let { TimerAdvance(it, expiredRestAtMs) } }
    }

    private fun advanceTimer(transition: (WorkoutSnapshot) -> WorkoutSnapshot?): Result<WorkoutSnapshot?> = synchronized(lock) {
        runCatching {
            val current = read() ?: return@runCatching null
            val next = transition(current) ?: return@runCatching null
            check(commit(next)) { "Failed to commit timer transition" }
            read()
        }
    }

    internal fun confirmReps(sessionId: String, analyses: Map<String, SetAnalysisUi>): Result<WorkoutSnapshot?> = synchronized(lock) {
        runCatching {
            val current = read()?.takeIf { it.sessionId == sessionId } ?: return@runCatching null
            val updated = analyses.values.fold(current) { snapshot, analysis ->
                WorkoutSessionReducer.confirmReps(snapshot, analysis.exerciseId, analysis.setIndex, analysis.confirmedReps, analysis.setId, analysis.attemptId)
            }
            if (updated != current) check(commit(updated)) { "Failed to persist confirmed reps" }
            updated
        }
    }

    /** Where a workout with no set left ended: the end of its last rest, not the time somebody next looks at it. */
    internal fun endOf(sessionId: String): WorkoutEnd? = prefs.getString(KEY_END, null)?.split(',')?.takeIf { it.size == 3 && it[0] == sessionId }
        ?.let { WorkoutEnd(it[1].toLongOrNull() ?: return null, it[2].toLongOrNull() ?: return null) }

    private fun markEnd(edit: android.content.SharedPreferences.Editor, old: WorkoutSnapshot?, snapshot: WorkoutSnapshot) {
        // A set still open, or a last rest that is paused, means the workout has not ended.
        if (WorkoutSessionReducer.nextPendingSet(snapshot) != null || snapshot.plannedSets.none { it.completed } ||
            snapshot.paused && snapshot.pausedRestRemainingMs > 0) {
            edit.remove(KEY_END)
            return
        }
        val now = System.currentTimeMillis()
        // The start time only changes when the phone's clock is set; the end moves along.
        val before = endOf(snapshot.sessionId)?.let { it.copy(atMs = it.atMs + snapshot.startedAtMs - (old?.startedAtMs ?: snapshot.startedAtMs)) }
        val end = when {
            snapshot.restEndAtMs > 0 -> WorkoutEnd(snapshot.restEndAtMs, snapshot.totalPausedMs)
            before != null && before.atMs <= now -> before
            else -> WorkoutEnd(now, snapshot.totalPausedMs) // Skipped, or ended without a rest.
        }
        edit.putString(KEY_END, "${snapshot.sessionId},${end.atMs},${end.pausedMs}")
    }

    fun clearActive(expectedSessionId: String? = null): Boolean = synchronized(lock) {
        val current = runCatching { read() }.getOrNull()
        if (expectedSessionId != null) {
            if (current?.sessionId != expectedSessionId) return@synchronized false
        } else if (observedRevision != prefs.getLong(KEY_REVISION, 0)) return@synchronized false
        val revision = prefs.getLong(KEY_REVISION, 0) + 1
        val session = runCatching {
            prefs.getString(KEY_ACTIVE_SNAPSHOT, null)?.let(WorkoutSnapshotCodec::decode)?.sessionId
        }.getOrNull()
        val edit = prefs.edit().remove(KEY_ACTIVE_SNAPSHOT).remove(KEY_REST_RING_MS).putLong(KEY_REVISION, revision)
        if (session != null) edit.putString(KEY_CLOSED_SESSIONS, closedList(session))
        edit.remove(KEY_PREPARED).remove(KEY_MANUAL_REVISIONS).remove(KEY_END)
        return edit.commit().also {
            if (it) {
                observedRevision = revision
                runCatching { WorkoutIdleReminder.clearAll(context) }
            }
        }
    }

    /** A count the watch could only deliver after its workout was finished here; see [FinishedWorkoutStore.addLateCount]. */
    fun addToFinished(event: SetCompletionEvent, countedAtMs: Long?, editOnly: Boolean = false): Boolean =
        FinishedWorkoutStore(context).addLateCount(event, countedAtMs, editOnly)

    fun rememberCompletionReceipt(sessionId: String, completionId: String): Boolean = synchronized(lock) {
        prefs.edit().putString(KEY_RECEIPTS, receiptList(sessionId, completionId)).commit()
    }

    fun hasCompletionReceipt(sessionId: String, completionId: String): Boolean = synchronized(lock) {
        prefs.getString(KEY_RECEIPTS, "").orEmpty().lineSequence().any { it == "$sessionId:$completionId" }
    }

    fun isSessionClosed(sessionId: String): Boolean = synchronized(lock) {
        prefs.getString(KEY_CLOSED_SESSIONS, "").orEmpty().lineSequence().any { it == sessionId }
    }

    private fun receiptList(sessionId: String, vararg completionIds: String) =
        (prefs.getString(KEY_RECEIPTS, "").orEmpty().lines().filter { it.isNotBlank() } + completionIds.map { "$sessionId:$it" }).distinct().takeLast(256).joinToString("\n")

    private fun closedList(sessionId: String) =
        (prefs.getString(KEY_CLOSED_SESSIONS, "").orEmpty().lines().filter { it.isNotBlank() } + sessionId).distinct().takeLast(32).joinToString("\n")

    private fun read(): WorkoutSnapshot? {
        followClock()
        observedRevision = prefs.getLong(KEY_REVISION, 0)
        return readSavedActive()
    }

    private fun readSavedActive(): WorkoutSnapshot? =
        prefs.getString(KEY_ACTIVE_SNAPSHOT, null)?.let(WorkoutSnapshotCodec::decode)

    /**
     * The running workout keeps times of day. When the phone's clock is set forward or back meanwhile, they move along,
     * or a rest would end at once or last for hours and a timed set would complete itself. The time since boot does not
     * jump, so the difference between the two shows it; after a restart of the phone there is nothing to compare.
     */
    private fun followClock() {
        val saved = prefs.getString(KEY_CLOCK, null)?.split(',')?.mapNotNull(String::toLongOrNull)?.takeIf { it.size == 2 } ?: return
        val (boot, offset) = clock()
        val moved = offset - saved[1]
        if (boot < 0 || saved[0] != boot || kotlin.math.abs(moved) < CLOCK_JUMP_MS) return
        val snapshot = prefs.getString(KEY_ACTIVE_SNAPSHOT, null)?.let { runCatching { WorkoutSnapshotCodec.decode(it) }.getOrNull() } ?: return
        val seen = observedRevision
        fun Long.along() = if (this <= 0L) this else (this + moved).coerceAtLeast(1L)
        if (commit(snapshot.copy(startedAtMs = snapshot.startedAtMs.along(), restEndAtMs = snapshot.restEndAtMs.along(), pausedSinceMs = snapshot.pausedSinceMs.along(),
                plannedSets = snapshot.plannedSets.map { set -> set.copy(workingStartedAtMs = set.workingStartedAtMs.along(),
                    unilateral = set.unilateral?.let { it.copy(otherStartedAtMs = it.otherStartedAtMs?.along()) }) }))) clockMovedFor = snapshot.sessionId
        observedRevision = seen // Whoever holds the plan from before has not seen this one.
    }

    private fun clock(): Pair<Long, Long> = android.provider.Settings.Global.getInt(context.contentResolver,
        android.provider.Settings.Global.BOOT_COUNT, -1).toLong() to System.currentTimeMillis() - uptimeMs()

    /** True once after the times moved with the clock: the screen and the watch still hold the old ones. */
    fun takeClockMoved(): Boolean = synchronized(lock) {
        followClock()
        if (clockMovedFor == null) return@synchronized false
        val active = read()?.sessionId
        (active != null && clockMovedFor == active).also { clockMovedFor = null }
    }

    private fun complete(current: WorkoutSnapshot, event: SetCompletionEvent, completionId: String? = null, pausedRestMs: Long? = null): SetCompletionResult {
        val set = SetIdentity.resolve(current, event.exerciseId, event.setIndex, event.setId, event.attemptId)
        val at = event.completedAtMs ?: (event.restEndAtMs - (set?.let { Supersets.restSeconds(current, it) } ?: 0) * 1000L)
        val timed = event.copy(firstSideDurationMs = event.firstSideDurationMs ?: set?.takeIf { event.repSource == SetRepSource.MANUAL && it.workingStartedAtMs > 0 }?.let { SetClock.elapsed(current, it, at) }, completedAtMs = at)
        val reduced = WorkoutSessionReducer.completeSet(current, timed, OneArmSetting.policy(context))
        val result = if (reduced is SetCompletionResult.Applied && reduced.snapshot.phase == WorkoutPhase.RESTING && pausedRestMs != null) {
            reduced.copy(snapshot = reduced.snapshot.copy(paused = true, phase = WorkoutPhase.PAUSED, restEndAtMs = 0, pausedRestRemainingMs = pausedRestMs))
        } else reduced
        if (result is SetCompletionResult.Applied) check(commit(result.snapshot, completionId)) { "Failed to commit set completion snapshot" }
        return if (result is SetCompletionResult.Applied) result.copy(snapshot = requireNotNull(read())) else result
    }

    private fun commit(incoming: WorkoutSnapshot, completionId: String? = null, manualCommand: ManualSetCommand? = null,
        watchCommand: WatchWorkoutControl? = null, watchAck: WatchWorkoutControlAck? = null, editOrder: String? = null,
        awayIds: List<String> = emptyList(), awaySeq: Long? = null): Boolean {
        val previous = prefs.getString(KEY_ACTIVE_SNAPSHOT, null)?.let { runCatching { WorkoutSnapshotCodec.decode(it) }.getOrNull() }
        val old = previous?.takeIf { it.sessionId == incoming.sessionId }
        val history = ExerciseHistoryStore(context)
        // Preserve the one-time weight migration even when this set needs no timing history.
        val pendingMigration = if (history.isUnified()) null else history.load()
        val candidate = SetClock.prepare(incoming.withCardioResults(context), old, System.currentTimeMillis(), ManualAutoFinishSetting.isEnabled(context)) {
            pendingMigration ?: history.load()
        }
        val changed = old?.let { it.restEndAtMs != candidate.restEndAtMs || it.paused != candidate.paused ||
            it.pausedRestRemainingMs != candidate.pausedRestRemainingMs || it.watchRestSeq != candidate.watchRestSeq } ?: (candidate.restEndAtMs > 0 || candidate.paused)
        // A different current or next set must also bump the revision, or the watch drops the resync as a duplicate and
        // goes on counting a set the phone has left. For the same set the watch only refreshes its display.
        val nextSetChanged = old != null &&
            WorkoutSessionReducer.nextPendingSet(old)?.let { Triple(it.exerciseId, it.setId, it.attemptId) } !=
            WorkoutSessionReducer.nextPendingSet(candidate)?.let { Triple(it.exerciseId, it.setId, it.attemptId) }
        val unilateralChanged = old != null && (old.plannedSets.map { it.unilateral } != candidate.plannedSets.map { it.unilateral } ||
            old.plannedSets.map { it.cardioSettings } != candidate.plannedSets.map { it.cardioSettings } ||
            old.plannedSets.map { it.setTimerAdjustmentMs to it.setTimerLimitMs } != candidate.plannedSets.map { it.setTimerAdjustmentMs to it.setTimerLimitMs })
        val snapshot = candidate.copy(restRev = (old?.restRev ?: 0) + if (changed || nextSetChanged || unilateralChanged) 1 else 0,
            watchRestSeq = maxOf(old?.watchRestSeq ?: 0, candidate.watchRestSeq))
        val revision = prefs.getLong(KEY_REVISION, 0) + 1
        val edit = prefs.edit().putString(KEY_ACTIVE_SNAPSHOT, WorkoutSnapshotCodec.encode(snapshot)).putLong(KEY_REVISION, revision)
        if (snapshot.restEndAtMs > 0L || snapshot.pausedRestRemainingMs > 0L) {
            val sameRest = old != null && old.lastCompletedSetKey == snapshot.lastCompletedSetKey &&
                (old.restEndAtMs > 0L || old.pausedRestRemainingMs > 0L)
            val longest = if (sameRest) prefs.getLong(KEY_REST_RING_MS, 0) else 0L
            val left = if (snapshot.restEndAtMs > 0L) snapshot.restEndAtMs - System.currentTimeMillis()
                else snapshot.pausedRestRemainingMs
            edit.putLong(KEY_REST_RING_MS, maxOf(longest, left))
        } else edit.remove(KEY_REST_RING_MS)
        // Small corrections stay measured against the first value, so many of them still add up to a jump.
        val (boot, offset) = clock()
        val clockBase = prefs.getString(KEY_CLOCK, null)?.split(',')?.mapNotNull(String::toLongOrNull)
        if (old == null || clockBase?.size != 2 || clockBase[0] != boot || kotlin.math.abs(offset - clockBase[1]) >= CLOCK_JUMP_MS)
            edit.putString(KEY_CLOCK, "$boot,$offset")
        markEnd(edit, old, snapshot)
        rememberLeftAttempts(edit, old, snapshot)
        if (completionId != null) edit.putString(KEY_RECEIPTS, receiptList(snapshot.sessionId, completionId))
        if (awayIds.isNotEmpty()) edit.putString(KEY_RECEIPTS, receiptList(snapshot.sessionId, *awayIds.toTypedArray()))
        if (awaySeq != null) edit.putString(KEY_AWAY, "${snapshot.sessionId},$awaySeq")
        if (watchCommand != null) {
            edit.putString(KEY_WATCH_CONTROLS, controlReceipts(watchCommand, requireNotNull(watchAck)))
            if (watchCommand.action == WatchWorkoutAction.START_PREPARED) edit.remove(KEY_PREPARED)
            if (editOrder != null) edit.putString(KEY_EDIT_ORDER, editOrder)
        }
        if (previous != null && previous.sessionId != snapshot.sessionId) edit.putString(KEY_CLOSED_SESSIONS, closedList(previous.sessionId))
        val revisions = JSONObject()
        snapshot.plannedSets.forEach { set ->
            // Deleting or adding an earlier set moves this one; its corrections move along, or an older count would pass as current.
            val previousSet = old?.plannedSets?.singleOrNull {
                it.setId == set.setId && it.attemptId == set.attemptId && it.exerciseId == set.exerciseId &&
                    (set.setId.isNotBlank() || it.setIndex == set.setIndex)
            }
            val before = previousSet?.let(::manualRevision) ?: 0L
            val changed = previousSet != null && previousSet.unilateral != set.unilateral || set.repSource == SetRepSource.MANUAL && set.performedReps != null &&
                (previousSet?.repSource != SetRepSource.MANUAL || previousSet.performedReps != set.performedReps)
            revisions.put(revisionKey(set), before + if (changed) 1 else 0)
        }
        edit.putString(KEY_MANUAL_REVISIONS, revisions.toString())
        if (watchCommand == null && old != null) {
            val edits = weightEdits(snapshot.sessionId)
            var typed = false
            snapshot.plannedSets.forEach { set ->
                val before = old.plannedSets.singleOrNull { set.setId.isNotBlank() && it.setId == set.setId && it.attemptId == set.attemptId }
                if (before != null && before.weightKg != set.weightKg) {
                    edits.put("${set.setId}:${set.attemptId}", "$boot,${SystemClock.elapsedRealtime()}"); typed = true
                }
            }
            if (typed) edit.putString(KEY_WEIGHT_EDITS, edits.toString())
        }
        if (manualCommand != null) {
            // A late completion can belong to the attempt before the phone renewed this set.
            val set = SetIdentity.resolve(snapshot, manualCommand.exerciseId, manualCommand.setIndex, manualCommand.setId, manualCommand.attemptId)
                ?: snapshot.plannedSets.single { it.setId == manualCommand.setId && it.exerciseId == manualCommand.exerciseId }
            val ack = ManualSetAck(manualCommand.commandId, snapshot.sessionId, set.setId, manualCommand.attemptId,
                ManualSetStatus.APPLIED, revisions.getLong(revisionKey(set)), set.performedReps)
            val oldReceipts = JSONArray(prefs.getString(KEY_MANUAL_RECEIPTS, "[]")!!)
            val receipts = JSONArray()
            for (index in maxOf(0, oldReceipts.length() - 255) until oldReceipts.length()) receipts.put(oldReceipts.getJSONObject(index))
            receipts.put(JSONObject().put("id", manualCommand.commandId).put("fingerprint", fingerprint(manualCommand))
                .put("ack", ack.encode(0, 0)))
            edit.putString(KEY_MANUAL_RECEIPTS, receipts.toString())
        }
        val activityChanged = old == null || old.performedReps != snapshot.performedReps || old.paused != snapshot.paused ||
            plannedSignature(old) != plannedSignature(snapshot)
        return edit.commit().also {
            if (it) {
                observedRevision = revision
                val now = System.currentTimeMillis()
                runCatching { WorkoutTimeStore(context).record(snapshot, now) }
                if (activityChanged) runCatching { WorkoutIdleReminder.markActivity(context, snapshot.sessionId) }
            }
        }
    }

    /** Edits and completions change the plan; a clock move or an automatic rest transition does not. */
    private fun plannedSignature(snapshot: WorkoutSnapshot?) = snapshot?.plannedSets?.map {
        it.copy(workingStartedAtMs = 0, unilateral = it.unilateral?.copy(otherStartedAtMs = 0))
    }

    /** The newest wrist edit applied to each set's count and weight in this session. */
    private fun editOrder(sessionId: String): JSONObject = prefs.getString(KEY_EDIT_ORDER, null)
        ?.let { runCatching { JSONObject(it) }.getOrNull() }?.takeIf { it.optString("session") == sessionId } ?: JSONObject().put("session", sessionId)

    /** When each set's weight was last changed on the phone, on the phone's own clock. */
    private fun weightEdits(sessionId: String): JSONObject = prefs.getString(KEY_WEIGHT_EDITS, null)
        ?.let { runCatching { JSONObject(it) }.getOrNull() }?.takeIf { it.optString("session") == sessionId } ?: JSONObject().put("session", sessionId)

    /**
     * Whether the phone's weight was typed after the watch's [ageMs] old edit. A watch that does not say how old its edit is
     * (an older app, or one restarted since) keeps the earlier behaviour, except on a finished set the phone retyped.
     */
    private fun phoneWeightIsNewer(sessionId: String, set: PlannedSetSnapshot, ageMs: Long?, finished: Boolean): Boolean {
        val typed = weightEdits(sessionId).optString("${set.setId}:${set.attemptId}").split(',').mapNotNull(String::toLongOrNull)
        if (typed.size != 2) return false
        if (ageMs == null) return finished
        val now = SystemClock.elapsedRealtime()
        return if (typed[0] == clock().first) now - ageMs < typed[1] else ageMs >= now
    }

    private fun revisionKey(set: PlannedSetSnapshot) = SetIdentity.key(set.exerciseId, set.setIndex, set.setId, set.attemptId)

    private fun manualRevision(set: PlannedSetSnapshot): Long = JSONObject(prefs.getString(KEY_MANUAL_REVISIONS, "{}")!!)
        .optLong(revisionKey(set), if (set.repSource == SetRepSource.MANUAL && set.performedReps != null) 1L else 0L)

    private fun fingerprint(command: ManualSetCommand): String = MessageDigest.getInstance("SHA-256")
        .digest(WireCodec.encode(command.toEnvelope(0, 0)).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun controlFingerprint(command: WatchWorkoutControl) = SensorCaptureFormat.sha256(command.encode().toByteArray())
    private fun controlReceipts(command: WatchWorkoutControl, ack: WatchWorkoutControlAck): String {
        val old = JSONArray(prefs.getString(KEY_WATCH_CONTROLS, "[]")!!)
        val rows = JSONArray()
        for (index in maxOf(0, old.length() - 255) until old.length()) rows.put(old.getJSONObject(index))
        rows.put(JSONObject().put("id", command.commandId).put("fingerprint", controlFingerprint(command)).put("ack", ack.encode()))
        return rows.toString()
    }

    companion object {
        private val lock = WorkoutRuntimeLock.monitor
        private var clockMovedFor: String? = null
        private const val KEY_CLOCK = "clockBase"
        private const val KEY_REST_RING_MS = "restRingMs"
        private const val KEY_WEIGHT_EDITS = "phoneWeightEdits"
        private const val CLOCK_JUMP_MS = 2_000L
        internal const val PREFS_NAME = "workout-session"
        internal const val KEY_ACTIVE_SNAPSHOT = "activeSnapshot"
        private const val KEY_REVISION = "revision"
        private const val KEY_END = "workoutEnd"
        private const val KEY_RECEIPTS = "completionReceipts"
        private const val KEY_AWAY = "watchAwaySeq"
        private const val KEY_LEFT = "leftAttempts"
        private const val LEFT_COUNT_SLACK_MS = 5_000L
        private const val KEY_CLOSED_SESSIONS = "closedSessions"
        private const val KEY_MANUAL_REVISIONS = "manualRevisions"
        private const val KEY_MANUAL_RECEIPTS = "manualReceipts"
        private const val KEY_EDIT_ORDER = "watchEditOrder"
        private const val KEY_PREPARED = "watchPreparedWorkout"
        private const val KEY_WATCH_CONTROLS = "watchControlReceipts"
    }
}
