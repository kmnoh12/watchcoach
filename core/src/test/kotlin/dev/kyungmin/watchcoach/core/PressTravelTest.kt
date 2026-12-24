package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals

class PressTravelTest {
    private class Motion(profile: ExerciseTrackingProfile, private val noise: java.util.Random? = null) {
        private val detector = ProfiledMotionRepDetector(profile).apply { beginCounting() }
        private var tick = 50L
        val counts = mutableListOf<Long>()

        private fun jitter() = ((noise?.nextGaussian() ?: 0.0) * .06).toFloat()

        private fun sample(acceleration: Double) {
            val sample = SensorSample(tick++ * 20_000_000L, jitter(), jitter(), (9.80665 + acceleration).toFloat() + jitter(), 0f, 0f, 0f, 3)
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

    /** Resting at the top lets the travel axis fade; it could return upside down and lose the rest of the set. */
    @Test fun aPauseAtTheTopDoesNotEndCounting() {
        for (id in listOf("flat_bench", "incline_bench", "smith_incline_bench_press")) {
            val profile = ExerciseTrackingProfiles.resolve(id)
            assertEquals("translation-press-return-family-v9", profile.id)
            for (seed in 1L..8L) for (pause in listOf(100, 200, 300)) {
                val reps = Motion(profile, java.util.Random(seed)).apply {
                    rest(50)
                    repeat(5) { move(-.35); move(.35) }
                    rest(pause)
                    repeat(5) { move(-.35); move(.35) }
                    rest(100)
                }.counts
                assertEquals(10, reps.size, "$id, seed $seed, pause ${pause * 20} ms")
            }
        }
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
