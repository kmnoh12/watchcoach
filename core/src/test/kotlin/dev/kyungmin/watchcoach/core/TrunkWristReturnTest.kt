package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class TrunkWristReturnTest {
    private val trunk = listOf("sit_up", "decline_sit_up", "crunch", "cable_crunch", "cable_seated_crunch",
        "cable_standing_crunch", "ab_wheel_rollout", "russian_twist", "woodchopper_cable", "pallof_press")

    /** Independent smooth angular excursion. Timings are measured at add(), not the event's backdated end. */
    private class Rail(id: String, legacy: Boolean = false, val yaw: Boolean = false, prepare: Boolean = true) {
        private val profile = ExerciseTrackingProfiles.resolve(id)
        val detector = ProfiledMotionRepDetector(if (legacy) TrackingProfileSnapshot.decode(
            TrackingProfileSnapshot.encode(profile.copy(id = "cycle-axis-return-family-v7"))) else profile)
        val emissions = mutableListOf<Long>()
        var t = 0L
        var angle = 0.0
        var lateralAcceleration = 0.0
        private fun sample(rate: Double, linear: Double): SensorSample {
            t += 20_000_000L
            val tilt = if (yaw) 0.0 else angle
            return SensorSample(t, (-9.81 * sin(tilt)).toFloat(), (linear + lateralAcceleration).toFloat(), (9.81 * cos(tilt)).toFloat(),
                0f, if (yaw) 0f else rate.toFloat(), if (yaw) rate.toFloat() else 0f, 3)
        }
        init { detector.beginCounting(); if (prepare) detector.prime(List(81) { sample(0.0, 0.0) }) }
        private fun feed(rate: Double, linear: Double = 0.0) {
            if (detector.add(sample(rate, linear)) != null) emissions += t
        }
        fun pause(n: Int) { repeat(n) { feed(0.0) } }
        fun leg(to: Double, n: Int = 63) {
            val start = angle; val delta = to - start
            for (i in 1..n) {
                val u = i.toDouble() / n
                angle = start + delta * (1 - cos(PI * u)) / 2
                feed(delta * PI * sin(PI * u) / (2 * n * .02))
            }
        }
        fun slide() { repeat(650) { i -> feed(0.0, 3.2 * cos(2 * PI * i / 125)) }; pause(100) }
    }

    @Test fun onlyTheReturnCountsEvenWhenTheOutwardPeakIsFollowedByALongHold() {
        for (id in trunk) {
            val r = Rail(id, yaw = id == "russian_twist")
            for (i in 0 until 12) {
                r.leg(if (i % 2 == 0) .95 else .67, if (i % 3 == 0) 47 else 70); r.pause(18)
                assertEquals(i, r.emissions.size, "$id outbound or hold")
                r.leg(0.0, if (i % 2 == 0) 79 else 56); r.pause(4)
                assertEquals(i + 1, r.emissions.size, "$id own return")
            }
            r.leg(.94); r.leg(.42); r.pause(140)
            assertEquals(12, r.emissions.size, "$id incomplete return")
            assertTrue(r.detector.finishAll().isEmpty())
        }
    }

    @Test fun interruptionAtTheFarEndOfAYawStrokeCannotSwapTheTwoEnds() {
        val r = Rail("russian_twist", yaw = true)
        r.leg(.95); r.t += 500_000_000; r.pause(18) // gravity at both ends is identical
        r.leg(0.0); r.pause(12)
        assertTrue(r.emissions.isEmpty(), "unseen reversal")
        repeat(4) { i ->
            r.leg(.95); r.pause(12); assertEquals(i, r.emissions.size, "opposite endpoint")
            r.leg(0.0); r.pause(12); assertEquals(i + 1, r.emissions.size, "new complete stroke")
        }
    }

    @Test fun stationaryGyroLeavesAnObservableTranslationOnItsOriginalPath() {
        val current = Rail("pallof_press"); val frozen = Rail("pallof_press", legacy = true)
        for (r in listOf(current, frozen)) r.slide()
        assertTrue(frozen.emissions.isNotEmpty()); assertEquals(frozen.emissions, current.emissions)
    }

    @Test fun gapWithNoQuietGravityLandmarkRequiresANewObservedDeparture() {
        val r = Rail("russian_twist", yaw = true)
        r.leg(1.0); r.t += 500_000_000; r.lateralAcceleration = 2.0
        r.leg(0.0); assertTrue(r.emissions.isEmpty())
        repeat(4) { i ->
            r.leg(1.0); assertEquals(i, r.emissions.size)
            r.leg(0.0); assertEquals(i+1, r.emissions.size)
        }
    }

    @Test fun noPrepAndAlreadyCountedTranslationCannotSwitchToTheAngularCounterMidSet() {
        for (prepare in listOf(true, false)) {
            val current = Rail("pallof_press", prepare = prepare)
            val frozen = Rail("pallof_press", legacy = true, prepare = prepare)
            for (r in listOf(current, frozen)) {
                if (prepare) r.slide()
                repeat(5) { r.leg(.9); r.pause(5); r.leg(0.0); r.pause(5) }
            }
            assertTrue(frozen.emissions.isNotEmpty())
            assertEquals(frozen.emissions, current.emissions)
            assertEquals(frozen.detector.finishAll(), current.detector.finishAll())
        }
    }

    @Test fun frozenPeaksStillReportTheOutwardHalf() {
        val r = Rail("sit_up", legacy = true); r.leg(1.1); r.pause(50)
        assertTrue(r.emissions.isNotEmpty())
    }
}
