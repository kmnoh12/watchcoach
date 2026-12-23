package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A real Watch8 pull-up set (2026-11-03 17:09, left wrist, target 10, saved 10 by hand; the watch then said 13).
 * The capture starts at a still hang (0-0.8 s) and has one hang-to-hang cycle per 2.1-2.5 s; unprimed, the detector
 * counts 10. Since the watch primes with its ready hold, that hold is the hang the lifter settled into on the bar.
 * Up to v14 a still hang handed the set to the bar path, which refused every real stroke (retraced to 0.17-0.20 of a
 * leg, tolerance 0.14) and merged three reps into one: 1 rep. A hang not still enough for the bar path instead primed
 * the cycle counter, and the hang in its 20 s window added half-cycle peaks: 12 (settling) or 13 (swaying) reps.
 * Exports do not keep the hold; it is rebuilt from the leading recorded samples.
 */
class PullUpPreparedHangTest {
    private val records = SensorCaptureFormat.read(checkNotNull(javaClass.getResourceAsStream("/captures/pullup-20261103-170950.kcs"))).records
    private val samples = records.drop(1).map(SensorRecordQuality::forCounting)

    /** The watch's 1.2 s prime window (60 samples) rebuilt from the first [lead] recorded samples, mirrored back in time. */
    private fun hang(lead: Int): List<SensorSample> {
        val first = samples.first().timestampNs
        val cycle = maxOf(1, 2 * lead - 2)
        return (60 downTo 1).map { k -> val m = (k - 1) % cycle
            samples[if (m < lead) m else cycle - m].copy(timestampNs = first - k * 20_000_000L) }
    }

    /** Still enough for the bar path to take the hang as its reference (the leading gate-stable samples). */
    private fun stillHang() = hang(6)

    /** The whole first 0.6 s of the hang: the wrist settles by up to 14 degrees, too much for the bar path's reference. */
    private fun settlingHang() = hang(30)

    /** The same hang swaying ±3 degrees at 1.5 Hz about a horizontal axis (gyro peak 0.5 rad/s, inside the watch gate). */
    private fun swayingHang(): List<SensorSample> {
        val hold = stillHang(); val endNs = hold.last().timestampNs
        val g = hold.last().let { doubleArrayOf(it.accelerationX.toDouble(), it.accelerationY.toDouble(), it.accelerationZ.toDouble()) }
        val e = if (abs(g[0]) < abs(g[1])) doubleArrayOf(1.0, 0.0, 0.0) else doubleArrayOf(0.0, 1.0, 0.0)
        val u0 = doubleArrayOf(g[1] * e[2] - g[2] * e[1], g[2] * e[0] - g[0] * e[2], g[0] * e[1] - g[1] * e[0])
        val n = sqrt(u0.sumOf { it * it }); val u = u0.map { it / n }
        val f = 1.5; val amp = 0.5 / (2 * PI * f)
        return hold.map { s ->
            val t = (s.timestampNs - endNs) / 1e9
            val th = amp * sin(2 * PI * f * t); val rate = amp * 2 * PI * f * cos(2 * PI * f * t)
            val a = doubleArrayOf(s.accelerationX.toDouble(), s.accelerationY.toDouble(), s.accelerationZ.toDouble())
            val c = cos(th); val k = sin(th); val d = (1 - c) * (u[0] * a[0] + u[1] * a[1] + u[2] * a[2])
            val x = DoubleArray(3) { j -> c * a[j] + k * (u[(j + 1) % 3] * a[(j + 2) % 3] - u[(j + 2) % 3] * a[(j + 1) % 3]) + d * u[j] }
            s.copy(accelerationX = x[0].toFloat(), accelerationY = x[1].toFloat(), accelerationZ = x[2].toFloat(),
                gyroscopeX = (s.gyroscopeX - rate * u[0]).toFloat(), gyroscopeY = (s.gyroscopeY - rate * u[1]).toFloat(),
                gyroscopeZ = (s.gyroscopeZ - rate * u[2]).toFloat())
        }
    }

    /** Rep end times (s from capture start), live and at the end of the stream. */
    private fun replay(prime: List<SensorSample>?, id: String? = null): List<Double> {
        val profile = ExerciseTrackingProfiles.resolve("pull_up").let { if (id == null) it else it.copy(id = id) }
        val detector = ProfiledMotionRepDetector(profile)
        detector.beginCounting(); prime?.let(detector::prime)
        val firstNs = records.first().sample.timestampNs
        return (samples.mapNotNull(detector::add) + detector.finishAll()).map { (it.endTimestampNs - firstNs) / 1e9 }
    }

    @Test fun aHangPreparedOnTheBarCountsTheRepsThatFollow() {
        val unprimed = replay(null)
        assertEquals(10, unprimed.size)
        for ((label, prime) in listOf("still hang" to stillHang(), "settling hang" to settlingHang(), "swaying hang" to swayingHang())) {
            val primed = replay(prime)
            assertEquals(10, primed.size, label)
            unprimed.zip(primed).forEach { (a, b) ->
                kotlin.test.assertTrue(abs(a - b) <= 0.12, "$label shifted rep end: $a vs $b")
            }
        }
        val v20 = "cycle-axis-return-family-v20"
        val v20Unprimed = replay(null, v20)
        assertEquals(10, v20Unprimed.size)
        assertEquals(v20Unprimed, replay(stillHang(), v20), "frozen v20 still hang")
    }

    @Test fun savedV14KeepsItsCounts() {
        val v14 = "cycle-axis-return-family-v14"
        assertEquals(1, replay(stillHang(), v14).size)
        assertEquals(12, replay(settlingHang(), v14).size)
        assertEquals(13, replay(swayingHang(), v14).size)
        assertEquals(replay(null, "cycle-axis-return-family-v15"), replay(null, v14))
    }
}
