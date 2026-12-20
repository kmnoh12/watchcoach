package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Regression tests for dumbbell pullover (`ARC_RETURN`, `arc-return-family-v2`).
 *
 * Real Watch8 captures (2026-10-28, 2026-11-05) had 1.6-2.3 s pullover half-strokes
 * that `arc-return-family-v1` (`maximumLobeMs=2000`) dropped, while fast/short put-down
 * and stand-up motions (`peakGyro=5.4-7.2 rad/s`, `disp=1.36-1.66 rad`) were counted as
 * false extra reps.
 */
class PulloverArcReturnTest {
    private val stepNs = 20_000_000L

    @Test fun realPulloverCountsAllTenWorkingRepsAndRejectsPutDownEvenWithoutTargetGuard() {
        val doc = SensorCaptureFormat.read(
            checkNotNull(javaClass.getResourceAsStream("/captures/pullover-20261105-121846.kcs")),
        )
        val firstNs = doc.records.first().sample.timestampNs
        val profile = ExerciseTrackingProfiles.resolve("dumbbell_pullover")
        assertEquals("arc-return-family-v2", profile.id)

        val detector = ProfiledMotionRepDetector(profile)
        detector.beginCounting()
        val events = doc.records.mapNotNull { detector.add(SensorRecordQuality.forCounting(it)) }
        assertEquals(10, events.size, "must count all 10 working reps and 0 put-down reps")
        // All 10 working reps finish before put-down starts (~36.8 s); nothing accepted at 38.4 s or 45.9 s.
        assertTrue((events.last().endTimestampNs - firstNs) / 1_000_000L in 35_000L..37_500L)
        assertTrue(events.all { it.peakMotionRate < 3.0 && it.motionDisplacement >= 2.5 })

        // Verify exact-target SetEndGate closes cleanly at 10 without adding a put-down rep.
        val liveDetector = ProfiledMotionRepDetector(profile)
        liveDetector.beginCounting()
        val gate = SetEndGate()
        val guard = PostTargetTempoGuard()
        var count = 0
        var endedNs: Long? = null
        for (record in doc.records) {
            val s = SensorRecordQuality.forCounting(record)
            if (gate.shouldEnd(s.timestampNs, liveDetector.candidateStartNs, liveDetector.maximumCycleNs,
                    SetEndGate.waitNs(count, 10, 3_000_000_000L), liveDetector.lastMotionNs)) {
                endedNs = s.timestampNs
                break
            }
            val ev = liveDetector.add(s)
            if (ev != null && guard.accept(ev.endTimestampNs, count, 10) && gate.rep(ev.endTimestampNs)) count++
        }
        assertEquals(10, count)
        assertTrue(endedNs != null, "set must auto-end after put-down stillness")
    }

    @Test fun frozenArcV1SnapshotPreservesHistoricalBehavior() {
        val doc = SensorCaptureFormat.read(
            checkNotNull(javaClass.getResourceAsStream("/captures/pullover-20261105-121846.kcs")),
        )
        val firstNs = doc.records.first().sample.timestampNs
        val v1 = ExerciseTrackingProfiles.resolve("dumbbell_pullover").copy(
            id = "arc-return-family-v1",
            maximumRepMs = 5_000L,
            minimumLobeDisplacement = 0.07,
            maximumLobeMs = 2_000L,
        )
        val decoded = TrackingProfileSnapshot.decode(TrackingProfileSnapshot.encode(v1))
        val detector = ProfiledMotionRepDetector(decoded)
        detector.beginCounting()
        val events = doc.records.mapNotNull { detector.add(SensorRecordQuality.forCounting(it)) }
        // Historical v1 missed two working reps and accepted the late 45.9 s stand-up spike.
        assertEquals(10, events.size)
        assertTrue((events.last().endTimestampNs - firstNs) / 1_000_000L > 44_000L)
    }

    @Test fun slowPulloverHalfStrokesCountWhileSmallAndJerkyPutDownsAreRejected() {
        val profile = ExerciseTrackingProfiles.resolve("dumbbell_pullover")
        val detector = ForearmRotationRepDetector(profile)
        detector.beginCounting()
        var t = 1_000_000_000L
        var count = 0
        fun feed(samples: Int, gz: Double) = repeat(samples) {
            val s = SensorSample(t, 0f, 0f, 9.80665f, 0f, 0f, gz.toFloat(), 3)
            if (detector.add(s) != null) count++
            t += stepNs
        }
        // 3 slow controlled pullover reps: 2.3 s per half-stroke (exceeded v1's 2.0 s limit), ~3.0 rad full arc.
        repeat(3) {
            feed(115, 0.65)
            feed(115, -0.65)
        }
        feed(15, 0.0)
        assertEquals(3, count)

        // Small wrist twist (~0.5 rad full arc < 45% of 3.0 rad median) must be rejected.
        feed(25, 0.50)
        feed(25, -0.50)
        feed(15, 0.0)
        assertEquals(3, count)

        // Fast jerky put-down (>2.5x median peak rate and <75% median arc) must be rejected.
        feed(16, 2.80)
        feed(16, -2.80)
        feed(15, 0.0)
        assertEquals(3, count)

        // A genuinely faster full-ROM pullover rep (same 3.0 rad arc) still counts.
        feed(40, 1.90)
        feed(40, -1.90)
        feed(15, 0.0)
        assertEquals(4, count)
    }
}
