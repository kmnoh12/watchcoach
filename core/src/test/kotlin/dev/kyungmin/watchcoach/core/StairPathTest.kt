package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.*

/** Made-up stairs and barometer noise: there is no recording of real stairs yet. */
class StairPathTest {
    private class Walk(val ways: List<Int>, val given: List<Int>, val delays: List<Double>) {
        /** Fewest changes that turn one list into the other: a turn told one step late is two of them at most. */
        val errors: Int get() {
            var row = IntArray(given.size + 1) { it }
            ways.forEachIndexed { i, way ->
                val next = IntArray(row.size); next[0] = i + 1
                given.forEachIndexed { j, g -> next[j + 1] = minOf(row[j] + if (g == way) 0 else 1, row[j + 1] + 1, next[j] + 1) }
                row = next
            }
            return row.last()
        }
    }

    private fun Random.gauss(): Double = (1..12).sumOf { nextDouble() } - 6

    /** [batchMs]: how often the step sensor speaks up. [noise]: metres in one of five readings a second. */
    private fun walk(ways: List<Int>, seed: Int, noise: Double = .12, batchMs: Long = 0, paceMs: Int = 560): Walk {
        val path = StairPath()
        val random = Random(seed)
        var t = 10_000L
        val steps = ways.map { t += (paceMs * (1 + .08 * random.gauss())).toLong().coerceAtLeast(250); t }
        val heights = ways.runningFold(0.0) { h, way -> h + way * STEP_METERS }
        fun altitude(at: Long): Double {
            val i = steps.indexOfFirst { it > at }.let { if (it < 0) steps.size else it }
            if (i == steps.size) return heights.last()
            val from = if (i == 0) 10_000L else steps[i - 1]
            return heights[i] + (heights[i + 1] - heights[i]) * ((at - from).toDouble() / (steps[i] - from)).coerceIn(0.0, 1.0)
        }
        val given = mutableListOf<Int>(); val delays = mutableListOf<Double>()
        var weather = 0.0; var told = 0
        var at = 6_000L
        while (at < steps.last() + 12_000) {
            weather += .004 * random.gauss()
            val arm = .1 * sin(PI * at / paceMs)
            val metres = 50 + altitude(at) + weather + noise * random.gauss() + if (at in steps.first()..steps.last()) arm else 0.0
            val hPa = (1013.25 * (1 - metres / 44_330.0).pow(5.255)).toFloat()
            path.pressure(at, hPa).let { list -> list.forEach { given += it; delays += (at - steps[minOf(given.size - 1, steps.lastIndex)]) / 1000.0 } }
            val due = steps.count { it <= at }
            if (due > told && (batchMs == 0L || at / batchMs != (at - 200) / batchMs)) {
                val fresh = if (batchMs == 0L) steps.subList(told, due).flatMap { path.steps(it) } else path.steps(steps[due - 1], due - told)
                fresh.forEach { given += it; delays += (at - steps[minOf(given.size - 1, steps.lastIndex)]) / 1000.0 }
                told = due
            }
            at += 200
        }
        return Walk(ways, given, delays)
    }

    private fun flights(count: Int, flight: Int, landing: Int, way: Int) = List(count) { List(flight) { way } + List(landing) { 0 } }.flatten()

    private val courses = mapOf(
        "up" to flights(1, 60, 0, 1), "down" to flights(1, 60, 0, -1), "level" to List(60) { 0 },
        "upLanding4" to flights(5, 9, 4, 1), "upLanding2" to flights(5, 9, 2, 1), "downLanding4" to flights(5, 9, 4, -1),
        "upThenDown" to flights(2, 9, 4, 1) + flights(2, 9, 4, -1),
    )

    private fun errors(ways: List<Int>, noise: Double = .12, batchMs: Long = 0) = (1..40).map { walk(ways, it, noise, batchMs = batchMs) }
        .let { runs -> runs.sumOf { it.errors }.toDouble() / (ways.size * runs.size) }

    @Test fun plainFlightsAndLevelGroundAreToldRight() {
        for (name in listOf("up", "down", "level")) assertTrue(errors(courses.getValue(name)) < .01, name)
    }

    @Test fun landingsAndTurnsAreFoundThroughTheNoise() {
        for (name in listOf("upLanding4", "downLanding4", "upThenDown")) assertTrue(errors(courses.getValue(name)) < .04, name)
        assertTrue(errors(courses.getValue("upLanding2")) < .06)
        assertTrue(errors(courses.getValue("upThenDown"), noise = .2) < .1)
    }

    @Test fun stepsReportedInLumpsStillGetTheirOwnWay() = assertTrue(errors(courses.getValue("upThenDown"), batchMs = 3_000) < .04)

    @Test fun mostStepsAreToldWithinThreeSeconds() {
        val delays = (1..40).flatMap { walk(courses.getValue("upThenDown"), it).delays }.sorted()
        assertTrue(delays[delays.size / 2] < 2.5 && delays[delays.size * 95 / 100] < 3.5)
    }

    @Test fun everyStepIsToldOnceWhenHeStops() {
        for (seed in 1..20) assertEquals(65, walk(courses.getValue("upLanding4"), seed).given.size)
    }

    private fun hPa(metres: Double) = (1013.25 * (1 - metres / 44_330.0).pow(5.255)).toFloat()

    @Test fun aLiftMakesNoStairs() {
        val path = StairPath(); val given = mutableListOf<Int>()
        var metres = 0.0
        for (at in 0L..80_000L step 200) {
            if (at in 20_000..40_000) metres += .3 // 1.5 m/s
            given += path.pressure(at, hPa(metres))
            if (at % 600 == 0L && (at in 5_000..18_000 || at in 45_000..60_000 || at == 27_000L || at == 30_000L)) given += path.steps(at)
        }
        assertTrue(given.isNotEmpty() && given.all { it == 0 }, given.toString())
    }

    @Test fun sustainedLiftMotionDoesNotTurnSparseStepsIntoStairs() {
        val path = StairPath()
        val given = mutableListOf<Int>()
        for (at in 0L..10_000L step 200) {
            given += path.pressure(at, hPa(at * .0009))
            if (at in 4_000..8_000 && at % 400 == 0L) given += path.steps(at)
        }
        given += path.finish()
        assertTrue(given.all { it == 0 })
    }

    @Test fun aMessageThatIsLostRepeatedOrLateDoesNoHarm() {
        val first = LiveStairs("a").plus(listOf(1, 1, 0))
        val second = first.plus(listOf(-1))
        assertEquals("uufd", second.tail)
        assertEquals(second, LiveStairs.decode(second.encode()))
        assertEquals(second, first.newer(second))
        assertEquals(second, second.newer(first))
        assertEquals(second, second.newer(second))
        assertEquals(LiveStairs("b"), second.newer(LiveStairs("b")))
        val long = LiveStairs("a").plus(List(100) { 1 })
        assertEquals(100, long.total); assertEquals(40, long.tail.length)
        assertEquals(long, LiveStairs.decode(long.encode() + "|later"))
        for (bad in listOf("", "2|a|1|u", "1|a|x|u", "1|a|2|u", "1|a|1|x', 1);", "1||0|")) assertNull(LiveStairs.decode(bad), bad)
    }
}
