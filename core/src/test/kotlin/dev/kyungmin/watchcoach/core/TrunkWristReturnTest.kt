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

    @Test fun preparedMachineDipCountsItsOwnAngularReturn() {
        val current = Rail("machine_dip")
        repeat(12) { index ->
            current.leg(.41, 54)
            current.pause(17)
            assertEquals(index, current.emissions.size, "descent or bottom hold")
            current.leg(0.0, 63)
            current.pause(8)
            assertEquals(index + 1, current.emissions.size, "observed return")
        }
        current.leg(.41)
        current.leg(.23, 46)
        current.pause(70)
        assertEquals(12, current.emissions.size, "incomplete return")
        assertTrue(current.detector.finishAll().isEmpty())
    }

    @Test fun preparedMachineDipWithTravelCountsTheFirstReturn() {
        val profile = ExerciseTrackingProfiles.resolve("machine_dip")
        val frozen = profile.copy(id = "press-return-family-v5")
        val halfSamples = 65
        val halfSeconds = halfSamples * .02
        val cycleSamples = 2 * halfSamples
        val reps = 6
        fun sample(index: Int, position: Double, velocity: Double, acceleration: Double): SensorSample {
            val pitch = 1.2 + .41 * position * (1 + position) / 2
            val pitchRate = .41 * (.5 + position) * velocity
            val vertical = 9.81 - .18 * acceleration
            return SensorSample(index * 20_000_000L, (-vertical * sin(pitch)).toFloat(), 0f,
                (vertical * cos(pitch)).toFloat(), 0f, pitchRate.toFloat(), 0f, 3)
        }
        val prep = List(81) { sample(it + 1, 0.0, 0.0, 0.0) }
        fun replay(replayProfile: ExerciseTrackingProfile, prepare: Boolean, gyro: Boolean): List<Int> {
            val detector = ProfiledMotionRepDetector(replayProfile)
            detector.beginCounting()
            if (prepare) detector.prime(prep)
            return (0 until reps * cycleSamples + 150).filter { index ->
                val phase = index % cycleSamples
                val back = phase >= halfSamples
                val u = if (index >= reps * cycleSamples) 0.0 else
                    (if (back) cycleSamples - phase else phase).toDouble() / halfSamples
                val position = u * u * u * (10 + u * (-15 + 6 * u))
                val velocity = 30 * u * u * (1 - u) * (1 - u) / halfSeconds
                val acceleration = 60 * u * (1 - u) * (1 - 2 * u) / (halfSeconds * halfSeconds)
                val pitchVelocity = when { !gyro -> 0.0; back -> -velocity; else -> velocity }
                detector.add(sample(82 + index, position, pitchVelocity, acceleration)) != null
            }
        }
        val observed = replay(profile, prepare = true, gyro = true)
        assertEquals(reps, observed.size)
        repeat(reps) { rep ->
            assertTrue(observed[rep] in rep * cycleSamples + halfSamples..(rep + 1) * cycleSamples + 12)
        }
        assertEquals(5, replay(frozen, prepare = true, gyro = true).size, "frozen excursion path misses a return")
        assertEquals(replay(frozen, prepare = false, gyro = true), replay(profile, prepare = false, gyro = true))
        assertEquals(replay(frozen, prepare = true, gyro = false), replay(profile, prepare = true, gyro = false))
    }

    /**
     * Real 2026-10-20 dip set 2, replayed with a preparation hold: the wrist held still in another pose (standing),
     * then rolled about 60 degrees onto the handles. That turn never returns, so v6 kept the excursion counter paused
     * for the whole set (2 of 10 visible cycles). v7 hands the set back after one maximum rep without a return.
     */
    @Test fun machineDipPreparedAwayFromTheHandlesStillCountsItsReps() {
        val profile = ExerciseTrackingProfiles.resolve("machine_dip")
        val v8 = profile.copy(id = "press-return-family-v8")
        val v6 = profile.copy(id = "press-return-family-v6")
        val v5 = profile.copy(id = "press-return-family-v5")
        val reps = 6
        val setupSamples = 60
        fun sample(index: Int, roll: Double, rollRate: Double, position: Double, velocity: Double, acceleration: Double): SensorSample {
            val pitch = 1.2 + .41 * position * (1 + position) / 2
            val pitchRate = .41 * (.5 + position) * velocity
            val vertical = 9.81 - .18 * acceleration
            return SensorSample(index * 20_000_000L, (-vertical * sin(pitch)).toFloat(),
                (vertical * cos(pitch) * sin(roll)).toFloat(), (vertical * cos(pitch) * cos(roll)).toFloat(),
                rollRate.toFloat(), pitchRate.toFloat(), 0f, 3)
        }
        fun replay(replayProfile: ExerciseTrackingProfile, standingRoll: Double, halfSamples: Int = 65, settleSamples: Int = 50): List<Int> {
            val halfSeconds = halfSamples * .02
            val cycleSamples = 2 * halfSamples
            val detector = ProfiledMotionRepDetector(replayProfile)
            detector.beginCounting()
            detector.prime(List(81) { sample(it + 1, standingRoll, 0.0, 0.0, 0.0, 0.0) })
            val lead = setupSamples + settleSamples
            return (0 until lead + reps * cycleSamples + 150).filter { index ->
                val s = if (index < setupSamples) {
                    val u = (index + 1).toDouble() / setupSamples
                    sample(82 + index, standingRoll * (1 + cos(PI * u)) / 2,
                        -standingRoll * PI * sin(PI * u) / (2 * setupSamples * .02), 0.0, 0.0, 0.0)
                } else if (index < lead) sample(82 + index, 0.0, 0.0, 0.0, 0.0, 0.0) else {
                    val i = index - lead
                    val phase = i % cycleSamples
                    val back = phase >= halfSamples
                    val u = if (i >= reps * cycleSamples) 0.0 else
                        (if (back) cycleSamples - phase else phase).toDouble() / halfSamples
                    val position = u * u * u * (10 + u * (-15 + 6 * u))
                    val velocity = 30 * u * u * (1 - u) * (1 - u) / halfSeconds
                    val acceleration = 60 * u * (1 - u) * (1 - 2 * u) / (halfSeconds * halfSeconds)
                    sample(82 + index, 0.0, 0.0, position, if (back) -velocity else velocity, acceleration)
                }
                detector.add(s) != null
            }.map { it - setupSamples - settleSamples }
        }
        val standing = -1.05
        assertTrue(replay(v6, standing).size <= 1, "v6 stays paused behind the unreturned setup turn")
        assertEquals(6, replay(v5, standing).size)
        assertEquals(reps - 1, replay(v8, standing).size)
        val observed = replay(profile, standing)
        assertEquals(replay(v8, standing), observed, "the setup roll must not become a rep")
        // Prepared on the handles, the wrist path still owns the set exactly as in v6.
        assertEquals(replay(v6, 0.0), replay(profile, 0.0))
        assertEquals(reps, replay(profile, 0.0).size)
        // With a faster start the legacy path completes a working stroke during the unreturned
        // setup rotation. It is emitted at handback and is not counted again by the restarted path.
        for ((half, settle) in listOf(50 to 30, 56 to 15)) {
            val before = replay(v8, standing, half, settle)
            val after = replay(profile, standing, half, settle)
            assertEquals(4, before.size)
            assertEquals(5, after.size)
            assertEquals(before, after.drop(1))
        }
    }

    @Test fun preparedPullsAndRaisesFollowTheObservedReturnOnARotatingRail() {
        val exercises = listOf("lying_tbar_row", "cable_upright_row", "straight_arm_pulldown",
            "cable_front_raise", "single_arm_cable_front_raise", "inverted_row")
        val period = 130
        val repeats = 12
        val frequency = 2 * PI / (period * .02)
        fun sample(tick: Int, phase: Double, moving: Boolean, amplitude: Double = .6, lateralTravel: Double = 0.0): SensorSample {
            val pitch = amplitude * (1 - cos(phase))
            val velocity = amplitude * frequency * sin(phase)
            val acceleration = if (moving) .6 * frequency * frequency * cos(phase) else 0.0
            return SensorSample(tick * 20_000_000L, (-9.81 * sin(pitch) + .4 * acceleration).toFloat(), (lateralTravel * acceleration).toFloat(),
                (9.81 * cos(pitch) - .4 * velocity * velocity).toFloat(), 0f, velocity.toFloat(), 0f, 3)
        }
        fun replay(profile: ExerciseTrackingProfile, tailAmplitude: Double = .6, travel: Double = 0.0, ramp: Int = 130): List<Int> {
            val detector = ProfiledMotionRepDetector(profile)
            detector.beginCounting()
            detector.prime(List(200) { sample(it + 1, 0.0, false) })
            val count = repeats * period
            val emissions = (1..count + 150).filter { tick ->
                val moving = tick <= count
                val amplitude = if (tick <= 8 * period) .6 else tailAmplitude
                detector.add(sample(200 + tick, if (moving) frequency * .02 * tick else 0.0, moving, amplitude, if (tick > ramp) travel else 0.0)) != null
            }
            assertTrue(detector.finishAll().isEmpty(), profile.exerciseId)
            return emissions
        }
        for (id in exercises) {
            val profile = ExerciseTrackingProfiles.resolve(id)
            val current = replay(profile)
            assertEquals(repeats, current.size, id)
            for (rep in 0 until repeats) {
                assertTrue(current[rep] in rep * period + period / 2..(rep + 1) * period + 12, id)
            }
            val frozen = TrackingProfileSnapshot.decode(
                TrackingProfileSnapshot.encode(profile.copy(id = "cycle-axis-return-family-v13")),
            )
            assertEquals("cycle-axis-return-family-v13", frozen.id)
            assertTrue(replay(frozen) != current, id)
        }
        for (id in exercises) {
            val profile = ExerciseTrackingProfiles.resolve(id)
            val old = replay(profile.copy(id = "cycle-axis-return-family-v15"), .12, 1.3, ramp = 128)
            val current = replay(profile, .12, 1.3, ramp = 128)
            assertEquals(10, old.size, id)
            assertEquals(repeats, current.size, "$id: $current")
            current.forEachIndexed { rep, at ->
                assertTrue(at in rep * period + period / 2..(rep + 1) * period + 30, "$id: $current")
            }
        }
    }

    @Test fun frozenFixedHandPressWithoutPreparationOrWithOnlyTranslationRetainsV8() {
        for (prepared in listOf(true, false)) {
            val plank = Rail("diamond_push_up", prepare = prepared)
            plank.slide()
            assertTrue(plank.emissions.isEmpty(), "translation alone is not a forearm return")
            val current = Rail("diamond_push_up", prepare = prepared, legacyVersion = 15)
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
