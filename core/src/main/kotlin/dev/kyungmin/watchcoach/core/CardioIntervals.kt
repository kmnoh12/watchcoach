package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/** Walk/run intervals of a treadmill session, estimated from the wrist alone. Incline cannot be told from this:
 * the user's value stands. */
object CardioIntervals {
    const val PATH_TRACE = "/watchcoach/cardio/trace"

    enum class Gait { STILL, WALK, RUN }

    /** [speedKmh] is the estimate in halves, [rawKmh] the figure before it was settled; null when still. */
    data class Segment(val startMs: Long, val endMs: Long, val gait: Gait, val cadence: Int, val intensity: Double,
        val speedKmh: Double?, val averageBpm: Int?, val rawKmh: Double? = null)

    class Trace(val times: LongArray, val axes: List<DoubleArray>, val heart: List<Pair<Long, Int>>,
        val settings: List<Pair<Long, CardioSettings>> = emptyList())

    /** Lines are `a,ms,x,y,z` (accelerometer), `g,ms,x,y,z` (gyroscope), `h,ms,bpm`, `s,ms` (step) and `c,ms,settings` (machine values from then on). */
    fun parse(lines: Sequence<String>): Trace {
        var size = 0
        var times = LongArray(1024)
        val axes = Array(3) { DoubleArray(1024) }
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
            if (size == times.size) { times = times.copyOf(size * 2); for (c in 0..2) axes[c] = axes[c].copyOf(size * 2) }
            times[size] = at; axes[0][size] = x; axes[1][size] = y; axes[2][size] = z; size++
        }
        return Trace(times.copyOf(size), axes.map { it.copyOf(size) }, heart, settings)
    }

    private const val STEP_MS = 40L          // 25 Hz grid
    private const val WINDOW = 250           // 10 s
    private val SWING_LAGS = 14..45          // one whole arm swing: 67 to 214 steps per minute
    private const val CLEAR_SWING = 0.55
    private const val HOP = 25               // 1 s
    private const val STILL_BELOW = 0.6      // m/s^2: standing, or holding the handrail
    private const val RUN_INTENSITY = 3.5
    private const val RUN_CADENCE = 135
    private const val MIN_SECONDS = 15
    private const val WALK_SPLIT = 5         // steps per minute that make a new interval inside a walk (about 0.5 km/h at 5)
    private const val RUN_SPLIT = 10
    private const val SETTLE_SECONDS = 10    // the belt speeds up and the hands leave the buttons
    private const val ANCHOR_SECONDS = 25
    private const val SAME_KMH = 0.35
    private const val BRIEF_SECONDS = 60
    private const val BRIEF_KMH = 0.75

    /** [clear]: this second had a swing of its own to read. */
    private class Second(val gait: Gait, val cadence: Int, val intensity: Double, val clear: Boolean)

    /** The step rate this person had at the speed set on the machine. */
    private class Anchor(val kmh: Double, val cadence: Int, val gait: Gait, val at: Int, val intensity: Double)

    private class Stretch(val from: Int, val to: Int, val gait: Gait, val raw: Double?, val kmh: Double?)

    /** The first steady stretch after the start. A rate that still climbs belongs to a belt still speeding up. */
    private fun anchor(seconds: List<Second>, gaits: List<Gait>, kmh: Double, settleSeconds: Int = SETTLE_SECONDS): Anchor? {
        for (from in settleSeconds..seconds.size - ANCHOR_SECONDS) {
            val to = from + ANCHOR_SECONDS
            val gait = gaits[from]
            val rates = seconds.subList(from, to).map { it.cadence }
            if (gait == Gait.STILL || gaits.subList(from, to).any { it != gait } || rates.any { it == 0 } ||
                seconds.subList(from, to).count { it.clear } < ANCHOR_SECONDS * 4 / 5) continue
            val usual = median(rates)
            val drift = abs(median(rates.take(ANCHOR_SECONDS / 2)) - median(rates.takeLast(ANCHOR_SECONDS / 2)))
            if (drift <= 2 && rates.count { abs(it - usual) <= 4 } >= ANCHOR_SECONDS * 4 / 5)
                return Anchor(kmh, usual, gait, from, strength(seconds, from, to))
        }
        return null
    }

    /** [startKmh] is the speed set on the machine at the start; the step rate once it is steady is what later rates are held against. */
    fun analyze(trace: Trace, startKmh: Double? = null): List<Segment> {
        if (trace.times.size < WINDOW) return emptyList()
        val grid = resample(trace)
        val length = grid.first().size
        if (length < WINDOW) return emptyList()
        val seconds = steady((0..(length - WINDOW) / HOP).map { measure(grid, it * HOP) })
        val gaits = smooth(seconds.map { it.gait.ordinal }).map { Gait.values()[it] }.toMutableList()
        absorbShort(gaits)
        val anchor = startKmh?.let { anchor(seconds, gaits, it) }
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
        fun cadence(from: Int, to: Int) = median(seconds.subList(from, to).map { it.cadence }.filter { it > 0 }.ifEmpty { listOf(0) })
        val stretches = settle(cuts.toList().zipWithNext().map { (from, to) ->
            val gait = gaits[from]
            val rate = cadence(from, to)
            val raw = if (gait == Gait.STILL || rate == 0) null else
                speed(rate, gait, anchor, strength(seconds, from, to))
            Stretch(from, to, gait, raw, null)
        }, anchor)
        return stretches.map {
            val start = time(it.from)
            val end = time(it.to)
            val bpm = trace.heart.filter { (at, _) -> at in start..end }.map { (_, value) -> value }
            Segment(start - origin, end - origin, it.gait, if (it.gait == Gait.STILL) 0 else cadence(it.from, it.to),
                seconds.subList(it.from, it.to).map { second -> second.intensity }.average(), it.kmh,
                if (bpm.isEmpty()) null else bpm.average().toInt(), it.raw)
        }
    }

    /**
     * The watch's causal counterpart to the trace analysis. Only completed windows can change the displayed pace.
     * A manual edit starts another calibration. A pause or a sensor gap discards the overlapping windows.
     */
    class Live(settings: CardioSettings, private val initialValue: Int = settings.paceValue) {
        private class Sample(val at: Long, val x: Float, val y: Float, val z: Float)
        private val treadmill = settings.treadmill
        private val samples = ArrayDeque<Sample>()
        private val seconds = ArrayDeque<Second>()
        private val windowMs = if (treadmill) 10_000L else 30_000L
        private val hopMs = if (treadmill) 1_000L else 5_000L
        private var readAt = -1L
        private var anchor: Anchor? = null
        private var stairAnchor: Int? = null
        private var lastRate: Int? = null
        private var pending: Int? = null
        private var pendingCount = 0
        var value: Int = initialValue
            private set
        var cadence: Int? = null
            private set

        fun gap() {
            samples.clear()
            seconds.clear()
            readAt = -1L
            lastRate = null
            pending = null
            pendingCount = 0
        }

        /** True when the reading used by the card or the result changes. */
        fun sample(at: Long, x: Float, y: Float, z: Float): Boolean {
            if (samples.lastOrNull()?.at?.let { at <= it } == true || !x.isFinite() || !y.isFinite() || !z.isFinite()) return false
            if (samples.lastOrNull()?.at?.let { at - it > 1_000L } == true) gap()
            samples.addLast(Sample(at, x, y, z))
            while (samples.size > 1 && at - samples[1].at >= windowMs) samples.removeFirst()
            if (at - samples.first().at < windowMs - STEP_MS || (readAt >= 0 && at - readAt < hopMs)) return false
            readAt = at
            val grid = resample(Trace(LongArray(samples.size) { samples[it].at },
                listOf(DoubleArray(samples.size) { samples[it].x.toDouble() },
                    DoubleArray(samples.size) { samples[it].y.toDouble() },
                    DoubleArray(samples.size) { samples[it].z.toDouble() }), emptyList()))
            if (grid.first().size < windowMs / STEP_MS) return false
            val before = value
            val beforeCadence = cadence
            if (treadmill) {
                val measured = measure(grid, grid.first().size - WINDOW)
                val gait = if (measured.intensity >= RUN_INTENSITY && measured.cadence >= RUN_CADENCE) Gait.RUN else measured.gait
                seconds.addLast(Second(gait, measured.cadence, measured.intensity, measured.clear))
                if (seconds.size > ANCHOR_SECONDS) seconds.removeFirst()
                val reference = anchor
                if (reference == null) {
                    if (seconds.size == ANCHOR_SECONDS) {
                        val calibration = seconds.toList()
                        anchor = anchor(calibration, calibration.map { it.gait }, initialValue / 10.0, settleSeconds = 0)
                    }
                } else {
                    val recent = seconds.takeLast(5).filter { it.clear && it.gait == gait }
                    if (measured.clear && recent.size >= 4) {
                        val rate = median(recent.map { it.cadence })
                        val raw = speed(rate, gait, reference, strength(recent, 0, recent.size))
                        // Once half confirmed, a small wobble back does not start the count over.
                        val leaving = pending?.let { pendingCount >= 4 && (it - value) * (raw - value / 10.0) > 0 } == true
                        val next = when {
                            abs(raw - reference.kmh) <= SAME_KMH -> initialValue
                            abs(raw - value / 10.0) < (if (leaving) 0.50 else 0.60) -> value
                            else -> (Math.round(raw * 2).toInt() * 5).coerceIn(5, 200)
                        }
                        // Small changes need longer confirmation than a clear shift in pace.
                        accept(next, required = if (abs(next - value) <= 5) 8 else 4)
                    } else {
                        pending = null
                        pendingCount = 0
                    }
                }
            } else {
                val from = grid.first().size - 3 * WINDOW
                val reading = stairReading(grid, from, List(3) { measure(grid, from + it * WINDOW).cadence })
                val rate = reading.rate
                val previous = lastRate
                if (rate != null && previous != null && abs(rate - previous) <= 5) {
                    val stable = (rate + previous + 1) / 2
                    val reference = stairAnchor ?: stable.also { stairAnchor = it }
                    if (cadence?.let { abs(stable - it) > 4 } != false) {
                        cadence = stable
                        value = Math.round(initialValue * stable.toDouble() / reference).toInt().coerceIn(1, 20)
                    }
                }
                lastRate = rate
            }
            return before != value || beforeCadence != cadence
        }

        private fun accept(next: Int, required: Int) {
            if (pending == next) pendingCount++ else {
                pending = next
                pendingCount = 1
            }
            if (pendingCount >= required) value = next
        }
    }

    /** A stair machine has no measured belt speed. A missing rate is different from zero steps. */
    data class StairSegment(val startMs: Long, val endMs: Long, val cadence: Int?, val unverifiedLevelCandidate: Double?)

    private class StairReading(val rate: Int?, val alternate: Int? = null)

    /** Three 10 s windows, advanced one at a time. Only a reliable start can calibrate the level. */
    fun analyzeStairs(trace: Trace, startLevel: Int?): List<StairSegment> {
        if (trace.times.size < 3 * WINDOW) return emptyList()
        val grid = resample(trace)
        val size = grid.first().size
        if (size < 3 * WINDOW) return emptyList()
        val fast = (0 until size / WINDOW).map { measure(grid, it * WINDOW).cadence }
        val gaps = (1 until trace.times.size).filter { trace.times[it] - trace.times[it - 1] > 1_000 }
        val origin = trace.times.first()
        val readings = (0..fast.size - 3).map { i ->
            val from = origin + i * WINDOW * STEP_MS
            val until = from + 3 * WINDOW * STEP_MS
            if (gaps.any { trace.times[it - 1] < until && trace.times[it] > from }) StairReading(null)
            else stairReading(grid, i * WINDOW, fast.subList(i, i + 3))
        }
        val rates = readings.mapIndexed { i, reading ->
            val rate = reading.rate ?: return@mapIndexed null
            val other = reading.alternate ?: return@mapIndexed rate
            val nearby = listOfNotNull(readings.getOrNull(i - 1)?.rate, readings.getOrNull(i + 1)?.rate)
            val reference = nearby + listOfNotNull(readings.first().rate)
            if (reference.any { abs(it - other) <= 5 } && nearby.none { abs(it - rate) <= 5 }) other else rate
        }
        val start = rates.first()?.takeIf { rate ->
            rates.size == 1 || rates[1]?.let { abs(it - rate) <= 5 } == true
        }
        val result = mutableListOf<StairSegment>()
        var from = 0
        while (from < rates.size) {
            val first = rates[from]
            var to = from + 1
            while (to < rates.size && (rates[to] == first ||
                    first != null && rates[to]?.let { abs(it - first) <= 4 } == true)) to++
            val rate = first?.let { median(rates.subList(from, to).filterNotNull()) }
            val candidate = if (rate != null && start != null && startLevel != null)
                startLevel * rate.toDouble() / start else null
            val begin = if (from == 0) 0L else (from + 1) * WINDOW * STEP_MS
            val end = if (to == rates.size) trace.times.last() - trace.times.first() else (to + 1) * WINDOW * STEP_MS
            result += StairSegment(begin, end, rate, candidate)
            from = to
        }
        return result
    }

    private fun stairReading(grid: List<DoubleArray>, from: Int, fast: List<Int>): StairReading {
        val size = 3 * WINDOW
        val axes = grid.map { axis ->
            val mean = (from until from + size).sumOf { axis[it] } / size
            DoubleArray(size) { (axis[from + it] - mean) * (0.5 - 0.5 * cos(2 * PI * it / (size - 1))) }
        }
        val energy = axes.sumOf { axis -> axis.sumOf { it * it } }
        if (!energy.isFinite() || energy < size * 0.01) return StairReading(null)
        // A whole wrist cycle is two steps. At 25 Hz, a 40 s frequency grid gives 3 steps/min per bin.
        val power = DoubleArray(54)
        for (bin in 8..53) {
            val angle = 2 * PI * bin / 1000
            val coefficient = 2 * cos(angle)
            for (axis in axes) {
                var before = 0.0
                var older = 0.0
                for (value in axis) {
                    val next = value + coefficient * before - older
                    older = before
                    before = next
                }
                power[bin] += before * before + older * older - coefficient * before * older
            }
        }
        val peak = (8..53).maxBy { power[it] }
        val slow = (8..22).maxBy { power[it] }
        val quick = fast.filter { it in 67..160 }.sorted()
        val rate = quick.takeIf { it.size >= 2 }?.let { median(it) }
            ?.takeIf { middle -> quick.count { abs(it - middle) <= 5 } >= 2 }
        if (rate != null && peak > 22 && abs(rate - peak * 3) <= 5 &&
            (abs(rate - slow * 6) > 5 || power[slow] < power[peak] * 0.25)) return StairReading(rate)
        if (power[slow] < energy * size * 0.012 || power[slow] < power[peak] * 0.1) return StairReading(null)
        if (peak > 22 && power[slow] < power[peak] * 0.25 && abs(peak - 2 * slow) > 2 &&
            abs(peak - 3 * slow) > 2) return StairReading(null)
        // A strong second harmonic can hide the slower swing. Only use a half-rate with its own peak.
        val half = if (slow >= 16) (slow / 2..(slow + 1) / 2).maxBy { power[it] } else null
        if (half != null && power[half] >= power[slow] * 0.25) return StairReading(half * 3, slow * 3)
        if (slow <= 11 && power[2 * slow] >= power[slow] * 0.25) return StairReading(slow * 3, slow * 6)
        if (rate != null && abs(rate - slow * 3) > 5 && abs(rate - slow * 6) > 5 &&
            power[slow] < power[peak] * 0.5) return StairReading(null)
        return StairReading(slow * 3)
    }


    private fun strength(seconds: List<Second>, from: Int, to: Int): Double =
        seconds.subList(from, to).map { it.intensity }.sorted()[(to - from) / 2].coerceIn(3.5, 35.0)

    /** A running start calibrates both rate and swing. A walking start only calibrates walking. */
    private fun speed(cadence: Int, gait: Gait, anchor: Anchor?, intensity: Double): Double {
        if (gait == Gait.RUN) {
            if (anchor?.gait == Gait.RUN) {
                val swing = (intensity / anchor.intensity).coerceIn(1.0 / 1.5, 1.5)
                return anchor.kmh * (cadence.toDouble() / anchor.cadence).pow(2.5) * swing.pow(0.5)
            }
            return 10.5 * (cadence / 165.0).pow(1.5) * (intensity.coerceIn(8.0, 35.0) / 17).pow(0.5)
        }
        // Walking speed follows the square of the step rate.
        if (anchor?.gait == gait) return anchor.kmh * cadence * cadence / (anchor.cadence * anchor.cadence)
        val stride = 0.72 * cadence / 110
        return cadence / 60.0 * stride * 3.6
    }

    /**
     * An estimate, so it is given in halves. A new incline changes the step a little at the same speed: a short, small
     * difference is not a new speed, and a figure close to a speed already walked is that speed again. Until the rate
     * is steady the speed set at the start holds.
     */
    private fun settle(stretches: List<Stretch>, anchor: Anchor?): List<Stretch> {
        val known = mutableListOf<Pair<Gait, Double>>()
        if (anchor != null) known += anchor.gait to anchor.kmh
        val result = mutableListOf<Stretch>()
        for (next in stretches) {
            val before = result.lastOrNull()
            val raw = next.raw
            val kmh = when {
                raw == null -> null
                anchor != null && next.gait == anchor.gait && next.from < anchor.at -> anchor.kmh
                before?.kmh != null && before.gait == next.gait && next.to - next.from < BRIEF_SECONDS && abs(raw - before.kmh) < BRIEF_KMH -> before.kmh
                else -> known.filter { it.first == next.gait && abs(it.second - raw) <= SAME_KMH }.minByOrNull { abs(it.second - raw) }?.second
                    ?: (Math.round(raw * 2) / 2.0)
            }
            if (kmh != null && (next.gait to kmh) !in known) known += next.gait to kmh
            if (before != null && before.gait == next.gait && before.kmh == kmh) {
                result.removeAt(result.lastIndex)
                val length = (before.to - before.from).toDouble()
                val more = next.to - next.from
                val mixed = if (before.raw == null || raw == null) null else (before.raw * length + raw * more) / (length + more)
                result += Stretch(before.from, next.to, next.gait, mixed, kmh)
            } else result += Stretch(next.from, next.to, next.gait, raw, kmh)
        }
        return result
    }

    private fun resample(trace: Trace): List<DoubleArray> {
        val origin = trace.times.first()
        val length = ((trace.times.last() - origin) / STEP_MS + 1).toInt()
        val count = IntArray(length)
        val slots = IntArray(trace.times.size) { ((trace.times[it] - origin) / STEP_MS).toInt() }
        for (slot in slots) if (slot in 0 until length) count[slot]++
        return trace.axes.map { values ->
            val sum = DoubleArray(length)
            for (i in slots.indices) if (slots[i] in 0 until length) sum[slots[i]] += values[i]
            var last = values.first()
            DoubleArray(length) { if (count[it] > 0) (sum[it] / count[it]).also { v -> last = v } else last }
        }
    }

    /**
     * The arm swing repeats every two steps, in the same direction each time. The three axes together tell a whole
     * swing from half of one; the length of the acceleration alone does not (it read 58 for 117 on a real walk).
     */
    private fun measure(grid: List<DoubleArray>, from: Int): Second {
        val x = grid.map { axis ->
            val mean = (from until from + WINDOW).sumOf { axis[it] } / WINDOW
            DoubleArray(WINDOW) { axis[from + it] - mean }
        }
        val energy = x.sumOf { axis -> axis.sumOf { it * it } } / WINDOW
        val intensity = sqrt(energy)
        if (intensity < STILL_BELOW) return Second(Gait.STILL, 0, intensity, false)
        val r = DoubleArray(SWING_LAGS.last + 2)
        for (lag in SWING_LAGS.first - 1..SWING_LAGS.last + 1)
            r[lag] = x.sumOf { axis -> (0 until WINDOW - lag).sumOf { axis[it] * axis[it + lag] } } / (WINDOW - lag) / energy
        val peaks = SWING_LAGS.filter { r[it] >= r[it - 1] && r[it] >= r[it + 1] && r[it] >= CLEAR_SWING }
        // Two swings also repeat; take the shorter unless the longer is clearly better.
        val lag = peaks.firstOrNull { r[it] >= 0.9 * peaks.maxOf { peak -> r[peak] } }
            ?: return Second(Gait.WALK, 0, intensity, false)
        val bend = r[lag - 1] - 2 * r[lag] + r[lag + 1]
        val exact = if (abs(bend) < 1e-12) lag.toDouble() else lag + 0.5 * (r[lag - 1] - r[lag + 1]) / bend
        val cadence = Math.round(2 * 60_000 / (exact * STEP_MS)).toInt()
        return Second(Gait.WALK, cadence, intensity, true)
    }

    /** Tells walking from running by the settled rate. Seconds without a clear swing (a towel, the phone, a button) take the rate of the clear ones around them. */
    private fun steady(seconds: List<Second>): List<Second> {
        val around = seconds.indices.map { i ->
            seconds.subList((i - 7).coerceAtLeast(0), (i + 8).coerceAtMost(seconds.size)).map { it.cadence }.filter { it > 0 }
                .takeIf { it.size >= 5 }?.let(::median)
        }
        var last = around.firstOrNull { it != null } ?: 0
        return seconds.mapIndexed { i, second ->
            around[i]?.let { last = it }
            val gait = if (second.intensity >= RUN_INTENSITY && last >= RUN_CADENCE) Gait.RUN else Gait.WALK
            if (second.gait == Gait.STILL) second else Second(gait, last, second.intensity, second.clear)
        }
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
        val running = split == RUN_SPLIT
        val side = if (running) 25 else 20
        var at = -1
        var most = split.toDouble()
        fun change(i: Int, width: Int): Double {
            val rate = median(seconds.subList(i, i + width).map { it.cadence }) -
                median(seconds.subList(i - width, i).map { it.cadence })
            if (!running) return abs(rate).toDouble()
            // Compare sustained changes and the shorter transition in the same units.
            val swing = ln(strength(seconds, i, i + width) / strength(seconds, i - width, i))
            return abs(rate + 40 * swing)
        }
        for (i in from + side..to - side) {
            val difference = change(i, side)
            val sharp = change(i, if (running) 10 else 5)
            if (difference < most || difference == most && at >= 0) continue
            // A change must also be visible across the shorter transition.
            val minimum = if (running) 7 else split / 2
            if (sharp >= minimum) { most = difference; at = i }
        }
        if (at < 0) return
        cuts += at
        splitByCadence(seconds, from, at, split, cuts)
        splitByCadence(seconds, at, to, split, cuts)
    }
}
