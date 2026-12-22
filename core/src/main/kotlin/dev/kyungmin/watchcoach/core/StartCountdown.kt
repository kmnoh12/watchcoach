package dev.kyungmin.watchcoach.core

/**
 * The seconds to get ready between pressing start and the first set. It runs as a rest that follows no set, so the
 * phone and the watch count down to the same moment and skip, pause and +/-10 s work as in any rest.
 */
object StartCountdown {
    const val SECONDS = 10

    fun begin(snapshot: WorkoutSnapshot, nowMs: Long): WorkoutSnapshot =
        snapshot.copy(phase = WorkoutPhase.RESTING, restEndAtMs = nowMs + SECONDS * 1_000L)

    fun isRunning(snapshot: WorkoutSnapshot): Boolean = snapshot.lastCompletedSetKey == null &&
        (snapshot.phase == WorkoutPhase.RESTING || snapshot.pausedRestRemainingMs > 0L)
}
