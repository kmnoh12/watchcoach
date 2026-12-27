package dev.kyungmin.watchcoach.core

/** Total workout time rules shared by finishing, recovery and tests. */
object WorkoutElapsed {
    /**
     * How much of the pause running at [atMs] is left out of the workout time. A paused rest is still training
     * (it is usually just a longer rest), so only a pause outside a rest is left out.
     */
    fun excludedPauseMs(paused: Boolean, pausedSinceMs: Long, pausedRestRemainingMs: Long, atMs: Long): Long =
        if (paused && pausedRestRemainingMs <= 0L && pausedSinceMs > 0L) (atMs - pausedSinceMs).coerceAtLeast(0L) else 0L

    fun excludedPauseMs(snapshot: WorkoutSnapshot, atMs: Long): Long =
        excludedPauseMs(snapshot.paused, snapshot.pausedSinceMs, snapshot.pausedRestRemainingMs, atMs)

    /** Active (unpaused) workout time from start until [atMs]. */
    fun activeMsAt(snapshot: WorkoutSnapshot, atMs: Long): Long {
        val elapsed = (atMs - snapshot.startedAtMs).coerceAtLeast(0L)
        return (elapsed - snapshot.totalPausedMs - excludedPauseMs(snapshot, atMs)).coerceAtLeast(0L)
    }

    /** Active time at the last completed set, or null when none was recorded (old sessions or no completed set). */
    fun lastCompletedActiveMs(snapshot: WorkoutSnapshot): Long? =
        snapshot.plannedSets.filter { it.completed && it.completedActiveMs >= 0L }.maxOfOrNull { it.completedActiveMs }

    /** Whole minutes for a finished workout; falls back to the caller's current finish-time value when unknown. */
    fun finishMinutes(snapshot: WorkoutSnapshot, fallbackActiveMs: Long): Int =
        ((lastCompletedActiveMs(snapshot) ?: fallbackActiveMs).coerceAtLeast(0L) / 60_000L).toInt()
}
