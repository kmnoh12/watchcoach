package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 2027-01-01: on the wide pulldown machine rep 1 went uncounted, rep 2 counted at its bottom and 12 reps ended as 11.
 * The wrist dips slightly the other way before the first pull, and the detector kept the direction it read from that dip.
 */
class PulldownOpeningVoteTest {
    private fun set(reps: Int, dip: Double, dipS: Double): List<SensorSample> {
        // Wrist tilt against gravity: a still hold, a small dip the wrong way, then pull and slow return.
        fun smooth(x: Double) = (1 - cos(PI * x.coerceIn(0.0, 1.0))) / 2
        fun tilt(t: Double): Double {
            val dipped = if (t in 0.0..dipS) -dip * sin(PI * t / dipS) else 0.0
            val rep = (t - dipS) / REP_S
            if (rep < 0 || rep >= reps) return dipped
            val phase = (rep % 1.0) * REP_S
            return if (phase < 0.9) 0.9 * smooth(phase / 0.9) else 0.9 * (1 - smooth((phase - 0.9) / 1.5))
        }
        return (-60..((dipS + reps * REP_S + 1.5) * 50).toInt()).map { i ->
            val t = i / 50.0
            val angle = 0.15 + tilt(t)
            SensorSample(
                timestampNs = 10_000_000_000L + i * 20_000_000L,
                accelerationX = (9.80665 * cos(angle)).toFloat(), accelerationY = (-9.80665 * sin(angle)).toFloat(), accelerationZ = 0f,
                gyroscopeX = 0f, gyroscopeY = 0f, gyroscopeZ = ((tilt(t + .01) - tilt(t - .01)) / .02).toFloat(),
            )
        }
    }

    private fun replay(version: String?, dip: Double, dipS: Double): List<ProfiledMotionRepEvent> {
        val profile = ExerciseTrackingProfiles.resolve("wide_pulldown_machine").let { if (version == null) it else it.copy(id = version) }
        val detector = ProfiledMotionRepDetector(profile)
        detector.beginCounting()
        val (hold, work) = set(12, dip, dipS).partition { it.timestampNs < 10_000_000_000L }
        detector.prime(hold)
        return work.mapNotNull { detector.add(it) } + detector.finishAll()
    }

    @Test fun everyRepCountsOnItsOwnReturn() {
        for (dip in listOf(0.0, 0.12, 0.2, 0.3)) for (dipS in listOf(0.4, 0.8, 1.2, 1.6)) {
            val ends = replay(null, dip, dipS).map { (it.endTimestampNs - 10_000_000_000L) / 1e9 - dipS }
            assertEquals(12, ends.size, "dip $dip for $dipS s")
            ends.forEachIndexed { rep, end ->
                assertTrue(end > rep * REP_S + 0.9 && end <= (rep + 1) * REP_S + 0.3, "dip $dip for $dipS s: rep ${rep + 1} at $end")
            }
        }
    }

    @Test fun theOldOpeningVoteCountedAtTheBottom() {
        val second = (replay("pull-return-family-v5", 0.12, 0.8)[1].endTimestampNs - 10_000_000_000L) / 1e9 - 0.8
        assertTrue(second < REP_S + 1.5, "rep 2 at $second")
    }

    private companion object { const val REP_S = 2.8 }
}
