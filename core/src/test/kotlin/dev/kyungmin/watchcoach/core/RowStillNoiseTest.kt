package dev.kyungmin.watchcoach.core

import java.util.Random
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RowStillNoiseTest {
    private val ids = listOf("seated_row", "cable_seated_row")
    private data class Seen(val rep: ProfiledMotionRepEvent, val emitted: Long)

    private fun replay(id: String, samples: List<SensorSample>, version: Int? = null): List<Seen> {
        val p = ExerciseTrackingProfiles.resolve(id)
        val snapshot = if (version == null) p else TrackingProfileSnapshot.decode(
            TrackingProfileSnapshot.encode(p.copy(id = "cycle-axis-return-family-v$version")))
        val d = ProfiledMotionRepDetector(snapshot)
        d.beginCounting(); d.prime(samples.take(150))
        return buildList {
            for (s in samples.drop(150)) d.add(s)?.let { add(Seen(it, s.timestampNs)) }
            for (e in d.finishAll()) add(Seen(e, samples.last().timestampNs))
        }
    }

    // No translating/rotating wrist, no authored exercise animation. Same zero-mean innovations
    // for each ablation; only the constant gyro offset is removed from the control.
    private fun stationary(seed: Long, offset: Double): List<SensorSample> {
        val rng = Random(seed)
        fun reading(mean: Double, sd: Double) = (mean + sd * rng.nextGaussian()).toFloat()
        return List(2700) { i -> SensorSample((i+1)*20_000_000L,
            reading(.12, .15), reading(-.09, .15), reading(9.80665+.15, .15),
            reading(offset*.024, .03), reading(-offset*.018, .03), reading(offset*.03, .03), 3) }
    }

    @Test fun seatedVariantsAcquireMeasuredStrokeGuardOnlyFromV20() {
        val samples = stationary(11L, 1.0)
        for (id in listOf("seated_cable_row_close", "single_arm_cable_seated_row", "single_arm_machine_seated_row")) {
            assertEquals(1, replay(id, samples, version = 15).size, id)
            assertTrue(replay(id, samples).isEmpty(), id)
        }
    }

    @Test fun biasedStationaryNoiseIsNotAPullAndReturn() {
        for (id in ids) {
            val seeds = listOf(11L, 29L, 101L, 307L)
            val old = seeds.map { replay(id, stationary(it, 1.0), version = 3).size }
            val still = seeds.map { replay(id, stationary(it, 1.0)).size }
            val noBias = seeds.map { replay(id, stationary(it, 0.0), version = 3).size }
            assertEquals(List(seeds.size) { 1 }, old, "$id: reproduce all four frozen phantoms")
            assertEquals(List(seeds.size) { 0 }, noBias, "zero offset ablation")
            assertEquals(List(seeds.size) { 0 }, still, "$id stationary vs frozen $old")
            val samples = stationary(seeds.first(), 1.0)
            assertTrue(replay(id, samples, version = 4).isEmpty(), "$id frozen measured-stroke guard")
            for (v in 1..2) assertEquals(replay(id, samples, version = 3), replay(id, samples, version = v), "$id v$v")
        }
    }

    @Test fun longRealMotionKeepsTheFrozenEventsAndCueTimes() {
        val samples = mutableListOf<SensorSample>()
        fun sample(x: Double) { samples += SensorSample((samples.size+1)*20_000_000L, x.toFloat(), 0f, 9.80665f, 0f, 0f, 0f, 3) }
        repeat(150) { sample(0.0) }
        val ends = mutableListOf<Long>()
        // 38 cm each way in 2 s, 5.2 s squeeze at the chest. The two accelerations
        // integrate to equal and opposite displacements (A*T^2 / 2π), zero final velocity.
        val amplitude = .38 * 2 * PI / 4
        repeat(4) {
            for (i in 0 until 100) sample(-amplitude * sin(2 * PI * i / 100))
            repeat(260) { sample(0.0) }
            for (i in 0 until 100) sample(amplitude * sin(2 * PI * i / 100))
            ends += samples.last().timestampNs
            repeat(20) { sample(0.0) }
        }
        repeat(80) { sample(0.0) }
        for (id in ids) {
            val old = replay(id, samples, version = 3)
            assertEquals(4, old.size, "$id: durations " + old.map { it.rep.durationMs })
            for ((i, e) in old.withIndex()) {
                assertTrue(e.rep.endTimestampNs in ends[i]..ends[i] + 400_000_000L, "$id stop $i")
                assertTrue(e.rep.durationMs > 7000, "a 7s timeout would discard this valid stroke")
            }
            assertTrue(old.all { it.rep.cueDelayMs == 0L }); assertEquals(old, replay(id, samples))
        }
    }
}
