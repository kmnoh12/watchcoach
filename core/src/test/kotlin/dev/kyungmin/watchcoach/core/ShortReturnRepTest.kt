package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pin triceps machine, 2026-12-22: 12, 11 and 10 reps on the wrist waveform, but 11, 11 and 7 counted. The reps swing
 * about 130° and some returns turn around 24-31° from the starting pose, outside the fixed 20° return, so the rep
 * merged with the next one. The angles below are the turnarounds measured on those sets; the motion is synthetic.
 */
class ShortReturnRepTest {
    private val step = 20_000_000L
    private val countedStartExercises = listOf(
        "ez_biceps_curl", "incline_hammer_curl", "rope_hammer_curl", "cable_pushdown",
        "barbell_biceps_curl", "preacher_curl", "incline_curl", "dumbbell_curl", "rope_extension", "ez_lying_extension",
    )

    private class Motion {
        val samples = ArrayList<SensorSample>()
        val step = 20_000_000L
        var angle = 0.0
        fun move(toDeg: Double, seconds: Double) {
            val from = angle; val n = (seconds * 50).toInt(); val span = (toDeg - from) * PI / 180
            for (i in 1..n) {
                val p = i.toDouble() / n
                angle = from + (toDeg - from) * (1 - cos(PI * p)) / 2
                emit(span * PI * sin(PI * p) / (2 * seconds))
            }
        }
        /** The hand turns out of the swing plane while it moves, as when the handle is put down. */
        fun moveOffPlane(toDeg: Double, sideDeg: Double, seconds: Double) {
            val from = angle; val fromSide = side; val n = (seconds * 50).toInt()
            for (i in 1..n) {
                val p = (1 - cos(PI * i / n)) / 2; val rate = PI * sin(PI * i / n) / (2 * seconds)
                angle = from + (toDeg - from) * p; side = fromSide + (sideDeg - fromSide) * p
                emit((toDeg - from) * PI / 180 * rate, (sideDeg - fromSide) * PI / 180 * rate)
            }
        }
        private var side = 0.0
        fun hold(seconds: Double) = repeat((seconds * 50).toInt()) { emit(0.0) }
        private fun emit(rate: Double, sideRate: Double = 0.0) {
            val a = angle * PI / 180; val b = side * PI / 180
            samples += SensorSample(1_000_000_000L + samples.size * step, (9.80665 * cos(b) * cos(a)).toFloat(),
                (9.80665 * cos(b) * sin(a)).toFloat(), (9.80665 * sin(b)).toFloat(),
                (sideRate * sin(a)).toFloat(), (-sideRate * cos(a)).toFloat(), rate.toFloat(), 3)
        }
    }

    private fun set(peaks: List<Double>, returns: List<Double>, tailS: Double = 1.0) = Motion().apply {
        hold(0.6)
        for ((p, r) in peaks.zip(returns)) { move(p, 1.15); move(r, 1.6) }
        hold(tailS)
    }.samples

    private fun events(samples: List<SensorSample>, version: String = "flexion-extension-pose-v6",
        exercise: String = "machine_triceps_extension"): List<ProfiledMotionRepEvent> {
        val d = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve(exercise).copy(id = version))
        d.beginCounting()
        return samples.mapNotNull(d::add)
    }

    private val set3Peaks = listOf(132.0, 137.0, 133.0, 129.0, 128.0, 127.0, 127.0, 125.0, 126.0, 127.0)
    private val set3Returns = listOf(26.0, 24.0, 27.0, 19.0, 19.0, 16.0, 12.0, 19.0, 16.0, 3.0)

    @Test fun theHoldBeforeTheBuzzCannotMoveTheWorkingPose() {
        val samples = set(List(10) { 80.0 }, List(10) { 0.0 })
        for (exercise in countedStartExercises) {
            val profile = ExerciseTrackingProfiles.resolve(exercise)
            val expected = events(samples, profile.id, exercise)
            assertEquals(10, expected.size, exercise)
            for (offset in listOf(-30.0, 30.0)) {
                val detector = ProfiledMotionRepDetector(profile)
                detector.beginCounting()
                detector.prime(Motion().apply { angle = offset; hold(1.2) }.samples.map {
                    it.copy(timestampNs = it.timestampNs - 1_200_000_000L)
                })
                assertEquals(expected, samples.mapNotNull(detector::add), "$exercise offset=$offset")
            }
        }
    }

    @Test fun repeatedReturnsRecoverFromAnOffsetReadyPose() {
        for (exercise in listOf("barbell_biceps_curl", "cable_overhead_extension", "rope_hammer_curl", "cable_pushdown")) {
            for (offset in listOf(-35.0, 30.0, 40.0)) {
                val motion = Motion().apply {
                    hold(1.2)
                    move(offset, 0.6)
                    repeat(10) {
                        move(offset + 90.0, 1.0)
                        move(offset, 1.2)
                    }
                    hold(0.5)
                }
                val current = ExerciseTrackingProfiles.resolve(exercise).id
                val found = events(motion.samples, current, exercise)
                assertTrue(found.size in 8..10, "$exercise offset=$offset count=${found.size}")
                for (event in found) {
                    val end = (event.endTimestampNs - motion.samples.first().timestampNs) / step
                    val phase = (end - 90) % 110
                    assertTrue(phase in 81..109 || phase in 0..12, "$exercise offset=$offset phase=$phase")
                }
            }
        }
    }

    @Test fun setupAndRackingAloneCannotEstablishAWorkingBottom() {
        val motion = Motion().apply {
            hold(1.2)
            move(30.0, 0.6)
            move(120.0, 1.0)
            move(30.0, 1.2)
            hold(1.0)
            moveOffPlane(110.0, 45.0, 1.0)
            hold(1.0)
        }
        val id = "cable_overhead_extension"
        assertTrue(events(motion.samples, ExerciseTrackingProfiles.resolve(id).id, id).isEmpty())
    }

    @Test fun invalidSampleBeforeTheFirstPoseDoesNotDisableRecovery() {
        val motion = Motion().apply {
            hold(1.2)
            move(30.0, 0.6)
            repeat(8) { move(120.0, 1.0); move(30.0, 1.2) }
            hold(0.5)
        }
        val id = "barbell_biceps_curl"
        val current = ExerciseTrackingProfiles.resolve(id).id
        val invalid = motion.samples.first().copy(timestampNs = 0L)
        val expected = events(motion.samples, current, id).map { it.endTimestampNs }
        assertEquals(6, expected.size)
        assertEquals(expected, events(listOf(invalid) + motion.samples, current, id).map { it.endTimestampNs })
        assertTrue(events(motion.samples, "flexion-extension-pose-v5", id).isEmpty())
    }

    @Test fun loweringTheCableAfterRecoveryIsNotAnExtraExtension() {
        val motion = Motion().apply {
            hold(1.2)
            move(30.0, 0.6)
            repeat(8) { move(110.0, 1.0); move(30.0, 1.2) }
            hold(0.5)
            move(175.0, 1.5)
            move(30.0, 1.8)
            hold(0.5)
        }
        val id = "cable_overhead_extension"
        val found = events(motion.samples, ExerciseTrackingProfiles.resolve(id).id, id)
        assertEquals(6, found.size)
        assertTrue(found.last().endTimestampNs < motion.samples[970].timestampNs)
    }

    @Test fun currentProfileUsesShortReturns() =
        assertEquals("flexion-extension-pose-v8", ExerciseTrackingProfiles.resolve("machine_triceps_extension").id)

    @Test fun repsThatTurnAroundShortOfTheStartEachCount() {
        val samples = set(set3Peaks, set3Returns)
        assertTrue(events(samples, "flexion-extension-pose-v5").size < 10, "v5 replays the merged reps")
        assertEquals(10, events(samples).size)
    }

    @Test fun onlyTheFirstReturnShortCountsTwelve() {
        val samples = set(List(12) { 125.0 }, listOf(31.0) + List(11) { 10.0 })
        assertEquals(11, events(samples, "flexion-extension-pose-v5").size)
        assertEquals(12, events(samples).size)
    }

    @Test fun fullReturnsKeepTheirEventsAndTiming() {
        for (exercise in listOf("machine_triceps_extension", "cable_pushdown", "rope_extension"))
            for (peak in listOf(70.0, 100.0, 130.0)) {
                val samples = set(List(8) { peak }, List(8) { 5.0 })
                val before = events(samples, "flexion-extension-pose-v5", exercise)
                assertEquals(8, before.size)
                assertEquals(before, events(samples, exercise = exercise), "$exercise $peak")
            }
    }

    @Test fun aHalfReturnOrAPauseOnTheWayBackIsNotAnExtraRep() {
        val half = Motion().apply { hold(0.6); move(130.0, 1.15); move(65.0, 0.9); hold(0.5); move(130.0, 0.9); move(5.0, 1.6); hold(1.0) }.samples
        assertEquals(1, events(half).size)
        val pause = Motion().apply { hold(0.6); move(130.0, 1.15); move(35.0, 1.4); hold(0.8); move(5.0, 0.6); hold(1.0) }.samples
        assertEquals(1, events(pause).size)
    }

    /**
     * The count must not rise while the handle is put down after the last rep, short of the target: the wrist turns
     * aside, swings out and comes most of the way back (34° off the swing plane, like the recorded put-down at 35°).
     */
    @Test fun puttingTheHandleDownOutOfTheSwingPlaneIsNotARep() {
        for (exercise in listOf("machine_triceps_extension", "cable_pushdown", "rope_extension")) for (side in listOf(-55.0, 55.0)) {
            val samples = Motion().apply {
                hold(0.6)
                repeat(6) { move(130.0, 1.15); move(8.0, 1.6) }
                hold(1.0)
                moveOffPlane(8.0, side, 0.5); moveOffPlane(95.0, side, 0.5); moveOffPlane(24.0, side, 0.6); hold(2.0)
            }.samples
            assertEquals(6, events(samples, exercise = exercise).size, "$exercise side=$side")
        }
    }

    /** Short returns are limited to the exercises whose recordings showed merged reps. */
    @Test fun otherFlexionExtensionsKeepTheOrdinaryReturn() {
        for (exercise in listOf("cable_overhead_extension", "machine_triceps_extension"))
            assertEquals("flexion-extension-pose-v8", ExerciseTrackingProfiles.resolve(exercise).id, exercise)
        assertEquals("flexion-extension-pose-v10", ExerciseTrackingProfiles.resolve("ez_lying_extension").id)
        assertEquals("flexion-extension-pose-v11", ExerciseTrackingProfiles.resolve("cable_pushdown").id)
        for (exercise in countedStartExercises - setOf("ez_lying_extension", "cable_pushdown"))
            assertEquals("flexion-extension-pose-v9", ExerciseTrackingProfiles.resolve(exercise).id, exercise)
        assertEquals("flexion-extension-pose-v5", ExerciseTrackingProfiles.resolve("zottman_curl").id)
    }

    @Test fun slowPushdownsKeepEveryReturnOnEitherWrist() {
        val profile = ExerciseTrackingProfiles.resolve("cable_pushdown")
        val old = DetectorCompatibility.forPhone(profile, DetectorCompatibility.announced - "pushdown-rep-duration")
        val current = DetectorCompatibility.forPhone(profile, DetectorCompatibility.announced)
        assertEquals("flexion-extension-pose-v9+rest1", old.id)
        for (seconds in listOf(6.0, 8.0)) {
            val samples = Motion().apply {
                hold(0.6)
                repeat(8) {
                    move(90.0, seconds / 2)
                    move(0.0, seconds / 2)
                }
                hold(1.0)
            }.samples
            for (wrist in listOf(1, -1)) {
                fun count(p: ExerciseTrackingProfile): List<ProfiledMotionRepEvent> {
                    val detector = ProfiledMotionRepDetector(p, handwardX = wrist)
                    detector.beginCounting()
                    return samples.mapNotNull { sample ->
                        detector.add(sample.copy(
                            accelerationY = sample.accelerationY * wrist,
                            gyroscopeZ = sample.gyroscopeZ * wrist,
                        ))
                    }
                }
                val before = count(old)
                assertEquals(8, before.size, "$seconds seconds, wrist $wrist")
                assertEquals(before, count(current))
            }
        }
    }

    @Test fun pushdownRejectsOnlyTheOverlongExcursion() {
        val exercise = "cable_pushdown"
        val profile = ExerciseTrackingProfiles.resolve(exercise)
        val samples = Motion().apply {
            hold(0.6)
            move(90.0, 1.0); move(0.0, 1.0)
            move(90.0, 4.0); move(0.0, 4.0)
            move(90.0, 8.0); move(0.0, 8.0)
            move(90.0, 1.0); move(0.0, 1.0)
            hold(1.0)
        }.samples
        val before = events(samples, "flexion-extension-pose-v9", exercise)
        assertEquals(4, before.size)
        assertTrue(before[1].durationMs in 4501..9000)
        assertTrue(before[2].durationMs > 9000)
        val after = events(samples, profile.id, exercise)
        assertEquals(before.filterIndexed { index, _ -> index != 2 }.map { it.endTimestampNs },
            after.map { it.endTimestampNs })
    }

    @Test fun lyingExtensionCountsANearReturnButNotAnUnfinishedSwing() {
        val exercise = "ez_lying_extension"
        val samples = Motion().apply {
            hold(0.6)
            move(85.0, 1.15); move(5.0, 1.6)
            move(79.0, 1.15); move(22.0, 1.6); hold(0.4)
            move(85.0, 1.15); move(5.0, 1.6)
            move(50.0, 1.15); move(5.0, 1.6)
            move(85.0, 1.15); move(30.0, 1.6); hold(1.0)
        }.samples
        assertEquals(2, events(samples, "flexion-extension-pose-v9", exercise).size)
        assertEquals(3, events(samples, ExerciseTrackingProfiles.resolve(exercise).id, exercise).size)
    }

    /** After a short return a small wobble around its resting angle must not read as the next departure. */
    @Test fun wobbleAroundAShortRestIsNotARep() {
        val m = Motion().apply { hold(0.6); move(130.0, 1.15); move(40.0, 1.6); hold(0.5) }
        repeat(4) { m.move(65.0, 0.6); m.move(38.0, 0.6) }
        assertEquals(1, events(m.samples).size)
    }

    @Test fun lastShortReturnCountsAndDoesNotHoldTheSetOpen() {
        val samples = set(listOf(130.0, 130.0), listOf(5.0, 28.0), tailS = 2.0)
        val d = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve("machine_triceps_extension"))
        d.beginCounting()
        val found = samples.mapNotNull { s -> d.add(s)?.let { it to s.timestampNs } }
        assertEquals(2, found.size)
        val (last, reportedNs) = found.last()
        assertEquals(0L, last.cueDelayMs, "reported after the stop, so the cue is already due")
        assertTrue(reportedNs - last.endTimestampNs in 300_000_000L..(300_000_000L + step), "${reportedNs - last.endTimestampNs}")
        assertNull(d.candidateStartNs)
    }
}
