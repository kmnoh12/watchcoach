package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BenchRestTest {
    private val benches = listOf("flat_bench", "smith_flat_bench_press", "smith_incline_bench_press")
    private val beforeSlow = DetectorCompatibility.announced - "slow-bench-return" - "slow-decline-bench" -
        "slow-incline-bench" - "slow-machine-bench"
    private val before = beforeSlow - "flat-bench-rest" - "smith-bench-rest"

    private fun profile(exercise: String, knows: Set<String>) =
        DetectorCompatibility.forPhone(ExerciseTrackingProfiles.resolve(exercise), knows)

    /** Ten reps from the top on a slightly tilted watch. The bar slows down, stands still for 3 s at [stopAt] s, and goes on. */
    private fun count(profile: ExerciseTrackingProfile, stopAt: Double?): Int {
        val detector = ProfiledMotionRepDetector(profile).also { it.beginCounting() }
        val w = 2 * PI / 2.3
        val dt = 0.02
        val ease = 0.3
        var phase = -0.6
        var time = 0.0
        var reps = 0
        while (phase < 10 * 2.3 + 1.0) {
            val x = if (stopAt == null) -1.0 else time - 0.6 - stopAt
            val rate = if (x < 0 || x > 2 * ease + 3) 1.0 else if (x < ease) 1 - x / ease else if (x < ease + 3) 0.0 else (x - ease - 3) / ease
            val change = if (x in 0.0..ease) -1 / ease else if (x in ease + 3..2 * ease + 3) 1 / ease else 0.0
            val moving = phase > 0 && phase < 10 * 2.3
            // Height is 0.2 * cos(w * phase): down first, then up.
            val up = if (!moving) 0.0 else -0.2 * w * w * cos(w * phase) * rate * rate - 0.2 * w * sin(w * phase) * change
            val a = 9.80665 + up
            val turn = if (moving) 0.3 * sin(w * phase) * rate else 0.0
            val sample = SensorSample((1_000_000_000L + time * 1e9).toLong(), (0.2 * a).toFloat(), (0.1 * a).toFloat(), (0.9747 * a).toFloat(),
                turn.toFloat(), 0f, 0f, 3)
            if (detector.add(sample) != null) reps++
            phase += rate * dt
            time += dt
        }
        return reps + detector.finishAll().size
    }

    @Test fun aRestInsideARepLosesNoRep() {
        val stops = (0 until 8).map { 4 * 2.3 + it * 2.3 / 8 }
        for (exercise in benches) {
            val new = profile(exercise, DetectorCompatibility.announced)
            assertEquals(10, count(new, null), exercise)
            assertTrue(stops.all { count(new, it) >= 10 }, exercise)
        }
        // Stopping at the top took a rep from the version before.
        assertEquals(9, count(profile("smith_incline_bench_press", before), stops.first()))
        assertEquals(10, count(profile("smith_incline_bench_press", DetectorCompatibility.announced), stops.first()))
    }

    @Test fun olderPhonesKeepTheirBenchVersion() {
        assertEquals("translation-press-return-family-v10", profile("flat_bench", before).id)
        assertEquals("translation-press-return-family-v7+rest1", profile("smith_flat_bench_press", before).id)
        assertEquals("translation-press-return-family-v7", profile("smith_incline_bench_press", before).id)
        assertEquals("translation-press-return-family-v11+rest1", profile("smith_flat_bench_press", beforeSlow).id)
        assertEquals("translation-press-return-family-v7", profile("decline_barbell_bench_press", beforeSlow).id)
        assertEquals("translation-press-return-family-v9+rest1", profile("incline_bench", beforeSlow).id)
        assertEquals("machine-bench-press-v4+rest1", profile("flat_machine_bench_press", beforeSlow).id)
        assertEquals("translation-press-return-family-v12+rest1+pause1",
            profile("smith_flat_bench_press", DetectorCompatibility.announced).id)
    }

    @Test fun longWeakPressesStillNeedAFullReturn() {
        fun replay(profile: ExerciseTrackingProfile, moving: Boolean): Int {
            val detector = ProfiledMotionRepDetector(profile).also { it.beginCounting() }
            val angularFrequency = 2 * PI / 5.0
            val samples = (0..2225).map { index ->
                val phase = index * 0.02 - 1.5
                val direction = if (profile.exerciseId == "flat_machine_bench_press") 1 else -1
                val up = if (moving && phase >= 0 && phase < 40.0)
                    direction * 0.17 * angularFrequency * angularFrequency * cos(angularFrequency * phase) else 0.0
                val a = 9.80665 + up
                SensorSample(1_000_000_000L + index * 20_000_000L, (0.2 * a).toFloat(), (0.1 * a).toFloat(),
                    (sqrt(0.95) * a).toFloat(), 0f, 0f, 0f, 3)
            }
            detector.prime(samples.take(60))
            return samples.drop(60).count { detector.add(it) != null }
        }

        for (exercise in listOf("flat_bench", "smith_incline_bench_press", "decline_barbell_bench_press",
            "incline_bench", "flat_machine_bench_press")) {
            // Isolate the press detector from rest compression on a continuously slow stroke.
            val current = ExerciseTrackingProfiles.resolve(exercise)
            val previous = profile(exercise, beforeSlow - DetectorCompatibility.REST_CHANGE)
            assertEquals(0, replay(previous, moving = true), exercise)
            assertTrue(replay(current, moving = true) in 7..8, exercise)
            assertEquals(0, replay(current, moving = false), exercise)
        }
    }
}
