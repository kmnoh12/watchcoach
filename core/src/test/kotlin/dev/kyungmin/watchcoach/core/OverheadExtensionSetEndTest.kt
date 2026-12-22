package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Note #45 (watch 0.2.34): a cable overhead extension set did not end after the last rep. Lowering the bar is a
 * departure from the start pose that never returns, and the flexion-extension path kept such a candidate open for a
 * fixed 12 s while holding the cable kept refreshing the motion clock (2026-12-02 sets ended 10-19 s after the
 * last rep). From flexion-extension v5 overhead extensions bound that candidate by 2.5 of the set's own reps.
 */
class OverheadExtensionSetEndTest {
    private val step = 20_000_000L

    /** [reps] elbow extensions (forearm tilts 1.6 rad and back in 2 s), then the bar comes down and stays there. */
    private fun set(reps: Int): Pair<List<SensorSample>, Long> {
        val out = ArrayList<SensorSample>()
        var i = 0
        fun add(theta: Double, rate: Double) {
            out += SensorSample((i++ + 1) * step, (9.81 * sin(theta)).toFloat(), 0f, (9.81 * cos(theta)).toFloat(),
                0f, rate.toFloat(), 0f, 3)
        }
        repeat(100) { add(0.0, 0.0) }
        repeat(reps) { rep ->
            for (k in 0 until 100) { val u = k / 100.0
                add(0.8 * (1 - cos(2 * PI * u)), 0.8 * 2 * PI * sin(2 * PI * u) / 2.0) }
            if (rep < reps - 1) repeat(50) { add(0.0, 0.0) }
        }
        val lastRepNs = i * step
        // Bring the bar down (1 s), then hold it: every 2 s a half-second wobble that reads as motion, then 1.5 s still.
        for (k in 0 until 50) { val u = k / 50.0; add(-1.2 * u, -1.2) }
        repeat(1500) { k -> val wobble = k % 100 < 25
            add(-1.2 + if (wobble) 0.02 * sin(2 * PI * k / 25.0) else 0.0, if (wobble) 0.4 * cos(2 * PI * k / 25.0) else 0.0) }
        return out to lastRepNs
    }

    private fun endAfterLastRep(version: String, reps: Int = 8): Pair<Int, Long?> {
        val (samples, lastRepNs) = set(reps)
        val profile = ExerciseTrackingProfiles.resolve("cable_overhead_extension").copy(id = version)
        val d = ProfiledMotionRepDetector(profile)
        d.beginCounting(); d.prime(samples.take(60))
        val gate = SetEndGate()
        var count = 0
        for (s in samples.drop(60)) {
            if (gate.shouldEnd(s.timestampNs, d.candidateStartNs, d.maximumCycleNs,
                    SetEndGate.waitNs(count, reps, 3_000_000_000L), d.lastMotionNs)) return count to (s.timestampNs - lastRepNs)
            if (d.add(s) != null && gate.rep(s.timestampNs)) count++
        }
        return count to null
    }

    @Test fun overheadExtensionEndsSoonAfterTheBarComesDown() {
        val (oldCount, oldEnd) = endAfterLastRep("flexion-extension-pose-v4")
        val (count, end) = endAfterLastRep("flexion-extension-pose-v6")
        assertEquals(8, oldCount)
        assertEquals(8, count)
        assertTrue(oldEnd == null || oldEnd > 12_000_000_000L, "v4 replays as before: ${oldEnd?.div(1_000_000)} ms")
        assertTrue(end != null && end < 7_000_000_000L, "v6 ended ${end?.div(1_000_000)} ms after the last rep")
    }

    @Test fun otherFlexionExtensionsKeepTheTwelveSecondBound() {
        val profile = ExerciseTrackingProfiles.resolve("cable_pushdown")
        assertEquals("flexion-extension-pose-v6", profile.id)
        val d = ProfiledMotionRepDetector(profile)
        assertEquals(12_000_000_000L, d.maximumCycleNs)
    }

    @Test fun overheadExtensionEndsUnderSevenSecondWaitAfterBarStaysLowered() {
        val doc = SensorCaptureFormat.read(
            checkNotNull(javaClass.getResourceAsStream("/captures/overhead-20261202-131130.kcs")),
        )
        val samples = doc.records.map(SensorRecordQuality::forCounting)
        val first = samples.first()
        val hold = (60 downTo 1).map {
            first.copy(timestampNs = first.timestampNs - it * step, gyroscopeX = 0f, gyroscopeY = 0f, gyroscopeZ = 0f)
        }
        val profile = ExerciseTrackingProfiles.resolve("cable_overhead_extension")
        val d = ProfiledMotionRepDetector(profile)
        d.beginCounting(); d.prime(hold)
        val gate = SetEndGate()
        val guard = PostTargetTempoGuard()
        var count = 0
        var lastRepNs = 0L
        var endNs: Long? = null
        // Target 15 > actual 10 forces the 7-second under-target wait while the lifter lowers/racks the bar.
        for (s in samples) {
            if (gate.shouldEnd(s.timestampNs, d.candidateStartNs, d.maximumCycleNs,
                    SetEndGate.waitNs(count, 15, 3_000_000_000L), d.lastMotionNs)) {
                endNs = s.timestampNs
                break
            }
            val ev = d.add(s)
            if (ev != null && guard.accept(ev.endTimestampNs, count, 15) && gate.rep(ev.endTimestampNs)) {
                count++
                lastRepNs = ev.endTimestampNs
            }
        }
        assertEquals(10, count)
        val elapsedMs = (requireNotNull(endNs) - lastRepNs) / 1_000_000L
        assertTrue(elapsedMs in 7_000L..12_000L, "under-target set ended $elapsedMs ms after last rep")
    }

    @Test fun overheadMidSetPauseAtStartPosePreservesFullSevenSecondWait() {
        val profile = ExerciseTrackingProfiles.resolve("cable_overhead_extension")
        val d = ProfiledMotionRepDetector(profile)
        val out = ArrayList<SensorSample>()
        var i = 0
        fun add(theta: Double, rate: Double) {
            out += SensorSample((i++ + 1) * step, (9.81 * sin(theta)).toFloat(), 0f, (9.81 * cos(theta)).toFloat(),
                0f, rate.toFloat(), 0f, 3)
        }
        repeat(100) { add(0.0, 0.0) }
        repeat(4) {
            for (k in 0 until 80) {
                val u = k / 80.0
                add(0.8 * (1 - cos(2 * PI * u)), 0.8 * 2 * PI * sin(2 * PI * u) / 1.6)
            }
        }
        // Catch breath overhead in the starting pose for 5 s, then continue rep 5.
        repeat(250) { add(0.0, 0.0) }
        for (k in 0 until 80) {
            val u = k / 80.0
            add(0.8 * (1 - cos(2 * PI * u)), 0.8 * 2 * PI * sin(2 * PI * u) / 1.6)
        }
        d.beginCounting(); d.prime(out.take(60))
        val gate = SetEndGate()
        var count = 0
        for (s in out.drop(60)) {
            assertTrue(!gate.shouldEnd(s.timestampNs, d.candidateStartNs, d.maximumCycleNs,
                SetEndGate.waitNs(count, 10, 3_000_000_000L), d.lastMotionNs), "mid-set overhead pause must not end early")
            if (d.add(s) != null && gate.rep(s.timestampNs)) count++
        }
        assertEquals(5, count)
    }

    @Test fun outlierGyroSpikeDoesNotBlindOverheadMotionFloor() {
        val profile = ExerciseTrackingProfiles.resolve("cable_overhead_extension")
        val d = ProfiledMotionRepDetector(profile)
        var t = 1_000_000_000L
        fun sample(theta: Double, rate: Double) =
            SensorSample(t, (9.81 * sin(theta)).toFloat(), 0f, (9.81 * cos(theta)).toFloat(), 0f, rate.toFloat(), 0f, 3)
                .also { t += step }
        val hold = (0 until 60).map { sample(0.0, 0.0) }
        d.beginCounting(); d.prime(hold)
        // Two valid reps containing an extreme 15 rad/s gyro spike (as seen on noisy real captures).
        repeat(2) {
            for (k in 0 until 50) {
                val u = k / 50.0
                val spike = if (k == 25) 15.0 else 0.8 * 2 * PI * sin(2 * PI * u) / 1.0
                d.add(sample(0.8 * (1 - cos(2 * PI * u)), spike))
            }
            repeat(10) { d.add(sample(0.0, 0.0)) }
        }
        // Normal working-speed motion (1.5 rad/s) must still refresh lastMotionNs (cap <= 1.25 rad/s, not 4.5 rad/s).
        val before = t
        repeat(10) { d.add(sample(0.0, 1.5)) }
        assertTrue(d.lastMotionNs >= before, "capped motion floor must still detect 1.5 rad/s working motion")
    }
}
