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
    private class Rail(id: String, legacyVersion: Int? = null, val yaw: Boolean = false, prepare: Boolean = true) {
        private val profile = ExerciseTrackingProfiles.resolve(id)
        val detector = ProfiledMotionRepDetector(if (legacyVersion != null) TrackingProfileSnapshot.decode(
            TrackingProfileSnapshot.encode(profile.copy(id = "cycle-axis-return-family-v$legacyVersion"))) else profile)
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

    @Test fun russianTwistCountsEachSideWhenCrossingCenterWithoutStopping() {
        for (firstSide in listOf(-1.0, 1.0)) {
            val rail = Rail("russian_twist", yaw = true)
            rail.leg(firstSide * .95)
            assertTrue(rail.emissions.isEmpty())
            repeat(19) { index ->
                val side = if (index % 2 == 0) -firstSide else firstSide
                rail.leg(side * .95, 126)
                assertEquals(index + 1, rail.emissions.size, "center crossing ${index + 1}")
            }
            rail.leg(0.0)
            rail.pause(10)
            assertEquals(20, rail.emissions.size)
            assertTrue(rail.detector.finishAll().isEmpty())
        }

        val singleSide = Rail("russian_twist", yaw = true)
        repeat(10) {
            singleSide.leg(.95)
            singleSide.leg(0.0)
            singleSide.pause(8)
        }
        assertEquals(10, singleSide.emissions.size)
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
        val current = Rail("pallof_press"); val frozen = Rail("pallof_press", legacyVersion = 7)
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

    @Test fun anIncidentalWristTurnCannotTakeOverARepeatingTranslation() {
        val translationExercises = listOf(
            "pallof_press", "cable_crunch", "cable_seated_crunch", "cable_standing_crunch", "ab_wheel_rollout",
        )
        val expected = mutableMapOf<String, Pair<Int, Int>>()
        val actual = mutableMapOf<String, Pair<Int, Int>>()
        for (id in translationExercises) for (yaw in listOf(false, true)) {
            val translation = Rail(id, legacyVersion = 7, yaw = yaw)
            translation.slide()
            assertTrue(translation.emissions.isNotEmpty(), "$id translation witness")

            val adjusted = Rail(id, yaw = yaw)
            adjusted.leg(.35, 36) // 20 degrees of non-retraced wrist rotation before the first rep.
            adjusted.pause(20)
            assertTrue(adjusted.emissions.isEmpty(), "$id grip adjustment")
            adjusted.slide()
            expected["$id yaw=$yaw"] = translation.emissions.size to translation.detector.finishAll().size
            actual["$id yaw=$yaw"] = adjusted.emissions.size to adjusted.detector.finishAll().size
        }
        assertEquals(expected, actual, "live and end-of-stream translation counts")
    }

    @Test fun noPrepAndAlreadyCountedTranslationCannotSwitchToTheAngularCounterMidSet() {
        for (prepare in listOf(true, false)) {
            val current = Rail("pallof_press", prepare = prepare)
            val frozen = Rail("pallof_press", legacyVersion = 7, prepare = prepare)
            for (r in listOf(current, frozen)) {
                if (prepare) r.slide()
                repeat(5) { r.leg(.9); r.pause(5); r.leg(0.0); r.pause(5) }
            }
            assertTrue(frozen.emissions.isNotEmpty())
            assertEquals(frozen.emissions, current.emissions)
            assertEquals(frozen.detector.finishAll(), current.detector.finishAll())
        }
    }

    @Test fun fixedHandPressWaitsForTheReturnDespiteAnOutwardFoldOrBottomHold() {
        for (id in listOf("decline_push_up", "diamond_push_up", "chest_dip", "weighted_dip", "assisted_dip")) {
            val rail = Rail(id)
            repeat(12) { index ->
                // The wrist can flex, extend a little and flex further while the body is still descending.
                rail.leg(-.07, 12)
                rail.leg(.02, 12)
                rail.leg(-.37, if (index % 2 == 0) 28 else 40)
                rail.pause(18)
                assertEquals(index, rail.emissions.size, "$id going down or staying down")
                rail.leg(.02, 36)
                rail.leg(-.07, 12)
                rail.leg(0.0, 12)
                rail.pause(6)
                assertEquals(index + 1, rail.emissions.size, "$id own return")
            }
            rail.leg(-.55, 45)
            rail.leg(-.31, 30)
            rail.pause(60)
            assertEquals(12, rail.emissions.size)
            assertTrue(rail.detector.finishAll().isEmpty())
        }
    }

    @Test fun fixedHandPressWithoutPreparationOrWithOnlyTranslationRetainsV8() {
        for (prepared in listOf(true, false)) {
            val current = Rail("diamond_push_up", prepare = prepared)
            val old = Rail("diamond_push_up", prepare = prepared, legacyVersion = 8)
            for (rail in listOf(current, old)) {
                rail.slide()
                repeat(4) {
                    rail.leg(.9)
                    rail.pause(5)
                    rail.leg(0.0)
                    rail.pause(5)
                }
            }
            assertTrue(old.emissions.isNotEmpty())
            assertEquals(old.emissions, current.emissions)
            assertEquals(old.detector.finishAll(), current.detector.finishAll())
        }
    }

    @Test fun frozenPeaksStillReportTheOutwardHalf() {
        val r = Rail("sit_up", legacyVersion = 7); r.leg(1.1); r.pause(50)
        assertTrue(r.emissions.isNotEmpty())
    }
}
