package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

/**
 * ENGINE_COMPLAINTS #3 (note #39): a lat pulldown set ended with the watch while the last pull was already done and
 * the handle was on its way back up, so that rep was never counted (mag-grip lat pulldown 2026-11-21 set 2).
 * From pull-return v5 the set-end flush counts that return when it is past its fastest point; v4 replays unchanged.
 */
class PulldownSetEndReturnTest {
    private val periodNs = 20_000_000L

    /** Upright watch (gravity on +z), hand travels 0.45 m down on the pull and back up, with a little forearm roll. */
    private fun pulldown(reps: Int, lastFraction: Double, lastPullS: Double = 1.1): List<SensorSample> {
        val out = mutableListOf<SensorSample>()
        var t = 1_000_000_000L
        fun still(ms: Long) { repeat((ms * 1_000_000L / periodNs).toInt()) { out += SensorSample(t, 0f, 0.05f, 9.81f, 0f, 0f, 0f); t += periodNs } }
        fun stroke(durationS: Double, distance: Double, upward: Boolean, fraction: Double = 1.0) {
            val n = (durationS * 1e9 / periodNs).toInt()
            val sign = if (upward) 1.0 else -1.0
            for (i in 0 until (n * fraction).toInt()) {
                val phase = PI * i / n
                val accel = sign * distance / 2.0 * (PI / durationS) * (PI / durationS) * cos(phase)
                val roll = sign * 0.9 * sin(phase)
                out += SensorSample(t, 0f, 0.05f, (9.81 + accel).toFloat(), roll.toFloat(), 0.1f * roll.toFloat(), 0f)
                t += periodNs
            }
        }
        still(1200)
        repeat(reps) { rep ->
            val last = rep == reps - 1
            stroke(if (last) lastPullS else 1.1, 0.45, upward = false)
            still(250)
            stroke(1.3, 0.45, upward = true, fraction = if (last) lastFraction else 1.0)
            if (!last) still(900)
        }
        return out
    }

    private fun counted(samples: List<SensorSample>, version: String): Pair<Int, Int> {
        val profile = ExerciseTrackingProfiles.resolve("mag_grip_lat_pulldown").copy(id = version)
        val detector = ProfiledMotionRepDetector(profile)
        detector.beginCounting()
        val live = samples.count { detector.add(it) != null }
        val flushed = if (detector.finish() != null) 1 else 0
        return live to flushed
    }

    @Test
    fun aSetEndedDuringTheLastReturnCountsThatReturn() {
        val cut = pulldown(reps = 8, lastFraction = 0.7)
        assertEquals(7 to 0, counted(cut, "pull-return-family-v4"))
        assertEquals(7 to 1, counted(cut, "pull-return-family-v5"))
        assertEquals(7 to 1, counted(cut, "pull-return-family-v6"))
    }

    @Test
    fun aSetEndedBeforeTheReturnPassedHalfwayDoesNotCountIt() {
        // Ended at the bottom of the pull, or with the handle barely moving back up.
        assertEquals(7 to 0, counted(pulldown(reps = 8, lastFraction = 0.0), "pull-return-family-v5"))
        assertEquals(7 to 0, counted(pulldown(reps = 8, lastFraction = 0.25), "pull-return-family-v5"))
    }

    @Test
    fun aSlowLastPullLongerThanARepCycleIsNotARep() {
        // Lowering the stack slowly after the last rep (re-racking) and ending the set: not counted.
        assertEquals(7 to 0, counted(pulldown(reps = 8, lastFraction = 0.7, lastPullS = 3.0), "pull-return-family-v5"))
    }

    @Test
    fun aFinishedSetIsNotFlushedAgain() {
        val full = pulldown(reps = 8, lastFraction = 1.0)
        val samples = full + List(60) { i ->
            SensorSample(full.last().timestampNs + (i + 1) * periodNs, 0f, 0.05f, 9.81f, 0f, 0f, 0f)
        }
        assertEquals(8 to 0, counted(samples, "pull-return-family-v5"))
        assertEquals(8 to 0, counted(samples, "pull-return-family-v6"))
        assertEquals(8 to 0, counted(samples, "pull-return-family-v4"))
    }
}
