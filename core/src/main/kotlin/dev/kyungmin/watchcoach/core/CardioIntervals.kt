package dev.kyungmin.watchcoach.core

import kotlin.math.abs
import kotlin.math.sqrt

/** Walk/run intervals of a treadmill session, estimated from the wrist alone. Incline cannot be told from this:
 * the user's value stands. */
object CardioIntervals {
    const val PATH_TRACE = "/watchcoach/cardio/trace"

    enum class Gait { STILL, WALK, RUN }

    /** [speedKmh] is a rough figure from step rate; null when still. */
    data class Segment(val startMs: Long, val endMs: Long, val gait: Gait, val cadence: Int, val intensity: Double,
        val speedKmh: Double?, val averageBpm: Int?)

    class Trace(val times: LongArray, val magnitudes: DoubleArray, val heart: List<Pair<Long, Int>>,
        val settings: List<Pair<Long, CardioSettings>> = emptyList())

    /** Lines are `a,ms,x,y,z` (accelerometer), `g,ms,x,y,z` (gyroscope), `h,ms,bpm`, `s,ms` (step) and `c,ms,settings` (machine values from then on). */
    fun parse(lines: Sequence<String>): Trace {
        var size = 0
        var times = LongArray(1024)
        var values = DoubleArray(1024)
        val heart = ArrayList<Pair<Long, Int>>()
        val settings = ArrayList<Pair<Long, CardioSettings>>()
        for (line in lines) {
            val f = line.split(',')
            val at = f.getOrNull(1)?.toLongOrNull() ?: continue
            if (f[0] == "h") f.getOrNull(2)?.toIntOrNull()?.let { heart += at to it }
            if (f[0] == "c") runCatching { CardioSettings.decode(f.drop(2).joinToString(",")) }.getOrNull()?.let { settings += at to it }
            if (f[0] != "a" || f.size < 5) continue
            val x = f[2].toDoubleOrNull() ?: continue
            val y = f[3].toDoubleOrNull() ?: continue
            val z = f[4].toDoubleOrNull() ?: continue
            if (size == times.size) { times = times.copyOf(size * 2); values = values.copyOf(size * 2) }
            times[size] = at; values[size] = sqrt(x * x + y * y + z * z); size++
        }
        return Trace(times.copyOf(size), values.copyOf(size), heart, settings)
    }

    private const val STEP_MS = 40L          // 25 Hz grid
    private const val WINDOW = 150           // 6 s
    private const val HOP = 25               // 1 s
    private const val STILL_BELOW = 0.6      // m/s^2: standing, or holding the handrail
    private const val RUN_INTENSITY = 3.5
    private const val RUN_CADENCE = 135
    private const val MIN_SECONDS = 15
    private const val WALK_SPLIT = 5         // steps per minute that make a new interval inside a walk (about 0.5 km/h at 5)
    private const val RUN_SPLIT = 8
    private const val SETTLE_SECONDS = 10    // the belt speeds up and the hands leave the buttons
    private const val ANCHOR_SECONDS = 25

    private class Second(val gait: Gait, val cadence: Int, val intensity: Double)

    /** The step rate this person had at the speed set on the machine. */
    private class Anchor(val kmh: Double, val cadence: Int, val gait: Gait)

    /** The first steady stretch after the start. A rate that still climbs belongs to a belt still speeding up. */
    private fun anchor(seconds: List<Second>, gaits: List<Gait>, kmh: Double): Anchor? {
        for (from in SETTLE_SECONDS..seconds.size - ANCHOR_SECONDS) {
            val to = from + ANCHOR_SECONDS
            val gait = gaits[from]
            val rates = seconds.subList(from, to).map { it.cadence }
            if (gait == Gait.STILL || gaits.subList(from, to).any { it != gait } || rates.any { it == 0 }) continue
            val usual = median(rates)
            val drift = abs(median(rates.take(ANCHOR_SECONDS / 2)) - median(rates.takeLast(ANCHOR_SECONDS / 2)))
            if (drift <= 2 && rates.count { abs(it - usual) <= 4 } >= ANCHOR_SECONDS * 4 / 5) return Anchor(kmh, usual, gait)
        }
        return null
    }

    /** One arm swing is two steps; a second read at half or double the usual rate took the wrong one of the two. */
    private fun Second.near(usual: Int): Second = when (cadence.toDouble() / usual) {
        in 0.45..0.55 -> Second(gait, cadence * 2, intensity)
        in 1.8..2.2 -> Second(gait, cadence / 2, intensity)
        else -> this
    }

    /** [startKmh] is the speed set on the machine at the start; the step rate once it is steady is what later rates are held against. */
    fun analyze(trace: Trace, startKmh: Double? = null): List<Segment> {
        if (trace.times.size < WINDOW) return emptyList()
        val grid = resample(trace)
        if (grid.size < WINDOW) return emptyList()
        var seconds = (0..(grid.size - WINDOW) / HOP).map { measure(grid, it * HOP) }
        val gaits = smooth(seconds.map { it.gait.ordinal }).map { Gait.values()[it] }.toMutableList()
        absorbShort(gaits)
        val anchor = startKmh?.let { anchor(seconds, gaits, it) }
        if (anchor?.gait == Gait.WALK) seconds = seconds.mapIndexed { i, second -> if (gaits[i] == Gait.WALK) second.near(anchor.cadence) else second }
        val cuts = sortedSetOf(0, gaits.size)
        for (i in 1 until gaits.size) if (gaits[i] != gaits[i - 1]) cuts += i
        for ((from, to) in cuts.toList().zipWithNext()) if (gaits[from] != Gait.STILL) splitByCadence(seconds, from, to, if (gaits[from] == Gait.RUN) RUN_SPLIT else WALK_SPLIT, cuts)
        val origin = trace.times.first()
        // Each window speaks for its middle second.
        fun time(index: Int) = when (index) {
            0 -> origin
            seconds.size -> trace.times.last()
            else -> origin + (index * HOP + WINDOW / 2) * STEP_MS
        }
        return cuts.toList().zipWithNext().map { (from, to) ->
            val gait = gaits[from]
            val part = seconds.subList(from, to)
            val cadence = if (gait == Gait.STILL) 0 else median(part.map { it.cadence }.filter { it > 0 }.ifEmpty { listOf(0) })
            var speed: Double? = null
            if (gait != Gait.STILL && cadence > 0) {
                // Steps get longer as they get quicker, so speed follows the square of the step rate.
                val usualStride = if (gait == Gait.RUN) 1.0 * cadence / 165 else 0.72 * cadence / 110
                val kmh = anchor?.takeIf { it.gait == gait }?.let { it.kmh * cadence * cadence / (it.cadence * it.cadence) }
                    ?: (cadence / 60.0 * usualStride * 3.6)
                speed = Math.round(kmh * 10) / 10.0
            }
            val start = time(from)
            val end = time(to)
            val bpm = trace.heart.filter { it.first in start..end }.map { it.second }
            Segment(start - origin, end - origin, gait, cadence, part.map { it.intensity }.average(), speed,
                if (bpm.isEmpty()) null else bpm.average().toInt())
        }
    }

    private fun resample(trace: Trace): DoubleArray {
        val origin = trace.times.first()
        val length = ((trace.times.last() - origin) / STEP_MS + 1).toInt()
        val sum = DoubleArray(length)
        val count = IntArray(length)
        for (i in trace.times.indices) {
            val slot = ((trace.times[i] - origin) / STEP_MS).toInt()
            if (slot in 0 until length) { sum[slot] += trace.magnitudes[i]; count[slot]++ }
        }
        var last = 9.81
        return DoubleArray(length) { if (count[it] > 0) (sum[it] / count[it]).also { v -> last = v } else last }
    }

    private fun measure(grid: DoubleArray, from: Int): Second {
        val mean = (from until from + WINDOW).sumOf { grid[it] } / WINDOW
        val x = DoubleArray(WINDOW) { grid[from + it] - mean }
        val energy = x.sumOf { it * it } / WINDOW
        val intensity = sqrt(energy)
        if (intensity < STILL_BELOW) return Second(Gait.STILL, 0, intensity)
        // Autocorrelation; the shortest strong period is one step (the arm swing repeats every two).
        val lags = 6..30 // 0.24 s .. 1.2 s
        val r = DoubleArray(32)
        for (lag in 5..31) r[lag] = (0 until WINDOW - lag).sumOf { x[it] * x[it + lag] } / (WINDOW - lag)
        val best = lags.maxOf { r[it] }
        val lag = lags.firstOrNull { r[it] >= best * 0.6 && r[it] >= r[it - 1] && r[it] >= r[it + 1] && r[it] > 0 }
            ?: return Second(if (intensity >= RUN_INTENSITY) Gait.RUN else Gait.WALK, 0, intensity)
        val bend = r[lag - 1] - 2 * r[lag] + r[lag + 1]
        val exact = if (abs(bend) < 1e-12) lag.toDouble() else lag + 0.5 * (r[lag - 1] - r[lag + 1]) / bend
        val cadence = (60_000 / (exact * STEP_MS)).toInt()
        val gait = if (intensity >= RUN_INTENSITY && cadence >= RUN_CADENCE) Gait.RUN else Gait.WALK
        return Second(gait, cadence, intensity)
    }

    private fun median(values: List<Int>) = values.sorted()[values.size / 2]

    private fun smooth(values: List<Int>) = values.indices.map { i ->
        median(values.subList((i - 4).coerceAtLeast(0), (i + 5).coerceAtMost(values.size)))
    }

    private fun absorbShort(gaits: MutableList<Gait>) {
        var from = 0
        while (from < gaits.size) {
            var to = from
            while (to < gaits.size && gaits[to] == gaits[from]) to++
            if (to - from < MIN_SECONDS && (from > 0 || to < gaits.size)) {
                val other = if (from > 0) gaits[from - 1] else gaits[to]
                for (i in from until to) gaits[i] = other
            }
            from = to
        }
    }

    /** A faster or slower stretch inside one gait: cut where the step rate before and after differ the most. */
    private fun splitByCadence(seconds: List<Second>, from: Int, to: Int, split: Int, cuts: MutableSet<Int>) {
        val side = 20
        var at = -1
        var most = split - 1
        for (i in from + side..to - side) {
            val difference = abs(median(seconds.subList(i, i + side).map { it.cadence }) -
                median(seconds.subList(i - side, i).map { it.cadence }))
            // ties go to the middle of the step change
            val sharp = abs(median(seconds.subList(i, i + 5).map { it.cadence }) - median(seconds.subList(i - 5, i).map { it.cadence }))
            if (difference > most && sharp >= split / 2) { most = difference; at = i }
        }
        if (at < 0) return
        cuts += at
        splitByCadence(seconds, from, at, split, cuts)
        splitByCadence(seconds, at, to, split, cuts)
    }
}
