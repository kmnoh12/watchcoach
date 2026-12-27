package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OpeningMotionTest {
    @Test fun settlingOnTheHandleIsNotARep() {
        for (change in DetectorCompatibility.gripGuards) for (exercise in change.exercises) {
            val profile = ExerciseTrackingProfiles.resolve(exercise)
            for (primed in listOf(false, true)) for (regrip in listOf(false, true)) {
                val detector = ProfiledMotionRepDetector(profile)
                var time = 1_000_000_000L
                var angle = 0.0
                fun sample(rate: Double): SensorSample {
                    angle += rate * 0.02
                    time += 20_000_000L
                    return SensorSample(time, 0f, (9.81 * sin(angle)).toFloat(), (9.81 * cos(angle)).toFloat(),
                        rate.toFloat(), 0f, 0f, 3)
                }
                if (primed) detector.prime(List(60) { sample(0.0) }) else detector.beginCounting()
                repeat(250) { i ->
                    val rate = when {
                        i < 30 -> 1.7 * sin(PI * i / 30)
                        regrip && i in 55..69 -> 0.55 * sin(PI * (i - 55) / 15)
                        regrip && i in 70..84 -> -0.55 * sin(PI * (i - 70) / 15)
                        else -> 0.0
                    }
                    assertEquals(null, detector.add(sample(rate)), "$exercise primed=$primed regrip=$regrip")
                }
                assertTrue(detector.finishAll().isEmpty(), exercise)
            }
        }
    }

    @Test fun aReturnOrIndependentAccelerationCanStartCounting() {
        val motion = OpeningMotion()
        fun sample(step: Int, rate: Float, magnitude: Float = 9.81f) =
            motion.observe(SensorSample(step * 20_000_000L, 0f, 0f, magnitude, 0f, rate, 0f, 3))
        sample(1, 0f)
        sample(2, -1f)
        sample(3, -1f)
        assertFalse(motion.confirmed)
        sample(4, 1f)
        assertTrue(motion.confirmed)
        motion.reset()
        assertFalse(motion.confirmed)
        sample(5, 0f)
        sample(6, 0f, 10.2f)
        assertTrue(motion.confirmed)
    }
}
