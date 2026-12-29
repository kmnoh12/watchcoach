package dev.kyungmin.watchcoach.core

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class LungeReturnTest {
    private val lunges = listOf("bulgarian_split_squat", "walking_lunge_dumbbell", "walking_lunge_barbell",
        "reverse_lunge", "lateral_lunge", "curtsy_lunge")

    // Acceleration is the analytic second derivative of minimum-jerk vertical position.
    // Zero endpoint speed/acceleration lets a bottom hold last arbitrarily without synthesizing a rise.
    private class Rail(id: String, val axis: Int = 2, legacy: Boolean = false) {
        private val p = ExerciseTrackingProfiles.resolve(id)
        val detector = ProfiledMotionRepDetector(if (legacy) TrackingProfileSnapshot.decode(TrackingProfileSnapshot.encode(
            p.copy(id = "vertical-press-return-family-v1"))) else p)
        val emissions = mutableListOf<Long>()
        var t = 1_000_000_000L
        private fun sample(a: Double): SensorSample {
            val xyz = FloatArray(3); xyz[axis] = (9.80665 + a).toFloat(); t += 20_000_000L
            return SensorSample(t,xyz[0],xyz[1],xyz[2],0f,0f,0f,3)
        }
        init { detector.beginCounting(); detector.prime(List(100) { sample(0.0) }) }
        fun step(a: Double) { if (detector.add(sample(a)) != null) emissions += t }
        fun hold(n: Int) { repeat(n) { step(0.0) } }
        fun leg(height: Double, n: Int) {
            for (i in 1..n) {
                val u = (i-.5)/n; val seconds = n*.02
                step(height * 60*u*(1-u)*(1-2*u)/(seconds*seconds))
            }
        }
    }

    @Test fun repeatedWalkingBouncesStopCountingButTheNextFullLungeCounts() {
        for (id in lunges - "bulgarian_split_squat") {
            val r = Rail(id)
            repeat(30) { i ->
                repeat(40) { j ->
                    val phase = 2 * kotlin.math.PI * (i * 40 + j) / 40
                    r.step(.025 * (2 * kotlin.math.PI / .8).let { it * it } * kotlin.math.cos(phase))
                }
            }
            assertTrue(r.emissions.size <= 1, id)
            val before = r.emissions.size
            r.hold(100)
            r.leg(-.36, 53); r.leg(.36, 64); r.hold(10)
            assertEquals(before + 1, r.emissions.size, id)
        }
    }

    @Test fun descendingStrokeCountsInItsOwnRiseIncludingRepsBeyondTarget() {
        for ((j,id) in lunges.withIndex()) {
            val r = Rail(id, j%3)
            repeat(12) { i ->
                r.leg(-.36, if (i%2 == 0) 53 else 68)
                assertEquals(i, r.emissions.size, "$id descent $i")
                r.leg(.36, if (i%2 == 0) 64 else 49); r.hold(3)
                assertEquals(i+1,r.emissions.size,"$id rise $i")
            }
            r.hold(100); assertEquals(12,r.emissions.size); assertTrue(r.detector.finishAll().isEmpty())
        }
    }

    @Test fun stoppingAtTheBottomIsNotStandingUpAndEndingDoesNotFillInTheRise() {
        val r = Rail("reverse_lunge"); r.leg(-.40, 60); r.hold(100)
        assertTrue(r.emissions.isEmpty()); assertNull(r.detector.finish())
        r.leg(.40, 60); r.hold(10); assertEquals(1,r.emissions.size)
    }

    @Test fun interruptedOrExpiredDescentCannotBeJoinedToTheNextAscent() {
        for (gap in listOf(true, false)) {
            val r = Rail("reverse_lunge"); r.leg(-.40, 60)
            if (gap) r.t += 500_000_000L else r.hold(415)
            r.leg(.40, 60); r.hold(10)
            assertTrue(r.emissions.isEmpty(), "no crossing the interruption or cycle limit")
            r.leg(-.40, 60); r.leg(.40, 60); r.hold(10)
            assertEquals(1, r.emissions.size, "new full lunge")
        }
    }

    @Test fun smallReboundAfterADeepDescentDoesNotCompleteThePair() {
        val r = Rail("reverse_lunge"); r.leg(-.40, 60); r.hold(25); r.leg(.12, 60); r.hold(100)
        assertTrue(r.emissions.isEmpty()); assertTrue(r.detector.finishAll().isEmpty())
    }

    @Test fun upwardFirstControlsAndFrozenLungeAreNotRephased() {
        for (id in listOf("dumbbell_shoulder_press", "step_up", "cossack_squat")) {
            val live = Rail(id); val old = Rail(id, legacy = true)
            for (r in listOf(live, old)) repeat(6) { r.leg(.36,60); r.leg(-.36,60) }
            assertEquals(6,old.emissions.size); assertEquals(old.emissions, live.emissions)
        }
        val old = Rail("reverse_lunge", legacy = true); old.leg(-.36,60); old.leg(.36,60)
        assertTrue(old.emissions.isEmpty(), "v1 used to wait for the next descent")
    }
}
