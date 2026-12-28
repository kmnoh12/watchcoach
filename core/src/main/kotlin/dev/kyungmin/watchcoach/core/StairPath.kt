package dev.kyungmin.watchcoach.core

import kotlin.math.abs
import kotlin.math.pow

/**
 * Which way each step on real stairs went, told live: one step is one stair up, one stair down, or level ground.
 * One stair is about as high as the noise of air pressure, so a few steps are weighed together, and a step is only
 * given out once it is settled: what was given out never changes. [ClimbMeter] keeps measuring the floors on its own.
 * All times are the sensors' own, in milliseconds.
 */
class StairPath(private val settle: Int = 4, private val sure: Double = 6.0) {
    /** The steps still open, oldest first, with where they put the walker and how badly the pressure fits. */
    private class Guess(val open: IntArray, val last: Int, val height: Double, val base: Double, val stair: Double, val cost: Double)
    private class Air(val atMs: Long, val altitude: Double)

    private val air = ArrayDeque<Air>()
    private val waiting = ArrayDeque<Long>()
    private var before: Long? = null
    private var reading: Air? = null // the last step that was read
    private var lateMs = 0L // how late this watch hands steps over
    private var guesses = listOf<Guess>()
    private var last = 0
    private var stair = STEP_METERS

    fun pressure(atMs: Long, hPa: Float): List<Int> {
        if (!hPa.isFinite() || hPa !in 300f..1100f || atMs < (air.lastOrNull()?.atMs ?: 0)) return emptyList()
        air.addLast(Air(atMs, 44_330.0 * (1 - (hPa / 1013.25).pow(1 / 5.255))))
        while (atMs - air.first().atMs > KEPT_MS) air.removeFirst()
        val given = read().toMutableList()
        val latest = waiting.lastOrNull() ?: before ?: return given
        if (atMs - latest > IDLE_MS + lateMs) given += finish() // standing still: nothing more will tell
        return given
    }

    /** [count] steps up to [atMs]; a watch may report several at once and late. */
    fun steps(atMs: Long, count: Int = 1): List<Int> {
        if (count <= 0) return emptyList()
        val from = waiting.lastOrNull() ?: before
        val each = (from?.let { (atMs - it) / count } ?: STRIDE_MS).coerceIn(0, STRIDE_MS)
        air.lastOrNull()?.let { lateMs = maxOf(lateMs - 20, (it.atMs - atMs + (count - 1) * each).coerceIn(0, 10_000)) }
        for (k in count - 1 downTo 0) waiting.addLast(maxOf(atMs - k * each, from ?: 0))
        return read()
    }

    /** A pause or the end: the open steps are given out as they look now. */
    fun finish(): List<Int> {
        val given = read(true) + (guesses.minByOrNull { it.cost }?.open?.toList() ?: emptyList())
        settleOn(guesses.minByOrNull { it.cost })
        reading = null
        return given
    }

    private fun settleOn(best: Guess?) {
        best?.let { last = it.last; stair = it.stair }
        guesses = emptyList()
    }

    private fun read(all: Boolean = false): List<Int> {
        val given = mutableListOf<Int>()
        while (waiting.isNotEmpty()) {
            val at = waiting.first()
            // one swing of the arm, a step back to a step ahead, takes the arm's own height out
            val next = waiting.getOrNull(1)?.let { minOf(it, at + WINDOW_MS) } ?: (at + STRIDE_MS)
            val newest = air.lastOrNull()?.atMs ?: break
            if (!all && (newest < next || waiting.size < 2 && newest < at + STRIDE_MS + lateMs)) break
            val from = maxOf(before ?: 0, at - WINDOW_MS)
            val around = air.filter { it.atMs in from..next }.ifEmpty { listOf(air.minBy { abs(it.atMs - at) }) }
            waiting.removeFirst(); before = at
            // A ride is sustained, unlike a single noisy swing. Use only readings already available.
            val recent = air.filter { it.atMs in at - 3_500..next }
            val carried = (recent.size > 5 && recent.last().atMs - recent.first().atMs >= 3_000 &&
                abs(speed(recent)) > .7) || (around.size > 3 && around.last().atMs - around.first().atMs >= 800 &&
                abs(speed(around)) > CARRIED_SPEED)
            given += place(Air(at, around.sumOf { it.altitude } / around.size), carried)
        }
        return given
    }

    /** Metres per second up, the straight line through [list]. */
    private fun speed(list: List<Air>): Double {
        val time = list.map { it.atMs / 1000.0 }.average(); val height = list.map { it.altitude }.average()
        return list.sumOf { (it.atMs / 1000.0 - time) * (it.altitude - height) } / list.sumOf { (it.atMs / 1000.0 - time).pow(2) }
    }

    private fun place(now: Air, carried: Boolean): List<Int> {
        val from = reading
        reading = now
        val given = mutableListOf<Int>()
        val moved = if (from == null) 0.0 else now.altitude - from.altitude
        val lift = carried || from != null && abs(moved) > maxOf(LIFT_METERS, LIFT_SPEED * (now.atMs - from.atMs) / 1000.0)
        if (from != null && (lift || now.atMs - from.atMs > IDLE_MS)) {
            guesses.minByOrNull { it.cost }?.let { given += it.open.toList(); settleOn(it) }
        }
        if (lift) return given // carried, not walked
        if (guesses.isEmpty()) {
            // off from where he stood: the height just before this step
            val stood = air.filter { it.atMs in now.atMs - IDLE_MS..now.atMs - STRIDE_MS && it.atMs > (from?.atMs ?: 0) }
            val base = if (stood.isEmpty()) from ?: now else Air(0, stood.sumOf { it.altitude } / stood.size)
            guesses = listOf(Guess(IntArray(0), last, 0.0, base.altitude, stair, 0.0))
        }
        guesses = guesses.flatMap { guess ->
            (-1..1).map { way ->
                // the reading is averaged over the stride, so half a stair's turn is still in it
                val height = guess.height + way * guess.stair
                val miss = now.altitude - guess.base - height
                val turn = when (abs(way - guess.last)) { 0 -> 0.0; 1 -> TURN; else -> BACK }
                Guess(guess.open + way, way, height, guess.base + DRIFT * miss, (guess.stair + LEARN * way * miss).coerceIn(.13, .21),
                    guess.cost + turn + miss * miss / (2 * NOISE * NOISE))
            }
        }.sortedBy { it.cost }.take(GUESSES)
        while (guesses.first().open.isNotEmpty()) {
            val best = guesses.first()
            val way = best.open.first()
            val other = guesses.firstOrNull { it.open.first() != way }
            if (best.open.size <= settle && (best.open.size < 3 || other != null && other.cost - best.cost < sure)) break
            given += way
            guesses = guesses.filter { it.open.first() == way }.map { Guess(it.open.copyOfRange(1, it.open.size), it.last, it.height, it.base, it.stair, it.cost - best.cost) }
        }
        return given
    }

    private companion object {
        const val STRIDE_MS = 600L
        const val WINDOW_MS = 1_000L
        const val IDLE_MS = 2_500L
        const val KEPT_MS = 30_000L
        const val NOISE = .11 // metres left in a reading
        const val TURN = 2.5
        const val BACK = 6.0 // up straight into down hardly happens: there is a landing between
        const val DRIFT = .12
        const val LEARN = .02
        const val LIFT_METERS = .6 // between two steps
        const val LIFT_SPEED = .8
        const val CARRIED_SPEED = 1.2 // a step taken inside a lift; one reading is too noisy to tell slower lifts
        const val GUESSES = 60
    }
}

/**
 * The live steps of one cardio attempt on their way to the phone. Every message says how many steps there are in all and
 * how the latest ones went, so a lost, repeated or late message does no harm.
 */
data class LiveStairs(val attemptId: String, val total: Int = 0, val tail: String = "") {
    fun plus(ways: List<Int>) = if (ways.isEmpty()) this else
        copy(total = total + ways.size, tail = (tail + ways.joinToString("") { if (it > 0) "u" else if (it < 0) "d" else "f" }).takeLast(TAIL))

    /** What to show after [next] arrived: never fewer steps of the same attempt. */
    fun newer(next: LiveStairs) = if (next.attemptId == attemptId && next.total <= total) this else next

    fun encode() = "1|$attemptId|$total|$tail"

    companion object {
        const val PATH = "/watchcoach/stairs"
        private const val TAIL = 40

        fun decode(raw: String): LiveStairs? {
            val part = raw.split('|')
            if (part.size < 4 || part[0] != "1" || part[1].isEmpty()) return null
            val total = part[2].toIntOrNull()?.takeIf { it >= 0 } ?: return null
            return LiveStairs(part[1], total, part[3]).takeIf { it.tail.length == minOf(total, TAIL) && it.tail.all { c -> c in "ufd" } }
        }
    }
}
