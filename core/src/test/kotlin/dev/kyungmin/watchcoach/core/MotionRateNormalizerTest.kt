package dev.kyungmin.watchcoach.core

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.*

class MotionRateNormalizerTest {
    private data class Out(val accelerometer: Boolean, val t: Long, val accuracy: Int, val x: Float)

    private fun run(times: List<Long>, value: (Long) -> Float = { 1f }): Pair<MotionRateNormalizer, List<Out>> {
        val normalizer = MotionRateNormalizer()
        val out = mutableListOf<Out>()
        for (t in times) for (accelerometer in listOf(true, false))
            normalizer.add(accelerometer, t, 3, floatArrayOf(value(t), 0f, 0f)) { a, at, q, v -> out += Out(a, at, q, v[0]) }
        return normalizer to out
    }

    private fun every(ms: Double, seconds: Int, jitter: Double = 0.0, random: Random = Random(7)): List<Long> {
        val times = mutableListOf<Long>(); var t = 1e9
        while (t < 1e9 + seconds * 1e9) { times += t.toLong(); t += ms * 1e6 * (1 + jitter * (2 * random.nextDouble() - 1)) }
        return times
    }

    @Test fun aFiftyHertzStreamPassesUntouchedEvenWithJitterAndLosses() {
        val random = Random(3)
        for (times in listOf(every(20.0, 20), every(20.0, 20, .2), every(20.0, 20).filter { random.nextInt(3) > 0 }, every(40.0, 20))) {
            val (normalizer, out) = run(times) { (it % 977).toFloat() }
            assertFalse(normalizer.active)
            assertEquals(times.flatMap { t -> listOf(true, false).map { Out(it, t, 3, (t % 977).toFloat()) } }, out)
        }
    }

    @Test fun aFastStreamBecomesATwentyMillisecondGridWithoutATimeShift() {
        val wave = { t: Long -> sin(2 * PI * .5 * t / 1e9).toFloat() }
        for (hz in listOf(60, 100, 200)) {
            val (normalizer, all) = run(every(1000.0 / hz, 20, .2), wave)
            assertTrue(normalizer.active)
            val out = all.filter { it.t > 2_000_000_000L }
            val rotation = out.filter { !it.accelerometer }
            assertTrue(rotation.zipWithNext().all { (a, b) -> b.t - a.t == 20_000_000L }, "$hz Hz")
            assertEquals(rotation.map { it.t }, out.filter { it.accelerometer }.map { it.t })
            assertTrue(out.all { abs(it.x - wave(it.t)) < .02 }, "$hz Hz")
        }
    }

    @Test fun aLossStaysAGapAndAStoppedAccelerometerIsNotInvented() {
        val times = every(10.0, 10).filter { it !in 6_000_000_000L..6_100_000_000L }
        val out = run(times).second.filter { !it.accelerometer && it.t > 2_000_000_000L }
        assertEquals(1, out.zipWithNext().count { (a, b) -> b.t - a.t > 90_000_000L })

        val normalizer = MotionRateNormalizer(); val seen = mutableListOf<Out>()
        for (t in every(10.0, 10)) for (accelerometer in listOf(true, false)) if (!accelerometer || t < 5_000_000_000L)
            normalizer.add(accelerometer, t, 3, FloatArray(3)) { a, at, q, v -> seen += Out(a, at, q, v[0]) }
        assertTrue(seen.last { it.accelerometer }.t < 5_000_000_000L)
        assertTrue(seen.last { !it.accelerometer }.t > 10_900_000_000L)
    }

    @Test fun aSlowButHealthyAccelerometerIsNotAFault() {
        assertFalse(SensorRecordQuality.hasAccelerationFault(3, 1_000_000_000L, 1_048_000_000L))
        assertTrue(SensorRecordQuality.hasAccelerationFault(3, 1_000_000_000L, 1_051_000_000L))
    }

    @Test fun aShortLossOfOnlyTheAccelerometerIsAGapAndALongOneStaysAFault() {
        val normalizer = MotionRateNormalizer(); val seen = mutableListOf<Long>()
        for (t in every(20.0, 10)) for (accelerometer in listOf(true, false))
            if (!accelerometer || t !in 3_000_000_001L..3_100_000_000L && t <= 5_000_000_000L)
                normalizer.add(accelerometer, t, 3, FloatArray(3)) { a, at, _, _ -> if (!a) seen += at }
        assertEquals(listOf(3_060L, 3_080L, 3_100L), (3_000L..3_200L step 20).filter { it * 1_000_000L !in seen })
        assertEquals(5_260L, seen.first { it > 5_040_000_000L } / 1_000_000L)
    }

    @Test fun aLateBatchWaitsForTheOtherSensor() {
        val order = MotionBatchOrder<String>()
        assertEquals(125L, order.waitNs(125L))
        val now = 10_000_000_000L; val base = 125_000_000L
        val seen = mutableListOf<String>()
        for (accelerometer in listOf(false, true)) for (age in 300 downTo 0 step 20) {
            val t = now - age * 1_000_000L
            order.arrived(now - t)
            assertTrue(order.add(t, accelerometer, "$t$accelerometer"))
            order.drain(now - order.waitNs(base), seen::add)
        }
        assertEquals((300 downTo 0 step 20).flatMap { val t = now - it * 1_000_000L; listOf("${t}true", "${t}false") }, seen)
    }
}
