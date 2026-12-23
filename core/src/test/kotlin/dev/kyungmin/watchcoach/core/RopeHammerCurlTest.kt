package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals

class RopeHammerCurlTest {
    private val rope = ExerciseTrackingProfiles.resolve("rope_hammer_curl")

    private fun count(profile: ExerciseTrackingProfile, degrees: Double, steps: Int = 100, returnToStart: Boolean = true, prior: Double? = null): Int {
        val detector = ProfiledMotionRepDetector(profile)
        detector.beginCounting()
        var n = 0
        var time = 0L
        fun sample(angle: Double, speed: Double) {
            time += 20_000_000L
            if (detector.add(SensorSample(time, (9.81 * sin(angle)).toFloat(), 0f,
                    (9.81 * cos(angle)).toFloat(), 0f, speed.toFloat(), 0f, 3)) != null) n++
        }
        repeat(50) { sample(0.0, 0.0) }
        if (prior != null) {
            val amplitude = prior * PI / 360
            for (i in 1..100) {
                val phase = 2 * PI * i / 100
                sample(amplitude * (1 - cos(phase)), amplitude * PI * sin(phase))
            }
            repeat(50) { sample(0.0, 0.0) }
        }
        val half = degrees * PI / 360
        for (i in 1..(if (returnToStart) steps else steps / 2)) {
            val phase = 2 * PI * i / steps
            sample(half * (1 - cos(phase)), half * 100 * PI / steps * sin(phase))
        }
        repeat(50) { sample(if (returnToStart) 0.0 else 2 * half, 0.0) }
        return n + detector.finishAll().size
    }

    @Test fun sustainedShallowReturnIsSpecificToNewRopeProfile() {
        assertEquals(1, count(TrackingProfileSnapshot.decode(TrackingProfileSnapshot.encode(rope)), 55.0))
        assertEquals(0, count(rope.copy(id = "flexion-extension-pose-v5"), 55.0))
        assertEquals(0, count(ExerciseTrackingProfiles.resolve("hammer_curl"), 55.0))
        assertEquals(1, count(rope, 85.0))
    }

    @Test fun smallArcMustResembleLastCompletedRepOnlyFromV7() {
        assertEquals(2, count(rope.copy(id = "flexion-extension-pose-v6"), 55.0, prior = 90.0))
        assertEquals(1, count(rope, 55.0, prior = 90.0))
        assertEquals(2, count(rope, 55.0, prior = 60.0))
    }

    @Test fun shallowFlickSmallMotionAndUnfinishedLiftAreIgnored() {
        assertEquals(0, count(rope, 65.0, steps = 40))
        assertEquals(0, count(rope, 40.0))
        assertEquals(0, count(rope, 55.0, returnToStart = false))
    }
}
