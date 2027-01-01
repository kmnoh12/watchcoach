package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 2026-12-21: a lat pulldown done for 12 reps read 13 after the lifter stopped. On saved real sets the extra event was
 * the motion after the last rep (letting the bar up, hands off the handle) whose "return" ended with the wrist far from
 * the pose every real return ended in (11.7-93 deg vs at most 5.9 deg on 33 real pulldown sets). From pull-return v7 such a return
 * only counts when another rep follows it in the set's rhythm.
 */
class PulldownReturnPoseTest {
    private fun capture(resource: String): List<SensorSample> =
        SensorCaptureFormat.read(checkNotNull(javaClass.getResourceAsStream("/captures/$resource")))
            .records.drop(1).map(SensorRecordQuality::forCounting)

    private fun replay(samples: List<SensorSample>, exercise: String, version: String?): List<ProfiledMotionRepEvent> {
        val profile = ExerciseTrackingProfiles.resolve(exercise).let { if (version == null) it else it.copy(id = version) }
        val detector = ProfiledMotionRepDetector(profile)
        detector.beginCounting()
        return samples.mapNotNull { detector.add(it) } + detector.finishAll()
    }

    /** The same reps, each within two samples: v14 no longer waits out the period spacing before a separate full pull. */
    private fun assertSameReps(expected: List<ProfiledMotionRepEvent>, actual: List<ProfiledMotionRepEvent>) {
        assertEquals(expected.size, actual.size)
        for ((a, b) in expected.zip(actual)) assertTrue(kotlin.math.abs(a.endTimestampNs - b.endTimestampNs) <= 40_000_000L)
    }

    @Test fun latPulldownUsesTheReturnPoseVersion() {
        assertEquals("pull-return-family-v14", ExerciseTrackingProfiles.resolve("lat_pull_down").id.substringBefore('+'))
        assertEquals("pull-return-family-v14", ExerciseTrackingProfiles.resolve("one_arm_lat_pull_down").id.substringBefore('+'))
    }

    @Test fun rackingAfterTheTargetDoesNotCountAndStillnessEndsTheSet() {
        val real = capture("latpull-20261027-164649.kcs")
        val previous = replay(real, "lat_pull_down", "pull-return-family-v8")
        val prefix = real.takeWhile { it.timestampNs <= previous.last().endTimestampNs + 120_000_000L }
        val tail = rackAndLowerArms(prefix)
        val samples = prefix + tail
        assertEquals(11, replay(samples, "lat_pull_down", "pull-return-family-v8").size)
        assertSameReps(previous, replay(samples, "lat_pull_down", null))

        val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve("lat_pull_down"))
        val gate = SetEndGate()
        val guard = PostTargetTempoGuard()
        val target = previous.size
        var count = 0
        val end = samples.first { sample ->
            val now = sample.timestampNs
            val reached = count >= target
            if (gate.shouldEnd(now, detector.setEndCandidateNs(now, reached), detector.maximumCycleNs,
                    SetEndGate.waitNs(count, target, 3_000_000_000L), detector.setEndMotionNs(reached))) {
                true
            } else {
                val event = detector.add(sample)
                if (event != null && guard.accept(event.endTimestampNs, count, target) && gate.rep(event.endTimestampNs)) count++
                false
            }
        }
        assertEquals(target, count)
        val stoppedAt = tail.last { it.gyroscopeX != 0f }.timestampNs
        assertTrue(end.timestampNs >= stoppedAt + SetEndGate.TARGET_HIT_WAIT_NS)
        assertEquals(emptyList(), detector.finishAll())
    }

    @Test fun aFastWristTurnAtReleaseIsVisibleBeforeGravityCatchesUp() {
        val samples = pulldown(reps = 8, tiltedRep = -1, tiltDeg = 0.0)
        val previous = "pull-return-family-v11"
        val end = replay(samples, "lat_pull_down", previous).last().endTimestampNs
        val release = samples.map { sample ->
            val elapsed = (sample.timestampNs - end + 140_000_000L) / 1e9
            if (elapsed < 0.0) return@map sample
            val angle = 3.0 * elapsed.coerceAtMost(0.25)
            sample.copy(
                accelerationY = (sample.accelerationY * cos(angle) + sample.accelerationZ * sin(angle)).toFloat(),
                accelerationZ = (sample.accelerationZ * cos(angle) - sample.accelerationY * sin(angle)).toFloat(),
                gyroscopeX = if (elapsed < 0.25) 3f else 0f,
            )
        }
        assertEquals(8, replay(release, "lat_pull_down", previous).size)
        assertEquals(7, replay(release, "lat_pull_down", null).size)
    }

    @Test fun aFullExtraPullStillCounts() {
        val samples = pulldown(reps = 11, tiltedRep = -1, tiltDeg = 0.0)
        val events = replay(samples, "lat_pull_down", null)
        assertEquals(11, events.size)
        val guard = PostTargetTempoGuard()
        events.forEachIndexed { count, event -> assertTrue(guard.accept(event.endTimestampNs, count, 10)) }
    }

    /** Lift the bar another 14 cm, let go, then lower the hands 42 cm without pulling back up. */
    private fun rackAndLowerArms(prefix: List<SensorSample>) = buildList {
        val recent = prefix.takeLast(12)
        val x = recent.map { it.accelerationX }.average()
        val y = recent.map { it.accelerationY }.average()
        val z = recent.map { it.accelerationZ }.average()
        val gravity = kotlin.math.sqrt(x * x + y * y + z * z)
        var time = prefix.last().timestampNs
        fun move(distance: Double, steps: Int) {
            val frequency = PI / (steps * 0.02)
            repeat(steps) { i ->
                time += 20_000_000L
                val phase = PI * (i + 0.5) / steps
                val scale = (9.81 - distance * frequency * frequency * cos(phase) / 2) / gravity
                add(SensorSample(time, (scale * x).toFloat(), (scale * y).toFloat(), (scale * z).toFloat(),
                    (distance * 2 * sin(phase)).toFloat(), 0.01f, 0f, 3))
            }
        }
        move(0.14, 30)
        move(0.0, 8)
        move(-0.42, 44)
        move(0.0, 180)
    }

    /** 10 reps typed after the set; v6 counted the spiky handle return 2.3 s after rep 10 as an 11th rep. */
    @Test fun handleReturnAfterTheLastRepIsNotARep() {
        val samples = capture("latpull-20261027-164649.kcs")
        val old = replay(samples, "lat_pull_down", "pull-return-family-v6")
        val current = replay(samples, "lat_pull_down", null)
        assertEquals(11, old.size)
        assertEquals(10, current.size)
        assertSameReps(old.take(10), current)
    }

    /** 10 reps typed after the set; v6 counted a 4.4 s drift after rep 10 that ended with the wrist off the bar. */
    @Test fun slowSettleAfterTheLastRepIsNotARep() {
        val samples = capture("latpull-20261030-115727.kcs")
        val old = replay(samples, "lat_pull_down", "pull-return-family-v6")
        val current = replay(samples, "lat_pull_down", null)
        assertEquals(11, old.size)
        assertEquals(10, current.size)
        assertEquals(old.take(10).map { it.endTimestampNs }, current.map { it.endTimestampNs })
    }

    /** Clean sets keep every rep and every count time (one of them is the set the first-rep cue seed test uses). */
    @Test fun cleanSetsAreUnchanged() {
        for (resource in listOf("latpull-20261104-092440.kcs", "latpull-20261116-175905.kcs")) {
            val samples = capture(resource)
            val old = replay(samples, "lat_pull_down", "pull-return-family-v6")
            val current = replay(samples, "lat_pull_down", null)
            assertEquals(old.map { it.endTimestampNs }, current.map { it.endTimestampNs }, resource)
        }
    }

    /** Count times and the sample time each count was released at. */
    private fun emissions(samples: List<SensorSample>, version: String?): List<Pair<Long, Long>> {
        val profile = ExerciseTrackingProfiles.resolve("lat_pull_down").let { if (version == null) it else it.copy(id = version) }
        val detector = ProfiledMotionRepDetector(profile)
        detector.beginCounting()
        return samples.mapNotNull { s -> detector.add(s)?.let { it.endTimestampNs to s.timestampNs } } +
            detector.finishAll().map { it.endTimestampNs to samples.last().timestampNs }
    }

    /**
     * Synthetic: rep 6 of 10 is done with the wrist rolled 10 deg (a re-grip mid-set). It is held and released together
     * with rep 7, so no real rep is lost and every count keeps its time; v6 counts the same 10.
     */
    @Test fun anOffPoseRepFollowedByTheNextRepStillCounts() {
        val samples = pulldown(reps = 10, tiltedRep = 5, tiltDeg = 10.0)
        val old = emissions(samples, "pull-return-family-v6")
        val current = emissions(samples, null)
        assertEquals(10, old.size)
        assertEquals(old.map { it.first }, current.map { it.first })
        assertTrue(old[6].second - old[5].second > 1_000_000_000L)
        // Held rep 6 goes out right before rep 7 (one per sample).
        assertTrue(current[6].second - current[5].second in 0L..100_000_000L, "rep 6 waits for rep 7")
    }

    /** The same rolled rep as the last one of the set has nothing after it, so it is not counted. */
    @Test fun anOffPoseLastRepIsNotCounted() {
        val samples = pulldown(reps = 8, tiltedRep = 7, tiltDeg = 10.0)
        val old = emissions(samples, "pull-return-family-v6")
        val current = emissions(samples, null)
        assertEquals(8, old.size)
        assertEquals(old.take(7), current)
    }

    /**
     * Upright watch (gravity on +z), hand 0.45 m down and back up; rep [tiltedRep] is done with the wrist rolled [tiltDeg]
     * about x, turning into and out of that roll slowly during the pauses around it.
     */
    private fun pulldown(reps: Int, tiltedRep: Int, tiltDeg: Double): List<SensorSample> {
        val periodNs = 20_000_000L
        val out = mutableListOf<SensorSample>()
        var t = 1_000_000_000L
        var tilt = 0.0
        fun add(az: Double, roll: Double) {
            val c = cos(tilt); val s = sin(tilt)
            out += SensorSample(t, 0f, (0.05 * c - az * s).toFloat(), (0.05 * s + az * c).toFloat(), roll.toFloat(), 0.1f * roll.toFloat(), 0f)
            t += periodNs
        }
        fun still(ms: Long, toTilt: Double = tilt) {
            val n = (ms * 1_000_000L / periodNs).toInt(); val from = tilt
            repeat(n) { i -> tilt = from + (toTilt - from) * (i + 1) / n; add(9.81, 0.0) }
        }
        fun stroke(durationS: Double, upward: Boolean) {
            val n = (durationS * 1e9 / periodNs).toInt()
            val sign = if (upward) 1.0 else -1.0
            for (i in 0 until n) {
                val phase = PI * i / n
                add(9.81 + sign * 0.45 / 2.0 * (PI / durationS) * (PI / durationS) * cos(phase), sign * 0.9 * sin(phase))
            }
        }
        still(1200)
        repeat(reps) { rep ->
            stroke(1.1, upward = false)
            still(250)
            stroke(1.3, upward = true)
            still(900)
            // The roll turns in and out over a longer pause on each side of the tilted rep.
            if (rep + 1 == tiltedRep) still(1500, Math.toRadians(tiltDeg))
            if (rep == tiltedRep) still(1500, 0.0)
        }
        still(3000, 0.0)
        return out
    }
}
