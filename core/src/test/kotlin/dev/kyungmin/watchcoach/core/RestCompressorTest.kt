package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RestCompressorTest {
    private val step = 20_000_000L
    private fun sample(t: Long, gyro: Float) = SensorSample(t, 0f, 0f, 9.81f, gyro, 0f, 0f, 3)

    private fun run(armed: Boolean): Pair<RestCompressor, List<SensorSample?>> {
        val rest = RestCompressor().also { it.armed = armed }
        // 1 s of motion, 5 s still, 1 s of motion.
        val out = (1..350).map { rest.map(sample(it * step, if (it in 51..300) 0f else 1f)) }
        return rest to out
    }

    @Test
    fun aLongRestIsCutFromTheClockAndTimesMapBack() {
        val (rest, out) = run(armed = true)
        val seen = out.filterNotNull()
        assertTrue(seen.size < 350)
        assertTrue(seen.zipWithNext().all { (a, b) -> b.timestampNs - a.timestampNs == step })
        assertNull(out[200])
        assertEquals(350 * step, rest.toReal(seen.last().timestampNs))
        assertEquals(20 * step, rest.toReal(20 * step))
    }

    @Test
    fun beforeTheFirstRepNothingIsCut() {
        assertFalse(run(armed = false).second.any { it == null })
    }

    @Test
    fun onlyAPhoneThatReadsItAndACheckedEngineGetTheMark() {
        fun id(exercise: String, knows: Set<String> = DetectorCompatibility.announced) =
            DetectorCompatibility.forPhone(ExerciseTrackingProfiles.resolve(exercise), knows).id
        assertTrue("+rest1" in id("machine_fly"))
        assertFalse("+rest1" in id("machine_fly", DetectorCompatibility.announced - DetectorCompatibility.REST_CHANGE))
        for (exercise in listOf("smith_flat_bench_press", "cable_seated_row")) {
            assertTrue("+rest1" in id(exercise), exercise)
            assertFalse("+rest1" in id(exercise, DetectorCompatibility.announced - DetectorCompatibility.REST_CHANGE), exercise)
        }
        for (excluded in listOf("flat_bench", "smith_incline_bench_press", "seated_row", "dumbbell_lateral_raise", "lying_tbar_row")) {
            assertFalse("+rest1" in id(excluded), excluded)
        }
    }
}
