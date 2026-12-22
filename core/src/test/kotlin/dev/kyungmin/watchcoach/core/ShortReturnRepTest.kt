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
        fun hold(seconds: Double) = repeat((seconds * 50).toInt()) { emit(0.0) }
        private fun emit(rate: Double) {
            val a = angle * PI / 180
            samples += SensorSample(1_000_000_000L + samples.size * step, (9.80665 * cos(a)).toFloat(),
                (9.80665 * sin(a)).toFloat(), 0f, 0f, 0f, rate.toFloat(), 3)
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

    @Test fun currentProfileUsesShortReturns() =
        assertEquals("flexion-extension-pose-v6", ExerciseTrackingProfiles.resolve("machine_triceps_extension").id)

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
        for (exercise in listOf("machine_triceps_extension", "cable_pushdown", "ez_biceps_curl", "cable_overhead_extension"))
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
