package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.WorkoutPhase

/**
 * Tracks 3·2·1·0 rest cues on the phone across whole-second boundaries, +10 s extensions,
 * consecutive rests entered from watch completions, and natural expiry committed by
 * [PhoneWorkoutService] before the Activity ticker wakes.
 */
internal class PhoneRestCueTracker {
    private var restKey: String = ""
    private var lastSecond: Int = -1
    private var activeRestEndAtMs: Long = 0L
    private var skipPending: Boolean = false

    fun reset() {
        restKey = ""
        lastSecond = -1
        activeRestEndAtMs = 0L
        skipPending = false
    }

    fun markSkipped() {
        skipPending = true
    }

    /**
     * Reconciles an incoming session state transition.
     * Returns `0` when an active rest naturally expired into [WorkoutPhase.WORKING] before the
     * Activity ticker observed `0`, or `null` otherwise.
     */
    fun onRestState(
        sessionId: String,
        completedSetKey: String?,
        phase: WorkoutPhase,
        paused: Boolean,
        restEndAtMs: Long,
        nowMs: Long,
    ): Int? {
        val previousEnd = activeRestEndAtMs
        val nextKey = if (restEndAtMs > 0L && !paused && phase == WorkoutPhase.RESTING) {
            "$sessionId|${completedSetKey.orEmpty()}"
        } else ""

        if (nextKey.isNotEmpty()) {
            val isNewRest = restKey.isEmpty() || restKey != nextKey
            restKey = nextKey
            activeRestEndAtMs = restEndAtMs
            skipPending = false
            if (isNewRest) lastSecond = -1
            return null
        }

        val skipped = skipPending
        skipPending = false
        val naturallyExpired = !skipped &&
            !paused &&
            phase == WorkoutPhase.WORKING &&
            previousEnd > 0L &&
            nowMs in (previousEnd - NATURAL_EXPIRY_TOLERANCE_MS)..(previousEnd + NATURAL_EXPIRY_WINDOW_MS) &&
            lastSecond != 0

        activeRestEndAtMs = 0L
        if (paused) return null
        restKey = ""
        return if (naturallyExpired) {
            lastSecond = 0
            0
        } else {
            lastSecond = -1
            null
        }
    }

    /**
     * Evaluates remaining time during an active rest. Always updates [lastSecond] even above 3 s
     * so extending a rest after the 3 s cue will cue at 3 s again on return.
     */
    fun tick(leftMs: Long, restActive: Boolean): Int? {
        val second = if (leftMs <= 0L) 0 else ((leftMs + 999L) / 1_000L).toInt()
        if (!restActive && second != 0) return null
        if (second == lastSecond) return null
        lastSecond = second
        return if (second in 0..3) second else null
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
        internal const val NATURAL_EXPIRY_TOLERANCE_MS = 350L
        internal const val NATURAL_EXPIRY_WINDOW_MS = 1_500L
    }
}
