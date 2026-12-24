package dev.kyungmin.watchcoach.core

/** Total workout time rules shared by finishing, recovery and tests. */
object WorkoutElapsed {
    /** Active (unpaused) workout time from start until [atMs]. */
    fun activeMsAt(snapshot: WorkoutSnapshot, atMs: Long): Long {
        val elapsed = (atMs - snapshot.startedAtMs).coerceAtLeast(0L)
        val ongoingPause = if (snapshot.paused && snapshot.pausedSinceMs > 0L) (atMs - snapshot.pausedSinceMs).coerceAtLeast(0L) else 0L
        return (elapsed - snapshot.totalPausedMs - ongoingPause).coerceAtLeast(0L)
    }

    /** Active time at the last completed set, or null when none was recorded (old sessions or no completed set). */
    fun lastCompletedActiveMs(snapshot: WorkoutSnapshot): Long? =
        snapshot.plannedSets.filter { it.completed && it.completedActiveMs >= 0L }.maxOfOrNull { it.completedActiveMs }

    /** Whole minutes for a finished workout; falls back to the caller's current finish-time value when unknown. */
    fun finishMinutes(snapshot: WorkoutSnapshot, fallbackActiveMs: Long): Int =
        ((lastCompletedActiveMs(snapshot) ?: fallbackActiveMs).coerceAtLeast(0L) / 60_000L).toInt()
}
