package dev.kyungmin.watchcoach.wear

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.util.Log
import dev.kyungmin.watchcoach.core.AwayEntry
import dev.kyungmin.watchcoach.core.AwayPhase
import dev.kyungmin.watchcoach.core.AwayReport
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.ManualSetCommand
import dev.kyungmin.watchcoach.core.ManualSetOperation
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.SetClock
import dev.kyungmin.watchcoach.core.SetCompletionEvent
import dev.kyungmin.watchcoach.core.SetCompletionResult
import dev.kyungmin.watchcoach.core.SetRepSource
import dev.kyungmin.watchcoach.core.Supersets
import dev.kyungmin.watchcoach.core.TrackingMode
import dev.kyungmin.watchcoach.core.UnilateralAction
import dev.kyungmin.watchcoach.core.UnilateralExercises
import dev.kyungmin.watchcoach.core.UnilateralFirstSidePolicy
import dev.kyungmin.watchcoach.core.UnilateralProgress
import dev.kyungmin.watchcoach.core.UnilateralSetReducer
import dev.kyungmin.watchcoach.core.UnilateralStage
import dev.kyungmin.watchcoach.core.WatchPlan
import dev.kyungmin.watchcoach.core.WatchWorkoutAction
import dev.kyungmin.watchcoach.core.WatchWorkoutControl
import dev.kyungmin.watchcoach.core.WearSync
import dev.kyungmin.watchcoach.core.WeightUnit
import dev.kyungmin.watchcoach.core.WorkoutPhase
import dev.kyungmin.watchcoach.core.WorkoutSessionReducer
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import java.io.IOException
import java.util.UUID

internal data class WearAwayState(
    val sessionId: String,
    val exerciseId: String,
    val exerciseName: String,
    val setIndex: Int,
    val setId: String,
    val attemptId: String,
    val targetReps: Int,
    val weightKg: Double?,
    val restSeconds: Int,
    val running: Boolean,
    val resting: Boolean,
    val paused: Boolean,
    val pausedRestRemainingMs: Long,
    val restEndAtMs: Long,
    val mySeq: Long,
    val reps: Int,
    val repAdjustment: Int,
    val doneReps: Int,
    val lastRepAtMs: Long,
    val firstSideActiveMs: Long,
    val unilateralProgress: UnilateralProgress?,
    val trackingMode: TrackingMode,
    val calibrationActive: Boolean,
    val flushingMotion: Boolean,
    val hasCaptureRecoveryError: Boolean,
    val serviceDestroyed: Boolean,
    val holdExercise: Boolean,
    val setClockTimedOut: Boolean,
    val setCueKey: String,
    val shownCount: Int,
    val setClockStartMs: Long,
)

internal interface WearAwayHost {
    val away: AwayWorkout
    val manualOutbox: ManualSetOutbox
    val workoutControls: WatchWorkoutOutbox
    var pendingCompletion: String?
    fun snapshot(): WearAwayState
    fun onAwayCaughtUp(intent: Intent)
    fun markPhoneAlive()
    fun acknowledgeCommand(intent: Intent, status: String)
    fun replayCompletion()
    fun resetCompletionBackoff()
    fun checkpoint(): Boolean
    fun broadcastStateForce()
    fun holdRestWakeForSetStart()
    fun runtimeFailure(boundary: String, error: Throwable)
    fun pauseSession()
    fun resumeSession()
    fun adjustSetClock(deltaSeconds: Int)
    fun applyOwnStep(type: String, intent: Intent)
    fun completeCountedSet()
}

/**
 * Coordinates standalone workout progression while the phone is out of reach,
 * keeping completed sets, edits, and unilateral transitions ready for reconciliation.
 */
internal class WearAwayCoordinator(
    private val context: Context,
    private val handler: Handler,
    private val host: WearAwayHost,
) {
    /** Its signal stopped; false right after a start, when nothing is known yet. */
    var phoneLost = false

    /** A step the watch takes itself must not pass for a sign of the phone. */
    var ownStep = false

    var setEndedAtMs = 0L
    var setEndedKey = ""

    private val awayCheck: Runnable = Runnable {
        if (!host.snapshot().serviceDestroyed) {
            try {
                goOnAlone()
            } catch (error: Exception) {
                host.runtimeFailure("away", error)
            }
        }
    }

    fun cancelChecks() {
        handler.removeCallbacks(awayCheck)
    }

    fun tickFromWatchdog() {
        if (host.away.active || phoneLost) awayCheck.run()
    }

    fun goesOnAlone(sessionId: String): Boolean =
        host.away.active || phoneLost && host.away.plan(sessionId) != null

    fun runOwnStep(flag: Boolean, block: () -> Unit) {
        ownStep = flag
        try {
            block()
        } finally {
            ownStep = false
        }
    }

    /**
     * Checks an incoming phone command while away mode is active.
     * Returns true if the command was deferred with WAITING_COMPLETION and caller should return early.
     */
    fun handleIncomingFollowsPhone(intent: Intent?, type: String?): Boolean {
        val s = host.snapshot()
        if (!host.away.active || intent == null || type !in FOLLOWS_PHONE || intent.getStringExtra("session") != s.sessionId) {
            return false
        }
        host.markPhoneAlive()
        if (!host.away.caughtUp(s.sessionId, countingAway(s))) {
            // The phone has everything and is at another set. One that waits here for a tap, or that nobody is doing
            // any more, would keep it out forever: it ends as counted.
            if (host.away.caughtUp(s.sessionId, false) && (!s.running ||
                    System.currentTimeMillis() - maxOf(host.away.steppedAtMs, s.lastRepAtMs) > ABANDONED_SET_MS)
            ) {
                endWaitingSet()
            }
            // Sent before the phone knew what was done here: it would take the watch back.
            host.acknowledgeCommand(intent, "WAITING_COMPLETION")
            host.replayCompletion()
            return true
        }
        host.onAwayCaughtUp(intent)
        return false
    }

    fun noteSetEnded() {
        val s = host.snapshot()
        setEndedAtMs = System.currentTimeMillis()
        setEndedKey = s.setCueKey
        if (s.unilateralProgress == null) host.away.markDone(s.sessionId, s.setId, s.attemptId, done = true)
    }

    /** The next word is the phone's. When it is known to be away, or stays silent, the watch follows the plan it holds. */
    fun expectPhone() {
        val s = host.snapshot()
        if (s.sessionId.isBlank() || s.calibrationActive || !host.away.active && host.away.plan(s.sessionId) == null) return
        handler.removeCallbacks(awayCheck)
        host.holdRestWakeForSetStart()
        handler.postDelayed(awayCheck, if (host.away.active || phoneLost) 0L else PHONE_ANSWER_MS)
    }

    /** Reps already counted (or the first arm done) in the open set: it is finished before the phone may lead elsewhere. */
    fun countingAway(s: WearAwayState = host.snapshot()): Boolean =
        s.unilateralProgress?.holdsRest == true || (s.running || s.paused && s.pausedRestRemainingMs == 0L) && s.shownCount > 0

    fun phoneNow(atMs: Long = System.currentTimeMillis()): Long = PhoneClock(context).toPhone(atMs)

    fun awayPosition(): AwayReport {
        val s = host.snapshot()
        val phase = when {
            s.resting || s.paused && s.pausedRestRemainingMs > 0L -> AwayPhase.RESTING
            s.paused -> AwayPhase.PAUSED
            s.running || s.unilateralProgress?.holdsRest == true -> AwayPhase.WORKING
            else -> AwayPhase.WAITING
        }
        val open = phase == AwayPhase.WORKING || phase == AwayPhase.PAUSED
        return AwayReport(
            s.sessionId,
            0,
            s.setId,
            s.attemptId,
            phase,
            restEndAtMs = if (s.resting) PhoneClock(context).toPhone(s.restEndAtMs) else 0,
            pausedRestRemainingMs = s.pausedRestRemainingMs,
            reps = if (open) s.shownCount else 0,
            unilateral = s.unilateralProgress.takeIf { open },
            startedAtMs = if (open) s.setClockStartMs else 0,
            watchRestSeq = s.mySeq,
        )
    }

    /** The plan with this set open, as it is shown here; a set the plan no longer has stands by itself. */
    fun standing(s: WearAwayState = host.snapshot()): WorkoutSnapshot {
        val planned = host.away.at(s.sessionId, s.setId, s.attemptId) ?: WorkoutSnapshot(
            sessionId = s.sessionId,
            routineId = "away",
            exerciseIndex = 0,
            setIndex = s.setIndex,
            plannedSets = listOf(
                PlannedSetSnapshot(
                    0,
                    s.exerciseId,
                    s.setIndex,
                    s.targetReps,
                    s.weightKg,
                    false,
                    exerciseName = s.exerciseName,
                    restSeconds = s.restSeconds,
                    setId = s.setId,
                    attemptId = s.attemptId,
                    identityRequired = true,
                ),
            ),
            performedReps = emptyMap(),
            phase = WorkoutPhase.WORKING,
            restEndAtMs = 0,
            pausedRestRemainingMs = 0,
            paused = false,
            startedAtMs = 1,
            pausedSinceMs = 0,
            totalPausedMs = 0,
            lastSequence = 0,
            lastCompletedSetKey = null,
            captureStates = emptyMap(),
        )
        val started = s.setClockStartMs
        return planned.copy(
            plannedSets = planned.plannedSets.map {
                if (it.setId != s.setId) it
                else it.copy(
                    targetReps = s.targetReps,
                    weightKg = s.weightKg,
                    unilateral = s.unilateralProgress ?: it.unilateral,
                    workingStartedAtMs = started,
                )
            },
        )
    }

    fun goOnAlone() {
        handler.removeCallbacks(awayCheck)
        val s = host.snapshot()
        if (s.sessionId.isBlank() || s.flushingMotion || s.hasCaptureRecoveryError || s.calibrationActive) return
        val between = !s.running && !s.resting && !s.paused && s.unilateralProgress?.holdsRest != true
        val requests = host.workoutControls.unanswered(s.sessionId)
        // While the other arm works, a count still waiting for its answer is the first arm's, which the phone already has.
        val firstArmStored = s.unilateralProgress?.holdsRest == true
        val sent = host.pendingCompletion?.let(WearSync::parse)?.takeIf { it.getOrNull(1) == s.sessionId }
        val thisSet = sent?.takeIf { it.getOrNull(17) == s.setId && it.getOrNull(18) == s.attemptId }
        val finished = thisSet?.takeUnless { firstArmStored }
        val typedHere = host.manualOutbox.pending().firstOrNull {
            it.sessionId == s.sessionId && it.setId == s.setId && it.attemptId == s.attemptId
        }
        val typed = typedHere?.takeUnless { firstArmStored }
        val clockOut = s.setClockTimedOut
        // Ended here and answered: only when the phone is really gone does nothing more come from it.
        val answered = between && finished == null && typed == null && setEndedKey.isNotEmpty() && setEndedKey == s.setCueKey
        val waiting = between && s.setId.isNotBlank() && (!answered || host.away.active || phoneLost) ||
            finished != null || typed != null || clockOut ||
            requests.any { host.away.active || it.first.action !in WRIST_EDITS }
        if (!waiting) return
        if (!host.away.active) {
            if (host.away.at(s.sessionId, s.setId, s.attemptId) == null) return // Nothing to follow: wait for the phone, as without a plan.
            Log.i(TAG, "phone silent, going on alone session=${s.sessionId} set=${s.setIndex}")
            host.away.begin()
        }
        if (sent != null && thisSet == null) {
            keepUndelivered(sent)
            host.pendingCompletion = null
        }
        if (firstArmStored) {
            host.pendingCompletion = null
            typedHere?.let { check(host.manualOutbox.remove(it.commandId)) }
        }
        host.manualOutbox.pending()
            .filter { it.sessionId == s.sessionId && (it.setId != s.setId || it.attemptId != s.attemptId) }
            .forEach { keepTyped(s.sessionId, it) }
        requests.forEach { (request, ageMs) -> keepEdit(s.sessionId, request, ageMs) }
        when {
            typed != null -> {
                val corrects = typed.operation == ManualSetOperation.EDIT
                val typedAt = phoneNow(setEndedAt(s.setCueKey))
                if (corrects) keepCorrection(s.sessionId, typed, typedAt)
                finishSetAlone(typed.commandId, typed.performedReps, SetRepSource.MANUAL, typedAt)
                check(host.manualOutbox.remove(typed.commandId))
            }
            finished != null -> finishSetAlone(
                finished[16],
                finished[5].toInt(),
                SetRepSource.WATCH,
                finished[11].toLong(),
                finished.getOrNull(19)?.toLongOrNull(),
            )
            clockOut -> {
                setEndedAtMs = System.currentTimeMillis()
                finishSetAlone(
                    UUID.randomUUID().toString(),
                    if (s.unilateralProgress != null) null else s.targetReps,
                    SetRepSource.ESTIMATED,
                    phoneNow(),
                )
            }
            requests.any { it.first.action !in WRIST_EDITS && it.first.setId == s.setId && it.first.attemptId == s.attemptId } ->
                requests.filter { it.first.action !in WRIST_EDITS && it.first.setId == s.setId && it.first.attemptId == s.attemptId }
                    .take(1)
                    .forEach { (request, ageMs) -> carryOut(request, ageMs ?: 0L) }
            answered -> finishSetAlone(
                "ended-${s.attemptId}",
                s.doneReps.takeIf { it >= 0 } ?: s.reps,
                SetRepSource.WATCH,
                phoneNow(setEndedAt(s.setCueKey)),
                s.firstSideActiveMs.takeIf { it > 0 },
            )
            between && s.setId.isNotBlank() -> startNextAlone(skip = false)
        }
        if (requests.isNotEmpty()) {
            host.away.step()
            check(host.checkpoint())
            check(host.workoutControls.remove(requests.map { it.first.commandId }.toSet()))
        }
        host.resetCompletionBackoff()
        host.replayCompletion()
        host.broadcastStateForce()
    }

    private fun setEndedAt(cueKey: String): Long =
        System.currentTimeMillis().let { now -> setEndedAtMs.takeIf { it in 1..now && setEndedKey == cueKey } ?: now }

    /** Out of the ordinary order: a count of an earlier set the phone has not confirmed. */
    private fun keepUndelivered(sent: List<String>) {
        val reps = sent[5].toInt()
        val arm = UnilateralExercises.initial(sent[2])?.recorded(reps, SetRepSource.WATCH, null)
        if (sent.getOrNull(17).isNullOrBlank()) return
        host.away.keep(
            sent[1],
            AwayEntry.Done(
                sent[16],
                sent[17],
                sent[18],
                sent[11].toLong(),
                sent[2],
                sent[4].toInt(),
                reps,
                SetRepSource.WATCH,
                arm,
                null,
                null,
            ),
        )
    }

    /** A count typed for an earlier set that the phone has not confirmed. */
    private fun keepTyped(sessionId: String, typed: ManualSetCommand) {
        val at = phoneNow()
        val manual = SetRepSource.MANUAL
        if (typed.operation == ManualSetOperation.EDIT) keepCorrection(sessionId, typed, at)
        else host.away.keep(
            sessionId,
            AwayEntry.Done(
                typed.commandId,
                typed.setId,
                typed.attemptId,
                at,
                typed.exerciseId,
                typed.setIndex,
                typed.performedReps,
                manual,
                UnilateralExercises.initial(typed.exerciseId)?.recorded(typed.performedReps, manual, null),
                null,
                null,
            ),
        )
        check(host.checkpoint())
        check(host.manualOutbox.remove(typed.commandId))
    }

    /** The phone already has this set as finished: only its count changes. */
    private fun keepCorrection(sessionId: String, typed: ManualSetCommand, atMs: Long) = host.away.keep(
        sessionId,
        AwayEntry.Edit("${typed.commandId}-edit", typed.setId, typed.attemptId, atMs, true, typed.performedReps, null),
    )

    private fun keepEdit(sessionId: String, request: WatchWorkoutControl, ageMs: Long?) {
        if (request.action != WatchWorkoutAction.EDIT_SET) return
        val previous = request.which == "PREVIOUS"
        val set = if (previous) request.editSetId ?: return else request.setId
        val attempt = if (previous) request.editAttemptId ?: return else request.attemptId
        host.away.keep(
            sessionId,
            AwayEntry.Edit(
                request.commandId,
                set,
                attempt,
                phoneNow(System.currentTimeMillis() - (ageMs ?: 0L)),
                previous,
                request.reps.takeIf { it >= 0 },
                request.weightKg,
            ),
        )
    }

    /** A tap the phone would have carried out. */
    private fun carryOut(request: WatchWorkoutControl, ageMs: Long) {
        val s = host.snapshot()
        val tappedAt = System.currentTimeMillis() - ageMs
        val pausedSet = s.paused && s.pausedRestRemainingMs == 0L
        fun own(step: () -> Unit) {
            runOwnStep(true, step)
            host.away.step()
        }
        when (request.action) {
            WatchWorkoutAction.NEXT_SET -> if (s.resting || s.paused && !pausedSet) startNextAlone(skip = true)
            WatchWorkoutAction.COMPLETE_MANUAL_SET -> if (s.running && s.trackingMode == TrackingMode.MANUAL_REQUIRED) {
                setEndedAtMs = tappedAt
                setEndedKey = s.setCueKey
                finishSetAlone(
                    request.commandId,
                    if (s.holdExercise) 0 else s.targetReps,
                    if (s.holdExercise) SetRepSource.MANUAL else SetRepSource.ESTIMATED,
                    phoneNow(tappedAt),
                )
            }
            WatchWorkoutAction.START_OTHER_SIDE, WatchWorkoutAction.FINISH_WATCH_SIDE_ONLY,
            WatchWorkoutAction.COMPLETE_OTHER_SIDE -> if (s.unilateralProgress?.holdsRest == true && !s.paused) {
                setEndedAtMs = tappedAt
                setEndedKey = s.setCueKey
                val current = standing(s)
                afterSetAlone(
                    current,
                    UnilateralSetReducer.apply(
                        current,
                        s.sessionId,
                        s.setId,
                        s.attemptId,
                        UnilateralAction.valueOf(request.action.name),
                        phoneNow(tappedAt),
                        request.reps.takeIf { it >= 0 },
                    ),
                    request.commandId,
                    phoneNow(tappedAt),
                )
            }
            WatchWorkoutAction.WORKOUT_PAUSE -> if (s.running) own { host.pauseSession() }
            WatchWorkoutAction.WORKOUT_RESUME -> if (pausedSet) own { host.resumeSession() }
            WatchWorkoutAction.SET_ADJUST -> host.adjustSetClock(request.deltaSeconds ?: 0)
            else -> Unit
        }
    }

    /** Null [reps] on the other arm means the same count as the first. */
    private fun finishSetAlone(id: String, reps: Int?, source: SetRepSource, countedAtMs: Long, firstSideMs: Long? = null) {
        val s = host.snapshot()
        val current = standing(s)
        val set = requireNotNull(WorkoutSessionReducer.nextPendingSet(current))
        val endedAt = phoneNow(setEndedAt(s.setCueKey))
        val result = if (set.unilateral?.stage == UnilateralStage.OTHER_SIDE_WORKING) {
            UnilateralSetReducer.apply(current, s.sessionId, s.setId, s.attemptId, UnilateralAction.COMPLETE_OTHER_SIDE, endedAt, reps)
        } else {
            WorkoutSessionReducer.completeSet(
                current,
                SetCompletionEvent(
                    s.sessionId,
                    set.exerciseId,
                    set.setIndex,
                    requireNotNull(reps),
                    endedAt + Supersets.restSeconds(current, set) * 1_000L,
                    0,
                    source,
                    s.setId,
                    s.attemptId,
                    firstSideDurationMs = firstSideMs,
                    completedAtMs = endedAt,
                ),
                host.away.plan(s.sessionId)?.policy ?: UnilateralFirstSidePolicy.BOTH_SIDES,
            )
        }
        afterSetAlone(current, result, id, countedAtMs)
    }

    private fun afterSetAlone(before: WorkoutSnapshot, result: SetCompletionResult, id: String, countedAtMs: Long) {
        val s = host.snapshot()
        check(result is SetCompletionResult.Applied) {
            "Set not finished alone: ${(result as? SetCompletionResult.Rejected)?.reason}"
        }
        val set = result.snapshot.plannedSets.single { it.setId == s.setId }
        if (!set.completed) {
            host.pendingCompletion = null // Its count is now the first arm's, saved together with it below.
            takeOwnStep("SYNC", bound(s.sessionId, WearSync.workoutCommand(result.snapshot, "SYNC", null, phoneNow(), autoFinish(s.sessionId)), s.setId))
            return
        }
        val undelivered = host.pendingCompletion
        host.away.keep(s.sessionId, doneEntry(id, set, countedAtMs))
        host.pendingCompletion = null
        if (!host.checkpoint()) {
            host.pendingCompletion = undelivered
            throw IOException("Finished set could not be kept")
        }
        host.away.markDone(s.sessionId, s.setId, s.attemptId, done = true)
        val rest = Supersets.restSeconds(before, before.plannedSets.single { it.setId == s.setId })
        val command = WearSync.withLastSetIdentity(WearSync.workoutCommand(result.snapshot, "REST", rest, phoneNow()), set.setId, set.attemptId)
        val shown = set.performedReps?.let { (it + if (set.repSource == SetRepSource.WATCH) s.repAdjustment else 0).coerceIn(0, 9_999) }
        val valued = if (shown == null) command else WearSync.withLastSetWeight(WearSync.withLastSetReps(command, shown), set.weightKg)
        takeOwnStep("REST", withUnits(s.sessionId, valued, set.exerciseId))
    }

    private fun doneEntry(id: String, set: PlannedSetSnapshot, countedAtMs: Long) = AwayEntry.Done(
        id,
        set.setId,
        set.attemptId,
        countedAtMs,
        set.exerciseId,
        set.setIndex,
        set.performedReps,
        set.repSource,
        set.unilateral,
        set.durationSeconds,
        set.completedDurationMs,
    )

    private fun startNextAlone(skip: Boolean) {
        val s = host.snapshot()
        if (host.away.at(s.sessionId, s.setId, s.attemptId) == null) return // Removed from the plan meanwhile; the phone says what is next.
        val ready = SetClock.prepare(standing(s), null, phoneNow(), autoFinish(s.sessionId))
        val command = withUnits(s.sessionId, bound(s.sessionId, WearSync.workoutCommand(ready, "SET", null, phoneNow(), autoFinish(s.sessionId)), s.setId), null)
        takeOwnStep("SET", if (skip) WearSync.withRestSkipped(command) else command)
    }

    private fun autoFinish(sessionId: String): Boolean = host.away.plan(sessionId)?.manualAutoFinish ?: true

    private fun bound(sessionId: String, command: String, setId: String): String {
        val encoded = host.away.plan(sessionId)?.bindings?.get(setId) ?: return command
        val fields = WearSync.parse(command).toMutableList()
        val machine = dev.kyungmin.watchcoach.core.CardioMachine.fromId(fields.getOrNull(3).orEmpty())
        if (machine != null) {
            val settings = runCatching { dev.kyungmin.watchcoach.core.CardioSettings.decode(encoded) }.getOrNull()
            if (settings?.machine == machine) {
                while (fields.size <= 40) fields.add("")
                fields[40] = encoded
                return fields.joinToString("|")
            }
        }
        val binding = encoded.split('|').takeIf { it.size == 5 } ?: return command
        binding.forEachIndexed { i, value -> fields[17 + i] = value }
        return fields.joinToString("|")
    }

    private fun withUnits(sessionId: String, command: String, previousExercise: String?): String {
        val pounds = host.away.plan(sessionId)?.poundExercises.orEmpty()
        fun unit(exercise: String?) = if (exercise in pounds) WeightUnit.LB else WeightUnit.KG
        val target = WearSync.parse(command)[3]
        val targetUnit = unit(target)
        val weighted = WearSync.withWeightUnits(command, targetUnit, unit(previousExercise))
        return if (WatchPlan.TREADMILL_MILES in pounds && targetUnit == WeightUnit.LB &&
            CardioMachine.fromId(target)?.treadmill == true)
            WearSync.withTreadmillMiles(weighted) else weighted
    }

    /** The same command the phone would have sent, applied without its number or an answer. */
    private fun takeOwnStep(type: String, command: String) {
        val intent = WearCommandService.commandIntent(context, type, WearSync.parse(command))
        host.away.step()
        runOwnStep(true) { host.applyOwnStep(type, intent) }
        check(host.checkpoint()) { "Own step could not be saved" }
    }

    private fun endWaitingSet() {
        val s = host.snapshot()
        if (s.unilateralProgress?.holdsRest != true) {
            host.completeCountedSet()
            return
        }
        val current = standing(s)
        val at = phoneNow()
        afterSetAlone(
            current,
            UnilateralSetReducer.apply(current, s.sessionId, s.setId, s.attemptId, UnilateralAction.FINISH_WATCH_SIDE_ONLY, at),
            UUID.randomUUID().toString(),
            at,
        )
    }

    /** The phone ended or replaced this workout: what was done alone stays kept for it, also a first arm without the other. */
    fun closeAway() {
        if (!host.away.active) return
        val s = host.snapshot()
        if (s.unilateralProgress?.holdsRest == true) {
            val current = standing(s)
            val result = UnilateralSetReducer.apply(current, s.sessionId, s.setId, s.attemptId, UnilateralAction.FINISH_WATCH_SIDE_ONLY, phoneNow())
            if (result is SetCompletionResult.Applied) {
                host.away.keep(
                    s.sessionId,
                    doneEntry(UUID.randomUUID().toString(), result.snapshot.plannedSets.single { it.setId == s.setId }, phoneNow(setEndedAt(s.setCueKey))),
                )
            }
        }
        host.pendingCompletion?.let(WearSync::parse)?.takeIf { it.getOrNull(1) == s.sessionId && !it.getOrNull(17).isNullOrBlank() }?.let {
            keepUndelivered(it)
            host.pendingCompletion = null
        }
        host.away.end()
    }

    companion object {
        private const val TAG = "WatchCoachCapture"
        val FOLLOWS_PHONE = setOf("START", "SET", "REST", "SYNC", "PAUSE", "RESUME")
        /** A phone in reach answers within a second and sends again after three. */
        private const val PHONE_ANSWER_MS = 5_000L
        /** Far longer than the quiet that ends a set by itself. */
        private const val ABANDONED_SET_MS = 30_000L
        /** Changes the wrist shows at once; they never keep it waiting. */
        private val WRIST_EDITS = setOf(
            WatchWorkoutAction.EDIT_SET,
            WatchWorkoutAction.REST_ADJUST,
            WatchWorkoutAction.REST_PAUSE,
            WatchWorkoutAction.REST_RESUME,
        )
    }
}
