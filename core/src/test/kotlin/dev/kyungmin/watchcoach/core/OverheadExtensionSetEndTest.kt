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
        val (count, end) = endAfterLastRep("flexion-extension-pose-v5")
        assertEquals(8, oldCount)
        assertEquals(8, count)
        assertTrue(oldEnd == null || oldEnd > 12_000_000_000L, "v4 replays as before: ${oldEnd?.div(1_000_000)} ms")
        assertTrue(end != null && end < 7_000_000_000L, "v5 ended ${end?.div(1_000_000)} ms after the last rep")
    }

    @Test fun otherFlexionExtensionsKeepTheTwelveSecondBound() {
        val profile = ExerciseTrackingProfiles.resolve("cable_pushdown")
        assertEquals("flexion-extension-pose-v5", profile.id)
        val d = ProfiledMotionRepDetector(profile)
        assertEquals(12_000_000_000L, d.maximumCycleNs)
    }
}
