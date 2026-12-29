package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.WorkoutPhase

/** Tracks the visible 3·2·1 countdown. The service owns the final cue. */
internal class PhoneRestCueTracker {
    private var restKey: String = ""
    private var lastSecond: Int = -1

    fun reset() {
        restKey = ""
        lastSecond = -1
    }

    fun onRestState(
        sessionId: String,
        completedSetKey: String?,
        phase: WorkoutPhase,
        paused: Boolean,
        restEndAtMs: Long,
    ) {
        if (paused) return
        if (restEndAtMs <= 0L || phase != WorkoutPhase.RESTING) {
            reset()
            return
        }
        val nextKey = "$sessionId|${completedSetKey.orEmpty()}"
        if (restKey != nextKey) lastSecond = -1
        restKey = nextKey
    }

    /**
     * Evaluates remaining time during an active rest. Always updates [lastSecond] even above 3 s
     * so extending a rest after the 3 s cue will cue at 3 s again on return.
     */
    fun tick(leftMs: Long): Int? {
        if (leftMs <= 0L) return null
        val second = ((leftMs + 999L) / 1_000L).toInt()
        if (second == lastSecond) return null
        lastSecond = second
        return second.takeIf { it in 1..3 }
    }

    /**
     * Aligns the next rest wake to the whole-second boundary of [restEndAtMs] plus slack
     * (matching WearWorkoutService), while still waking on time for [extraWakeAtMs] if earlier.
     */
    fun nextDelayMs(nowMs: Long, restEndAtMs: Long, extraWakeAtMs: Long? = null): Long {
        if (restEndAtMs <= 0L) return IDLE_TICK_MS
        val leftMs = restEndAtMs - nowMs
        if (leftMs <= 0L) return IDLE_TICK_MS
        val untilBoundary = (leftMs % 1_000L).takeIf { it > 0L } ?: 1_000L
        val boundaryDelay = untilBoundary + BOUNDARY_SLACK_MS
        val extraDelay = extraWakeAtMs?.takeIf { it > nowMs }?.let { it - nowMs + BOUNDARY_SLACK_MS }
        return if (extraDelay != null) minOf(boundaryDelay, extraDelay) else boundaryDelay
    }

    companion object {
        internal const val BOUNDARY_SLACK_MS = 5L
        internal const val IDLE_TICK_MS = 1_000L
    }
}
