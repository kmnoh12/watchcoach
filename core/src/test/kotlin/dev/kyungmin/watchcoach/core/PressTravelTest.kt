package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals

class PressTravelTest {
    private class Motion(profile: ExerciseTrackingProfile) {
        private val detector = ProfiledMotionRepDetector(profile).apply { beginCounting() }
        private var tick = 50L
        val counts = mutableListOf<Long>()

        private fun sample(acceleration: Double) {
            val sample = SensorSample(tick++ * 20_000_000L, 0f, 0f, (9.80665 + acceleration).toFloat(), 0f, 0f, 0f, 3)
            val event = detector.add(sample) ?: return
            if (VerticalRepAmplitude.accepts(event) || !vertical) counts += event.endTimestampNs
        }

        private val vertical = profile.family == MotionFamily.VERTICAL_PRESS_RETURN

        fun rest(samples: Int) = repeat(samples) { sample(0.0) }

        fun move(metres: Double, samples: Int = 55) {
            val seconds = samples * .02
            repeat(samples) { sample(metres * 2 * PI / (seconds * seconds) * sin(2 * PI * it / samples)) }
        }
    }

    @Test fun slowFirstDescentCountsOnlyAfterThePress() {
        val profile = ExerciseTrackingProfiles.resolve("incline_bench")
        val old = DetectorCompatibility.forPhone(profile, emptySet())
        assertEquals("translation-press-return-family-v7", old.id)
        fun run(p: ExerciseTrackingProfile) = Motion(p).apply {
            rest(50)
            move(-.30, 90)
            assertEquals(0, counts.size)
            move(.30)
            repeat(4) { move(-.30); move(.30) }
            rest(150)
        }.counts
        val current = run(profile)
        assertEquals(5, current.size)
        assertEquals(current.drop(1), run(old))
    }

    @Test fun smallLiftBeforePuttingHandlesDownIsNotAPress() {
        val profile = ExerciseTrackingProfiles.resolve("machine_shoulder_press_plate")
        val old = DetectorCompatibility.forPhone(profile, setOf("still-shoulder-return"))
        assertEquals("vertical-press-return-family-v3", old.id)
        fun run(p: ExerciseTrackingProfile) = Motion(p).apply {
            rest(50)
            repeat(4) { move(.40); move(-.40) }
            move(.04, 40)
            move(-.40)
            rest(150)
        }.counts
        val previous = run(old)
        assertEquals(5, previous.size)
        assertEquals(previous.dropLast(1), run(profile))
    }
}
