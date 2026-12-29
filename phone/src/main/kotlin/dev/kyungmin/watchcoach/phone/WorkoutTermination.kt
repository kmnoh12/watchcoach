package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.SetClock
import dev.kyungmin.watchcoach.core.SetRepSource
import dev.kyungmin.watchcoach.core.WearSync
import dev.kyungmin.watchcoach.core.WorkoutElapsed
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import dev.kyungmin.watchcoach.core.WorkoutSessionReducer
import dev.kyungmin.watchcoach.core.WorkoutSnapshotCodec

/** Journal the chosen policy before I/O; retry it before any session restoration. */
internal class WorkoutTermination(private val context: Context) {
    private val prefs = context.getSharedPreferences("workout-termination", Context.MODE_PRIVATE)
    fun pending(): Boolean = prefs.contains("session")

    fun consumeHomeReset(): Boolean {
        val reset = prefs.getBoolean("homeReset", false)
        if (reset) {
            // A failed cleanup must not kill the launch; the flag remains for the next attempt.
            if (!prefs.edit().remove("homeReset").commit()) {
                android.util.Log.w("WatchCoachEvent", "home reset flag retained; storage write deferred")
            }
        }
        return reset
    }

    /**
     * [finalSnapshot] is the screen's state when the store refused it (the user's last edit); it is journalled
     * and recorded instead of the stored snapshot, so a refused save cannot drop that edit from the record.
     */
    fun stop(saveCompleted: Boolean = true, nowMs: Long = System.currentTimeMillis(), finalSnapshot: WorkoutSnapshot? = null): Result<Unit> = synchronized(WorkoutRuntimeLock.monitor) {
        runCatching {
            if (!pending()) {
                val snapshot = SessionStore(context).loadActive().getOrThrow() ?: return@runCatching
                val edit = prefs.edit().putString("session", snapshot.sessionId).putBoolean("homeReset", true)
                    .putBoolean("saveCompleted", saveCompleted)
                if (saveCompleted) {
                    // The screen's state has no set clocks; the store knows them.
                    val last = finalSnapshot?.takeIf { it.sessionId == snapshot.sessionId }
                        ?.let { SetClock.prepare(it, snapshot, nowMs, enabled = false) } ?: snapshot
                    // Journalled with its time, so a later retry does not lengthen the cardio.
                    val ended = WorkoutSessionReducer.completeCardioForSave(last, nowMs)
                    if (ended !== snapshot) edit.putString("snapshot", WorkoutSnapshotCodec.encode(ended))
                }
                check(edit.commit())
            } else if (!saveCompleted) {
                // A later explicit discard (including a hard exit) cancels an unfinished save.
                check(prefs.edit().putBoolean("saveCompleted", false).putBoolean("homeReset", true).commit())
            }
            finishAndClear(nowMs)
        }
    }

    /** Swiped away or stopped by the user: a running workout is dropped, one with no set left is kept. */
    fun stopRemoved(nowMs: Long = System.currentTimeMillis()): Result<Unit> = synchronized(WorkoutRuntimeLock.monitor) {
        val over = SessionStore(context).loadActive().getOrNull()?.let { snapshot ->
            WorkoutSessionReducer.nextPendingSet(snapshot) == null && snapshot.plannedSets.any { it.completed }
        } == true
        stop(saveCompleted = over, nowMs = nowMs)
    }

    fun recover(nowMs: Long = System.currentTimeMillis()): Result<Unit> = synchronized(WorkoutRuntimeLock.monitor) {
        runCatching { if (pending()) finishAndClear(nowMs) }
    }

    private fun finishAndClear(nowMs: Long) {
        val id = prefs.getString("session", null) ?: return
        val store = SessionStore(context)
        val saveCompleted = prefs.getBoolean("saveCompleted", true)
        val loaded = store.loadActive()
        val stored = loaded.getOrNull()
        val journalled = prefs.getString("snapshot", null)?.let { runCatching { WorkoutSnapshotCodec.decode(it) }.getOrNull() }
        val snapshot = journalled?.takeIf { it.sessionId == id && stored?.sessionId == id } ?: stored
        // A saved workout ends on the watch with its result screen; a dropped or empty one just stops.
        // Local discard must not depend on watch availability or outbox write success.
        val queued = runCatching {
            val done = snapshot?.takeIf { saveCompleted && it.sessionId == id && it.plannedSets.any { set -> set.completed } }
            PhoneCommandOutbox(context).enqueue(done?.let { WearSync.complete(it, mayGoOn = false) }
                ?: WearSync.command("STOP", id, "", 0, 0))
        }
        loaded.getOrThrow()
        if (snapshot?.sessionId == id) {
            if (saveCompleted) {
                val pausedMs = snapshot.totalPausedMs + WorkoutElapsed.excludedPauseMs(snapshot, nowMs)
                val activeMs = WorkoutElapsed.lastCompletedActiveMs(snapshot)
                    ?: store.endOf(id)?.activeMs(snapshot.startedAtMs, nowMs)
                    ?: (nowMs - snapshot.startedAtMs - pausedMs).coerceAtLeast(0)
                val minutes = (activeMs / 60_000)
                    .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                // The existing finished store skips empty sessions and projects only completed sets.
                val finished = FinishedWorkoutStore(context)
                val usePounds = runCatching { WorkoutUnitStore(context).poundExercises(id).isNotEmpty() }.getOrDefault(false)
                finished.finish(snapshot, snapshot.routineName.ifBlank { "운동" }, minutes, usePounds = usePounds)
                if (finished.has(id)) markRoutinePerformed(context, snapshot.routineId, snapshot.startedAtMs)
            }
            check(store.clearActive(id)) { "Failed to close stopped workout" }
        }
        if (!saveCompleted || snapshot?.plannedSets?.none { it.completed } == true) WorkoutTimeStore(context).discard(id)
        queued.getOrThrow() // Leave the journal for durable retry of the watch command if enqueue failed.
        check(prefs.edit().remove("session").remove("saveCompleted").remove("snapshot").commit())
    }
}

/**
 * Closes a finished session whose records are already saved, so the finish button never stalls.
 * The close is retried; a session that someone else already closed counts as closed. If storage still
 * refuses, the close is journalled and launch recovery finishes it from the saved records.
 * Returns false only when not even the journal could be written (the records stay saved either way).
 */
internal fun closeFinishedSession(context: Context, store: SessionStore, sessionId: String): Boolean {
    fun closedElsewhere() = store.loadActive().let { it.isSuccess && it.getOrNull()?.sessionId != sessionId }
    repeat(2) {
        if (store.clearActive(sessionId) || closedElsewhere()) return true
    }
    val termination = WorkoutTermination(context)
    termination.stop(saveCompleted = true).onFailure {
        android.util.Log.w("WatchCoachEvent", "finished session close journalled for launch recovery", it)
    }
    return termination.pending() || closedElsewhere()
}

/**
 * Lays the user's unsaved set edits ([base] -> [edited]) over the snapshot the store reloaded after a refused save.
 * Only the fields the user changed are taken, matched by set id, so a service commit that raced the save (a watch
 * completion, a rest change) is kept alongside the edit. Sets the store no longer has are left out.
 */
internal fun reapplyUnsavedSetEdits(stored: WorkoutSnapshot, base: WorkoutSnapshot, edited: WorkoutSnapshot): WorkoutSnapshot {
    val before = base.plannedSets.filter { it.setId.isNotBlank() }.associateBy { it.setId }
    val after = edited.plannedSets.filter { it.setId.isNotBlank() }.associateBy { it.setId }
    val sets = stored.plannedSets.map { s ->
        val b = before[s.setId] ?: return@map s
        val e = after[s.setId]?.takeIf { it != b } ?: return@map s
        fun <T> pick(field: (PlannedSetSnapshot) -> T): T = if (field(e) != field(b)) field(e) else field(s)
        // A count typed again with the same number is still typed: a count that arrived meanwhile does not replace it.
        val typed = e.repSource != b.repSource && e.repSource == SetRepSource.MANUAL
        val completed = pick { it.completed }
        val record = if (completed) s.cardioRecord else null
        s.copy(
            targetReps = pick { it.targetReps }, weightKg = pick { it.weightKg }, completed = completed,
            performedReps = if (typed) e.performedReps else pick { it.performedReps }, repSource = pick { it.repSource }, setType = pick { it.setType },
            restSeconds = pick { it.restSeconds }, restOverrideSeconds = pick { it.restOverrideSeconds },
            gripType = pick { it.gripType }, rpe = pick { it.rpe }, unilateral = if (typed) e.unilateral else pick { it.unilateral },
            // A completed cardio record freezes its settings (onCardioChange only edits open sets).
            cardioSettings = if (record != null) s.cardioSettings else pick { it.cardioSettings },
            cardioRecord = record,
            targetDurationSeconds = pick { it.targetDurationSeconds }, durationSeconds = pick { it.durationSeconds },
        )
    }
    if (sets == stored.plannedSets) return stored
    return stored.copy(plannedSets = sets, performedReps = sets.filter { it.completed && it.cardioSettings == null }.groupBy { it.exerciseId }
        .mapValues { (_, done) -> done.sumOf { it.performedReps ?: 0 } })
}
