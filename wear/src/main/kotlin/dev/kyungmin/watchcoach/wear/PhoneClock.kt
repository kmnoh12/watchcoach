package dev.kyungmin.watchcoach.wear

import android.content.Context
import android.os.SystemClock
import dev.kyungmin.watchcoach.core.WallClockProbe
import dev.kyungmin.watchcoach.core.WearSync
import kotlin.math.abs

/**
 * Reads the phone's absolute times on this watch's clock and back. A time converted once keeps converting to the
 * same value, so a measurement that arrives during a rest neither moves that rest nor buzzes a second twice.
 */
internal class PhoneClock(context: Context) {
    private val prefs = context.getSharedPreferences("phone-clock", Context.MODE_PRIVATE)

    fun accept(reply: String) = synchronized(lock) {
        val elapsed = SystemClock.elapsedRealtime()
        val wall = System.currentTimeMillis()
        val sample = WallClockProbe.sample(reply, elapsed, wall)?.takeIf { it.roundTripMs <= MAX_ROUND_TRIP_MS } ?: return@synchronized
        val best = current()
        // The quickest exchange is the most exact, until it is old or the clocks have visibly moved apart since.
        if (best != null && sample.roundTripMs > best.roundTripMs && elapsed - prefs.getLong("takenAt", 0) < KEEP_BEST_MS &&
            abs(sample.offsetMs - best.offsetMs) <= (sample.roundTripMs + best.roundTripMs) / 2 + CLOCK_MOVED_MS) return@synchronized
        prefs.edit().putLong("offset", sample.offsetMs).putLong("roundTrip", sample.roundTripMs)
            .putLong("takenAt", elapsed).putLong("boot", wall - elapsed).apply()
    }

    /** Null without a usable measurement: none yet, a day old, or this watch's clock was set or restarted since. */
    fun current(): WallClockProbe.Sample? {
        if (!prefs.contains("offset")) return null
        val age = SystemClock.elapsedRealtime() - prefs.getLong("takenAt", 0)
        val moved = System.currentTimeMillis() - SystemClock.elapsedRealtime() - prefs.getLong("boot", 0)
        if (age !in 0..MAX_AGE_MS || abs(moved) > MAX_OWN_CLOCK_MOVE_MS) return null
        return WallClockProbe.Sample(prefs.getLong("offset", 0), prefs.getLong("roundTrip", 0))
    }

    private fun offsetMs() = current()?.offsetMs ?: 0L

    fun toWatch(phoneMs: Long): Long = convert(phoneMs, from = 0) { it + offsetMs() }

    // A rest can arrive before the first clock reply. Only that provisional deadline can move.
    fun restToWatch(phoneMs: Long): Long = synchronized(lock) {
        if (phoneMs <= 0) return@synchronized phoneMs
        val sample = current()
        convert(phoneMs, from = 0) {
            if (sample == null) prefs.edit().putLong("unmeasuredRest", phoneMs).apply()
            it + (sample?.offsetMs ?: 0L)
        }
    }

    fun needsRestAlignment(endMs: Long): Boolean =
        endMs > 0L && prefs.getLong("unmeasuredRest", 0L) == endMs

    fun alignRest(endMs: Long, nowMs: Long): Long? = synchronized(lock) {
        if (!needsRestAlignment(endMs)) return@synchronized endMs
        val sample = current() ?: return@synchronized null
        val corrected = endMs + sample.offsetMs
        // Once the countdown has begun, keep the same deadline to avoid skipping or replaying a cue.
        val aligned = if (minOf(endMs, corrected) - nowMs > 3_000L) corrected else endMs
        val pairs = prefs.getString("pairs", "").orEmpty().split(',').map {
            if (it == "$endMs:$endMs") "$endMs:$aligned" else it
        }
        prefs.edit().remove("unmeasuredRest").putString("pairs", pairs.joinToString(",")).apply()
        aligned
    }

    fun toPhone(watchMs: Long): Long = convert(watchMs, from = 1) { it - offsetMs() }

    private fun convert(value: Long, from: Int, fresh: (Long) -> Long): Long = synchronized(lock) {
        if (value <= 0) return@synchronized value
        val pairs = prefs.getString("pairs", "").orEmpty().split(',').filter { it.isNotEmpty() }
            .map { pair -> pair.split(':').map(String::toLong) }
        pairs.lastOrNull { it[from] == value }?.let { return@synchronized it[1 - from] }
        val other = fresh(value)
        val added = if (from == 0) listOf(value, other) else listOf(other, value)
        prefs.edit().putString("pairs", (pairs + listOf(added)).takeLast(KEPT_PAIRS).joinToString(",") { "${it[0]}:${it[1]}" }).apply()
        other
    }

    /** The send time and the rest end of a live or completion message, on the phone's clock. */
    fun liveToPhone(payload: String): String {
        val fields = WearSync.parse(payload).toMutableList()
        if (fields.size < 13 || fields[0] != "2") return payload
        val sample = current()
        fields[11].toLongOrNull()?.takeIf { it > 0 }?.let { fields[11] = (it - (sample?.offsetMs ?: 0L)).toString() }
        if (sample == null && fields[9] == "SET_COMPLETE" && !fields.getOrNull(16).isNullOrBlank()) {
            WearSync.withCompletionAge(fields, System.currentTimeMillis())
        }
        fields[12].toLongOrNull()?.let { fields[12] = toPhone(it).toString() }
        return fields.joinToString("|")
    }

    /** The saved count is unchanged. A retry may have a clock sample now, or a longer delay since the last rep. */
    fun completionForDelivery(payload: String): String {
        val fields = WearSync.parse(payload)
        if (WearSync.completionAge(fields) == null) return payload
        val updated = fields.toMutableList()
        val sample = current()
        if (sample != null) {
            updated[11] = (fields[11].toLong() - sample.offsetMs).toString()
            updated.removeAt(updated.lastIndex)
        } else {
            WearSync.withCompletionAge(updated, System.currentTimeMillis())
        }
        return updated.joinToString("|")
    }

    /** True when it is time to ask again: often until there is a recent answer, rarely after, for the battery. */
    fun shouldAsk(): Boolean = synchronized(lock) {
        val now = SystemClock.elapsedRealtime()
        val fresh = current() != null && now - prefs.getLong("takenAt", 0) < REFRESH_MS
        val since = now - prefs.getLong("askedAt", -REFRESH_MS)
        // Retry a lost first probe on the next heartbeat, then back off for phones without clock support.
        val interval = when {
            fresh -> REFRESH_MS
            prefs.getBoolean("firstProbe", false) -> FIRST_RETRY_MS
            else -> RETRY_MS
        }
        if (since in 0 until interval) return@synchronized false
        prefs.edit().putLong("askedAt", now).putBoolean("firstProbe", since !in 0 until REFRESH_MS).apply()
        true
    }

    private companion object {
        val lock = Any()
        const val MAX_ROUND_TRIP_MS = 2_000L
        const val CLOCK_MOVED_MS = 100L
        const val KEEP_BEST_MS = 600_000L
        const val MAX_AGE_MS = 86_400_000L
        const val MAX_OWN_CLOCK_MOVE_MS = 2_000L
        const val REFRESH_MS = 300_000L
        const val FIRST_RETRY_MS = 3_000L
        const val RETRY_MS = 15_000L
        const val KEPT_PAIRS = 16
    }
}
