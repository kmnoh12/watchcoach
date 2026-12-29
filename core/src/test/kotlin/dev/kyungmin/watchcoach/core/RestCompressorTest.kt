package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.sin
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
    fun weakTranslationPassesButAnEightSecondHoldStillShortens() {
        val motionAware = RestCompressor(motionAware = true).also { it.armed = true }
        val legacy = RestCompressor().also { it.armed = true }
        for (i in 1..350) {
            val t = i * step
            val acceleration = 9.81 + 0.35 * sin(2 * PI * (i - 50) / 300.0)
            val s = if (i <= 50) sample(t, 1f) else sample(t, 0f).copy(accelerationZ = acceleration.toFloat())
            assertEquals(s, motionAware.map(s), "slow sample $i")
            legacy.map(s)
        }
        assertTrue(motionAware.lastSlowMotionNs > 320 * step)
        assertNull(legacy.map(sample(351 * step, 0f)))
        val quiet = (351..750).map { motionAware.map(sample(it * step, 0f)) }
        assertNull(quiet.last())
        val resume = sample(751 * step, 1f)
        val mapped = checkNotNull(motionAware.map(resume))
        assertEquals(checkNotNull(quiet.last { it != null }).timestampNs + step, mapped.timestampNs)
        assertEquals(resume.timestampNs, motionAware.toReal(mapped.timestampNs))
    }

    @Test
    fun aSlowCoherentTurnStillPassesWithConstantAccelerationMagnitude() {
        val rest = RestCompressor(motionAware = true).also { it.armed = true }
        for (i in 1..250) {
            val s = sample(i * step, 0f).copy(gyroscopeZ = .06f)
            assertEquals(s, rest.map(s))
        }
        assertEquals(250 * step, rest.lastSlowMotionNs)
    }

    @Test
    fun onlyAPhoneThatReadsItAndACheckedEngineGetTheMark() {
        fun id(exercise: String, knows: Set<String> = DetectorCompatibility.announced) =
            DetectorCompatibility.forPhone(ExerciseTrackingProfiles.resolve(exercise), knows).id
        assertTrue("+rest1" in id("machine_fly"))
        assertFalse("+rest1" in id("machine_fly", DetectorCompatibility.announced - DetectorCompatibility.REST_CHANGE))
        assertTrue("+rest1" in id("smith_flat_bench_press"))
        assertTrue("+rest2" in id("cable_seated_row"))
        val withoutCompression = DetectorCompatibility.announced - DetectorCompatibility.REST_CHANGE
        assertFalse("+rest1" in id("smith_flat_bench_press", withoutCompression))
        assertFalse("+rest2" in id("cable_seated_row", withoutCompression))
        for (excluded in listOf("flat_bench", "smith_incline_bench_press", "seated_row", "dumbbell_lateral_raise", "lying_tbar_row")) {
            assertFalse("+rest1" in id(excluded), excluded)
        }
    }

    @Test
    fun theNewClockAndTheLongPauseAreNegotiatedWithoutChangingSavedProfiles() {
        val all = DetectorCompatibility.announced
        val legacy = all - DetectorCompatibility.MOTION_AWARE_REST_CHANGE
        val hinge = ExerciseTrackingProfiles.resolve("romanian_deadlift_dumbbell")
        val newHinge = DetectorCompatibility.forPhone(hinge, all)
        val oldHinge = DetectorCompatibility.forPhone(hinge, legacy)
        assertEquals("${hinge.id}+rest2", newHinge.id)
        assertEquals("${hinge.id}+rest1", oldHinge.id)
        assertEquals(hinge, DetectorCompatibility.forPhone(hinge, emptySet()))
        assertEquals(newHinge, TrackingProfileSnapshot.decode(TrackingProfileSnapshot.encode(newHinge)))
        assertEquals(oldHinge, TrackingProfileSnapshot.decode(TrackingProfileSnapshot.encode(oldHinge)))
        assertTrue(DetectorCompatibility.allowsLongMidSetPause(newHinge))
        assertFalse(DetectorCompatibility.allowsLongMidSetPause(oldHinge))

        val bench = ExerciseTrackingProfiles.resolve("flat_machine_bench_press")
        val newBench = DetectorCompatibility.forPhone(bench, all)
        val oldBench = DetectorCompatibility.forPhone(bench, legacy)
        assertEquals("${bench.id}+rest1+pause1", newBench.id)
        assertEquals("${bench.id}+rest1", oldBench.id)
        assertFalse(DetectorCompatibility.motionAwareRest(newBench))
        assertTrue(DetectorCompatibility.allowsLongMidSetPause(newBench))
        assertEquals(bench.id, DetectorCompatibility.withoutRestMarkers(newBench.id))
    }
}
