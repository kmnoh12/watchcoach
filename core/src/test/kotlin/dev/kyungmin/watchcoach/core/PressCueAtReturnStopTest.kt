package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Note #43 (watch 0.2.34): on machine chest presses the buzz came before the handles were back. The press path
 * releases a rep while the handles are still braking. From press v8 the cue waits for the measured stop of the
 * earlier returns in the set; counts and event times do not move. Benches keep their cue for now.
 * Seated chest presses moved to a share of the set's tempo on 2026-12-13 ([PressTempoCue]); inclines and declines
 * keep the stop measurement. Recorded sets: RecordedPressCueTest.
 */
class PressCueAtReturnStopTest {
    private val step = 20_000_000L

    /** Straight rail with zero speed at both ends, [dwell] samples resting at the chest between reps. */
    private fun rail(half: Int, dwell: Int, reps: Int, pitch: Double, travel: Double = .36, slope: Double = 30.0):
        Pair<List<SensorSample>, List<Pair<Long, Long>>> {
        val out = ArrayList<SensorSample>()
        val marks = ArrayList<Pair<Long, Long>>() // (return end, next push start)
        var i = 0
        fun add(u: Double, back: Boolean, moving: Boolean) {
            val halfSeconds = half * .02
            val angle = Math.toRadians(pitch)
            val theta = angle * (u - sin(2 * PI * u) / (2 * PI))
            val omega = if (moving) angle * (1 - cos(2 * PI * u)) / halfSeconds * (if (back) -1 else 1) else 0.0
            val accel = if (moving) travel * 2 * PI * sin(2 * PI * u) / (halfSeconds * halfSeconds) else 0.0
            val rail = Math.toRadians(slope)
            val x = cos(rail) * accel
            val z = sin(rail) * accel + 9.80665
            out += SensorSample((i++ + 1) * step, (cos(theta) * x - sin(theta) * z).toFloat(), 0f,
                (sin(theta) * x + cos(theta) * z).toFloat(), 0f, omega.toFloat(), 0f, 3)
        }
        repeat(150) { add(0.0, false, false) }
        repeat(reps) {
            for (k in 0 until half) add(k.toDouble() / half, false, true)
            for (k in 0 until half) add(1 - k.toDouble() / half, true, true)
            val end = i * step
            repeat(dwell) { add(0.0, false, false) }
            marks += end to i * step
        }
        repeat(150) { add(0.0, false, false) }
        return out to marks
    }

    private fun cues(samples: List<SensorSample>, exercise: String, id: String? = null): List<Long> {
        val p = ExerciseTrackingProfiles.resolve(exercise).let { if (id == null) it else it.copy(id = id) }
        val d = ProfiledMotionRepDetector(p)
        d.beginCounting(); d.prime(samples.take(150))
        return samples.drop(150).mapNotNull { s -> d.add(s)?.let { s.timestampNs + it.cueDelayMs * 1_000_000L } }
    }

    @Test fun chestPressAndBenchCuesLandWhenTheReturnStops() {
        for (pitch in listOf(-40.0, 0.0, 40.0)) {
            val (samples, marks) = rail(half = 50, dwell = 30, reps = 8, pitch = pitch)
            for (exercise in listOf("machine_chest_press_plate", "chest_press", "incline_machine_chest_press_plate",
                "decline_machine_chest_press")) {
                val c = cues(samples, exercise)
                assertEquals(marks.size, c.size, "$exercise pitch $pitch")
                c.forEachIndexed { i, cue ->
                    val (end, next) = marks[i]
                    assertTrue(cue < next, "$exercise rep ${i + 1} cue after the next push started")
                    // The first three reps use a fixed hold-back until three stops are measured in this set.
                    assertTrue(cue >= end - (if (i < 3) 400_000_000L else 0L),
                        "$exercise pitch $pitch rep ${i + 1} cue ${(cue - end) / 1_000_000} ms from the return stop")
                }
            }
        }
    }

    @Test fun benchesKeepTheirCueTimes() {
        val (samples, _) = rail(half = 65, dwell = 30, reps = 6, pitch = 40.0)
        // The flat machine bench holds its cue back from translation press v6 (BenchCueAtReturnStopTest); saved v5 does not.
        for ((exercise, id) in listOf("flat_machine_bench_press" to "translation-press-return-family-v5", "smith_flat_bench_press" to null)) {
            val p = ExerciseTrackingProfiles.resolve(exercise).let { if (id == null) it else it.copy(id = id) }
            val d = ProfiledMotionRepDetector(p); d.beginCounting(); d.prime(samples.take(150))
            assertTrue(samples.drop(150).mapNotNull { d.add(it)?.cueDelayMs }.all { it == 0L }, exercise)
        }
    }

    @Test fun savedVersionsKeepTheirCueTimes() {
        val (samples, _) = rail(half = 65, dwell = 30, reps = 6, pitch = 0.0)
        val p = ExerciseTrackingProfiles.resolve("machine_chest_press_plate").copy(id = "press-return-family-v7")
        val d = ProfiledMotionRepDetector(p); d.beginCounting(); d.prime(samples.take(150))
        val delays = samples.drop(150).mapNotNull { d.add(it)?.cueDelayMs }
        assertEquals(6, delays.size)
        assertTrue(delays.all { it == 0L })
    }
}
