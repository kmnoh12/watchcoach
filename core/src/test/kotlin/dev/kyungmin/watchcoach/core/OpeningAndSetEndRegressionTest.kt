package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OpeningAndSetEndRegressionTest {
    private fun samples(resource: String): List<SensorSample> =
        SensorCaptureFormat.read(checkNotNull(javaClass.getResourceAsStream("/captures/$resource")))
            .records.map(SensorRecordQuality::forCounting)

    // Only the quiet hold and the small counter-motion are synthetic; the active workout comes from the capture.
    private fun opening(resource: String, exercise: String, version: String?, steps: Int, padding: Int,
                        axisFromS: Double, amplitude: Double): List<Double> {
        val all = samples(resource)
        val counted = all.drop(1)
        val first = all.first().timestampNs
        val motion = counted.filter { (it.timestampNs - first) / 1e9 in axisFromS..1.4 }
        val rotation = doubleArrayOf(motion.sumOf { it.gyroscopeX.toDouble() },
            motion.sumOf { it.gyroscopeY.toDouble() }, motion.sumOf { it.gyroscopeZ.toDouble() })
        val norm = sqrt(rotation.sumOf { it * it })
        val q = counted.take(25).minBy { it.gyroscopeX * it.gyroscopeX +
            it.gyroscopeY * it.gyroscopeY + it.gyroscopeZ * it.gyroscopeZ }
        val profile = ExerciseTrackingProfiles.resolve(exercise).let { if (version == null) it else it.copy(id = version) }
        val detector = ProfiledMotionRepDetector(profile)
        val t0 = counted.first().timestampNs
        val n = steps + 2 * padding + if (exercise == "machine_reverse_fly") 1 else 0
        val period = 20_000_000L
        detector.beginCounting()
        detector.prime((61 downTo 1).map { i ->
            q.copy(timestampNs = t0 - (n + i) * period, gyroscopeX = 0f, gyroscopeY = 0f, gyroscopeZ = 0f)
        })
        val settle = (0 until n).map { i ->
            val rate = if (i in padding until padding + steps)
                -amplitude * sin(PI * (i - padding + 0.5) / steps) else 0.0
            q.copy(timestampNs = t0 - (n - i) * period,
                gyroscopeX = (rate * rotation[0] / norm).toFloat(),
                gyroscopeY = (rate * rotation[1] / norm).toFloat(),
                gyroscopeZ = (rate * rotation[2] / norm).toFloat())
        }
        return (settle + counted).mapNotNull { detector.add(it) }.map { (it.endTimestampNs - first) / 1e9 }
    }

    @Test fun reverseFlyDoesNotLockTheCounterSettleAsTheFirstOpening() {
        val old = opening("reverse-fly-20261117-172650.kcs", "machine_reverse_fly",
            "multi-axis-return-family-v4", 12, 1, 0.4, 0.70)
        val current = opening("reverse-fly-20261117-172650.kcs", "machine_reverse_fly",
            null, 12, 1, 0.4, 0.70)
        assertEquals(15, old.size)
        assertEquals(15, current.size)
        assertTrue(old.first() in 0.9..1.2)
        assertTrue(current.first() in 2.5..2.9)
    }

    @Test fun lateralRaiseDoesNotMistakeTheFirstLiftForTheReturnAfterACounterDip() {
        val old = opening("lateral-raise-20261117-170134.kcs", "dumbbell_lateral_raise",
            "cycle-axis-return-family-v15", 16, 4, 0.5, 0.60)
        val current = opening("lateral-raise-20261117-170134.kcs", "dumbbell_lateral_raise",
            null, 16, 4, 0.5, 0.60)
        assertEquals(20, old.size)
        assertEquals(20, current.size)
        assertTrue(old.first() in 1.2..1.6)
        assertTrue(current.first() in 2.1..2.5, "first return at ${current.first()}")
    }

    @Test fun completedPulldownAndIdleTailDoNotFlushAnotherRep() {
        val all = samples("pulldown-20261125-131019.kcs")
        fun replay(version: String?): Pair<List<ProfiledMotionRepEvent>, Int> {
            val profile = ExerciseTrackingProfiles.resolve("lat_pull_down").let { if (version == null) it else it.copy(id = version) }
            val detector = ProfiledMotionRepDetector(profile)
            detector.beginCounting()
            val live = all.drop(1).mapNotNull { detector.add(it) }
            return live to detector.finishAll().size
        }
        val old = replay("pull-return-family-v5")
        val current = replay(null)
        assertEquals(8, old.first.size)
        assertEquals(1, old.second)
        assertEquals(old.first, current.first)
        assertEquals(0, current.second)
    }
}
