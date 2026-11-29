package dev.kyungmin.watchcoach.wear

/** An ACK or a real reconnect resets the retry interval, not every heartbeat. */
internal class DeliveryBackoff {
    private var delayMs = 5_000L

    fun next(connected: Boolean): Long {
        val wait = if (connected) delayMs else maxOf(delayMs, 15_000L)
        delayMs = (wait * 2).coerceAtMost(120_000L)
        return wait
    }

    fun reset() { delayMs = 5_000L }
}
