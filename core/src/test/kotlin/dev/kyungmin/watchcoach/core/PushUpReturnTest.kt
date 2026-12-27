package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PushUpReturnTest {
    private class Wrist(
        id: String,
        val side: Int,
        val profile: ExerciseTrackingProfile = ExerciseTrackingProfiles.resolve(id),
    ) {
        val detector = ProfiledMotionRepDetector(profile, side)
        var time = 1_000_000_000L
        var count = 0
        var angle = 0.0
        fun move(to: Double, frames: Int, magnitude: Double = 9.81) {
            val from = angle
            for (i in 1..frames) {
                time += 20_000_000
                val u = PI * i / frames
                angle = from + (to - from) * (1 - cos(u)) / 2
                val rate = (to - from) * PI * 25 * sin(u) / frames
                val sample = SensorSample(time, (-side * magnitude * cos(angle)).toFloat(),
                    (magnitude * sin(angle)).toFloat(), 0f, 0f, 0f, (side * rate).toFloat(), 3)
                detector.add(sample)?.let {
                    assertEquals(time, it.endTimestampNs)
                    assertEquals(0L, it.cueDelayMs)
                    count += 1 + detector.recoveredPushUps.size
                }
            }
        }
    }

    @Test fun shortTopPauseNeedsARealOpeningStrokeAndAnUpdatedPhone() {
        for (side in listOf(-1, 1)) {
            val w = Wrist("push_up", side)
            val old = DetectorCompatibility.forPhone(w.profile,
                DetectorCompatibility.announced - "push-up-refresh-reference" - "push-up-impact-return" - "push-up-short-hold")
            assertEquals("cycle-axis-return-family-v23", old.id)
            assertEquals(400L, StartPoseGateConfig.workoutHoldMs(old))
            assertEquals(250L, StartPoseGateConfig.workoutHoldMs(w.profile))
            w.move(0.0, 15)
            w.move(.16, 18)
            w.move(0.0, 18)
            assertEquals(0, w.count)
            repeat(5) { w.move(.4, 18); w.move(0.0, 18) }
            assertEquals(5, w.count)
        }
        for (id in listOf("incline_push_up", "decline_push_up", "diamond_push_up")) {
            val profile = ExerciseTrackingProfiles.resolve(id)
            assertEquals("cycle-axis-return-family-v24", profile.id)
            assertEquals(250L, StartPoseGateConfig.workoutHoldMs(profile))
            val old = DetectorCompatibility.forPhone(profile, DetectorCompatibility.announced - "push-up-short-hold")
            assertEquals("cycle-axis-return-family-v23", old.id)
        }
    }

    @Test fun staleSetupPoseCanRefreshAfterAReversal() {
        val profile = ExerciseTrackingProfiles.resolve("push_up")
        val old = DetectorCompatibility.forPhone(profile, DetectorCompatibility.announced - "push-up-refresh-reference")
        assertEquals("cycle-axis-return-family-v34", old.id)
        for (side in listOf(-1, 1)) {
            for (version in listOf(profile, old)) {
                val w = Wrist("push_up", side, version)
                w.move(0.0, 25)
                w.move(.7, 22)
                w.move(.5, 12)
                w.move(.5, 52)
                w.move(.66, 18); w.move(.5, 18)
                assertEquals(0, w.count)
                repeat(6) { w.move(.9, 18); w.move(.5, 18) }
                assertEquals(if (version == profile) 6 else 0, w.count)
            }
        }
    }

    @Test fun lateReferenceRestoresEarlierCyclesOnTheSameCallback() {
        val w = Wrist("push_up", 1)
        repeat(2) { w.move(.4, 25); w.move(0.0, 25) }
        assertEquals(0, w.count)
        w.move(0.0, 23)
        w.move(.4, 25)
        w.move(0.0, 25)
        assertEquals(3, w.count)
        w.move(.4, 25)
        w.move(0.0, 25)
        assertEquals(4, w.count)
        val old = DetectorCompatibility.forPhone(w.profile, setOf("plank-return"))
        assertEquals("cycle-axis-return-family-v22", old.id)
        assertTrue(!ProfiledMotionRepDetector(old).rackSettled)
    }

    @Test fun isolatedImpactDoesNotEndTheSetOrRecoverSetup() {
        val w = Wrist("push_up", -1)
        repeat(2) { w.move(.4, 25); w.move(0.0, 25) }
        fun impact() {
            w.time += 20_000_000L
            w.detector.add(SensorSample(w.time, 24f, 0f, 0f, 0f, 0f, 0f, 3))
            assertTrue(!w.detector.rackSettled)
        }
        impact()
        w.move(0.0, 25)
        repeat(3) { w.move(.4, 25); w.move(0.0, 25) }
        assertEquals(3, w.count)
        impact()
        w.move(0.0, 55)
        w.move(.4, 25)
        w.move(0.0, 25)
        assertEquals(4, w.count)
    }

    @Test fun onlyFullReturnsCountAcrossTempoChangesAndGettingUp() {
        for (id in listOf("push_up", "diamond_push_up", "incline_push_up", "decline_push_up")) {
            for (side in listOf(-1, 1)) {
                val w = Wrist(id, side)
                w.detector.beginCounting()
                w.move(1.5, 10)
                w.move(0.0, 10)
                w.move(0.0, 70)
                repeat(10) { rep ->
                    val frames = listOf(125, 18, 75, 100, 40)[rep % 5]
                    w.move(.40, frames)
                    if (rep == 0) w.move(.40, 100)
                    if (rep == 4) {
                        w.move(.23, 30)
                        w.move(.40, 30)
                    }
                    assertEquals(rep, w.count)
                    w.move(0.0, frames)
                    assertEquals(rep + 1, w.count)
                    if (rep == 2) w.move(0.0, 100)
                    if (rep == 3) {
                        w.move(.10, 30)
                        w.move(0.0, 30)
                    }
                }
                w.move(1.6, 35)
                w.move(0.0, 35)
                assertTrue(w.detector.rackSettled)
                assertEquals(10, w.count)
                assertTrue(w.detector.finishAll().isEmpty())
                val old = DetectorCompatibility.forPhone(w.profile, emptySet())
                assertEquals(if (id == "incline_push_up") "cycle-axis-return-family-v18" else "cycle-axis-return-family-v15", old.id)
                assertEquals(1_200L, StartPoseGateConfig.workoutHoldMs(old))
            }
        }
    }

    @Test fun offAxisStandUpTwistAfterCompletedRepsIsNotCounted() {
        val w = Wrist("push_up", 1)
        w.move(0.0, 25)
        repeat(5) { w.move(.35, 18); w.move(0.0, 18) }
        assertEquals(5, w.count)
        // Simulate standing up right after the last rep: a quick excursion along the learned Z axis
        // combined with a larger twist onto the orthogonal X/Y axes so 3D travel far exceeds peak.
        for (i in 1..15) {
            w.time += 20_000_000
            val u = PI * i / 15
            val gz = (if (i <= 8) 1.4 else -1.4) * sin(u)
            val gx = 2.6
            w.detector.add(SensorSample(w.time, -8.2f, -3.5f, 4.0f, gx.toFloat(), 0f, gz.toFloat(), 3))?.let {
                w.count += 1 + w.detector.recoveredPushUps.size
            }
        }
        assertEquals(5, w.count)
    }

    @Test fun shortImpactOnStandingDoesNotCountButSmallReturnsStillDo() {
        val profile = ExerciseTrackingProfiles.resolve("push_up")
        val old = DetectorCompatibility.forPhone(profile, DetectorCompatibility.announced - "push-up-refresh-reference" - "push-up-impact-return")
        assertEquals("cycle-axis-return-family-v24", old.id)
        for (side in listOf(-1, 1)) {
            fun count(version: ExerciseTrackingProfile, depth: Double, magnitude: Double): Int {
                val wrist = Wrist("push_up", side, version)
                wrist.move(0.0, 25)
                repeat(5) { wrist.move(.4, 25); wrist.move(0.0, 25) }
                wrist.move(depth, 18)
                wrist.move(0.0, 18, magnitude)
                return wrist.count
            }
            assertEquals(6, count(old, .22, 11.0))
            assertEquals(5, count(profile, .22, 11.0))
            assertEquals(6, count(profile, .22, 9.81))
            assertEquals(6, count(profile, .4, 11.0))
        }
    }

    @Test fun restingDownAfterTargetReleasesSetEndCandidateWhileBeforeTargetKeepsIt() {
        val w = Wrist("push_up", 1)
        w.move(0.0, 25)
        repeat(5) { w.move(.35, 18); w.move(0.0, 18) }
        assertEquals(5, w.count)
        // Lower to the floor and stay completely still for 2.6 s.
        w.move(.35, 18)
        w.move(.35, 130)
        assertTrue(w.detector.candidateStartNs != null)
        assertTrue(w.detector.setEndCandidateNs(w.time, targetReached = false) != null)
        assertEquals(null, w.detector.setEndCandidateNs(w.time, targetReached = true))
    }
}
