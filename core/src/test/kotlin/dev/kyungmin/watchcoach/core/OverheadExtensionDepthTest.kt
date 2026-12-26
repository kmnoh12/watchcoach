package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals

/** 2026-12-26: rope overhead extensions tilt the wrist only 56-59 degrees in many full reps. */
class OverheadExtensionDepthTest {
    private fun count(exerciseId: String, swingDegrees: Double, heldOffDegrees: Double? = null): Int {
        val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve(exerciseId))
        detector.beginCounting()
        var t = 1_000_000_000L
        // The watch hands over the still hold from before the buzz, as WearWorkoutService does.
        heldOffDegrees?.let { off ->
            val a = off * PI / 180
            detector.prime(List(50) {
                SensorSample(t, 0f, (9.80665 * cos(a)).toFloat(), (9.80665 * sin(a)).toFloat(), 0f, 0f, 0f, 3).also { t += 20_000_000L }
            })
        }
        var counted = 0
        fun feed(angle: Double, rate: Double) {
            val sample = SensorSample(t, 0f, (9.80665 * cos(angle)).toFloat(), (9.80665 * sin(angle)).toFloat(), rate.toFloat(), 0f, 0f, 3)
            if (detector.add(sample) != null) counted++
            t += 20_000_000L
        }
        repeat(50) { feed(0.0, 0.0) }
        val w = 2 * PI / 2.5
        val half = swingDegrees * PI / 180 / 2
        for (i in 0 until 1250) feed(half * (1 - cos(w * i * 0.02)), half * w * sin(w * i * 0.02))
        repeat(100) { feed(0.0, 0.0) }
        return counted + detector.finishAll().size
    }

    @Test fun shallowOverheadRepsCount() = assertEquals(10, count("rope_overhead_extension", 56.0))

    @Test fun aStillHoldOffTheWorkingPoseDoesNotHideReps() =
        assertEquals(10, count("rope_overhead_extension", 56.0, heldOffDegrees = -25.0))

    @Test fun otherExtensionsStillNeedTheFullSwing() = assertEquals(0, count("cable_pushdown", 52.0))
}
