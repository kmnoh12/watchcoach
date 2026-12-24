package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Machine fly, multi-axis v6: a set that picks up pace or stops for breath keeps every rep. Synthetic sets. */
class MachineFlyPaceTest {
    private val current = ExerciseTrackingProfiles.resolve("machine_fly")
    private val v5 = DetectorCompatibility.forPhone(current, setOf("settled-fly-start"))

    private class Result(val count: Int, val offPhase: Int)

    /** Each rep is (seconds, size, rest after it in seconds). Counts must come in the return half or just after it. */
    private fun run(profile: ExerciseTrackingProfile, reps: List<Triple<Double, Double, Double>>, side: Int = 1): Result {
        val detector = ProfiledMotionRepDetector(profile, side)
        val events = mutableListOf<ProfiledMotionRepEvent>()
        val windows = mutableListOf<LongRange>()
        var t = 1_000_000_000L
        fun feed(rate: Double) {
            detector.add(SensorSample(t, 0f, 0f, 9.81f, (.2 * rate).toFloat(), (side * .9 * rate).toFloat(), (side * .3 * rate).toFloat(), 3))
                ?.let(events::add)
            t += 20_000_000L
        }
        repeat(50) { feed(0.0) }
        for ((seconds, size, rest) in reps) {
            val n = (seconds / .02).toInt()
            val start = t
            repeat(n) { feed(size * 4.0 / seconds * sin(2 * PI * it / n)) }
            windows += (start + n * 10_000_000L)..(t + 300_000_000L)
            repeat((rest / .02).toInt()) { feed(0.0) }
        }
        repeat(100) { feed(0.0) }
        events += detector.finishAll()
        return Result(events.size, events.count { e -> windows.none { e.endTimestampNs in it } })
    }

    @Test fun reallyFasterRepsAfterTheSeventhAllCount() {
        val reps = List(7) { Triple(2.8, 1.0, .1) } + List(6) { Triple(1.4, .9, .05) }
        for (side in listOf(1, -1)) {
            val out = run(current, reps, side)
            assertEquals(13, out.count)
            assertEquals(0, out.offPhase)
        }
        assertTrue(run(v5, reps).count < 13, "v5 took two fast reps for one")
    }

    @Test fun aBreatherAtTheHandlesDoesNotSwallowTheNextRep() {
        for (rest in listOf(3.5, 5.0, 6.5)) {
            val reps = List(10) { Triple(2.8, 1.0, if (it == 6) rest else .1) }
            val out = run(current, reps)
            assertEquals(10, out.count, "rest $rest")
            assertEquals(0, out.offPhase)
            assertEquals(9, run(v5, reps).count, "rest $rest")
        }
    }

    @Test fun anEvenSetReadsTheSameAsBefore() {
        val reps = List(12) { Triple(2.8, 1.0, .1) }
        assertEquals(12, run(current, reps).count)
        assertEquals(12, run(v5, reps).count)
    }

    @Test fun olderPhonesKeepTheirVersion() {
        assertEquals("multi-axis-return-family-v6", current.id)
        assertEquals("multi-axis-return-family-v5", v5.id)
        assertEquals("multi-axis-return-family-v4", DetectorCompatibility.forPhone(current, emptySet()).id)
    }
}
