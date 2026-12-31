package dev.kyungmin.watchcoach.core

data class RestCountdown(
    val remainingSeconds: Int,
    val totalSeconds: Int,
    val remainingFraction: Float,
)

object RestCountdownCalculator {
    fun calculate(nowMs: Long, endAtMs: Long, totalSeconds: Int): RestCountdown {
        val safeTotal = totalSeconds.coerceAtLeast(0)
        if (endAtMs <= 0L || safeTotal == 0) return RestCountdown(0, safeTotal, 0f)
        val remainingMs = (endAtMs - nowMs).coerceAtLeast(0L) // may exceed the total after +10
        val remainingSeconds = ((remainingMs + 999L) / 1_000L).toInt()
        return RestCountdown(
            remainingSeconds = remainingSeconds,
            totalSeconds = safeTotal,
            remainingFraction = (remainingMs.toFloat() / (safeTotal * 1_000f)).coerceIn(0f, 1f),
        )
    }
}

/**
 * What a full rest ring stands for: the planned rest, or the time that was left once added seconds pushed it past
 * that. Without this the ring would sit full until the clock came back down to the planned length.
 */
class RestRingBase {
    private var rest: Any? = null
    private var longestMs = 0L

    /** [rest] names the rest that is running, or null when none is; every new rest starts from its own plan. */
    fun totalMs(rest: Any?, plannedMs: Long, leftMs: Long): Long {
        if (rest != this.rest || rest == null) { this.rest = rest; longestMs = 0L }
        if (rest != null) longestMs = maxOf(longestMs, leftMs)
        return maxOf(plannedMs, longestMs)
    }
}
