package dev.kyungmin.watchcoach.core

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sign

/**
 * Metres gone up and down, from air pressure. Readings are averaged over a few seconds and a turn counts only once it
 * is bigger than the noise. A lift moves faster than anyone climbs: what it covers is left out.
 */
class ClimbMeter {
    private var blockStart = -1L
    private var sum = 0.0
    private var count = 0
    private var last: Double? = null
    private var extreme = 0.0
    private var direction = 0.0

    /** Metres to add for this reading: positive going up, negative going down, mostly zero. */
    fun feed(atMs: Long, hPa: Float): Double {
        if (!hPa.isFinite() || hPa !in 300f..1100f) return 0.0
        if (blockStart < 0) blockStart = atMs
        var moved = 0.0
        if (atMs - blockStart >= BLOCK_MS) {
            if (count > 0) moved = settle(sum / count, (atMs - blockStart) / 1000.0)
            blockStart = atMs; sum = 0.0; count = 0
        }
        sum += 44_330.0 * (1 - (hPa / 1013.25).pow(1 / 5.255)); count++
        return moved
    }

    private fun settle(altitude: Double, seconds: Double): Double {
        val before = last
        last = altitude
        if (before == null || abs(altitude - before) > MAX_CLIMB * seconds) {
            extreme = altitude; direction = 0.0
            return 0.0
        }
        val change = altitude - extreme
        if (sign(change) != direction && abs(change) < TURN_METERS) return 0.0
        direction = sign(change); extreme = altitude
        return change
    }

    companion object {
        /**
         * One step is one stair, two at the most. Height the steps cannot explain (a slow lift, the weather) is taken out
         * of both directions alike. Returns metres up and down.
         */
        fun checked(up: Double, down: Double, steps: Int?): Pair<Double, Double> {
            val limit = (steps ?: 0) * 2 * STEP_METERS
            return if (limit <= 0 || up + down <= limit) up to down else (limit / (up + down)).let { up * it to down * it }
        }

        private const val BLOCK_MS = 3_000L
        private const val TURN_METERS = 1.5
        private const val MAX_CLIMB = 0.8 // metres per second
    }
}
