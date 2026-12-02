package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Note #43, bench side (watch 0.2.34, 2026-12-02): on the flat machine bench the buzz came 0.3-0.5 s before the bar
 * stopped at the chest. Translation press v5 releases a rep in the lowering, before it ends. From v6 the cue waits
 * for the stop the way machine chest presses do since press v8; counts and event times do not move.
 *
 * The lowering stops are independent of the detector: world-vertical velocity from gyro-carried gravity
 * (work/virtual-watch/s2-round17/vz.py), the time the lowering falls below 10% of its peak speed.
 *
 * Saved v6 only. That causal velocity ends the lowering ~0.26 s before the bottom-contact jolt (zero-phase velocity:
 * 0.04 s, work/virtual-watch/s2-round18/zp.py), so v6's 280 ms hold still buzzed a median ~0.26 s before the bar
 * stopped. Machine-bench v1 replaces it (MachineBenchRealSetsTest).
 */
class BenchCueAtReturnStopTest {
    private class Set(val resource: String, val reps: Int, val stops: List<Double>)

    private val sets = listOf(
        Set("bench-20261202-123352.kcs", 16, listOf(2.74, 5.36, 8.12, 10.52, 13.07, 15.61, 17.85, 20.33, 22.77, 25.15,
            27.41, 29.69, 31.97, 34.28, 36.58, 39.44)),
        Set("bench-20261202-124345.kcs", 8, listOf(3.20, 6.50, 8.74, 10.83, 12.87, 15.17, 17.49, 19.85)),
    )

    private class Cue(val emittedS: Double, val cueS: Double, val delayMs: Long)

    private fun replay(set: Set, id: String? = null): List<Cue> {
        val records = SensorCaptureFormat.read(checkNotNull(javaClass.getResourceAsStream("/captures/${set.resource}"))).records
        val firstNs = records.first().sample.timestampNs
        // The watch drops the start-trigger sample and primes with its ready hold; exports do not keep that hold,
        // so rebuild a still one from the first recorded sample.
        val samples = records.drop(1).map(SensorRecordQuality::forCounting)
        val first = samples.first()
        val hold = (60 downTo 1).map { first.copy(timestampNs = first.timestampNs - it * 20_000_000L, gyroscopeX = 0f, gyroscopeY = 0f, gyroscopeZ = 0f) }
        val profile = ExerciseTrackingProfiles.resolve("flat_machine_bench_press").let { if (id == null) it else it.copy(id = id) }
        val detector = ProfiledMotionRepDetector(profile)
        detector.beginCounting(); detector.prime(hold)
        return samples.mapNotNull { s ->
            detector.add(s)?.let { Cue((s.timestampNs - firstNs) / 1e9, (s.timestampNs - firstNs) / 1e9 + it.cueDelayMs / 1e3, it.cueDelayMs) }
        }
    }

    @Test fun savedV6BenchCuesLandWhenTheCausalLoweringStops() {
        for (set in sets) {
            val cues = replay(set, "translation-press-return-family-v6")
            assertEquals(set.reps, cues.size, set.resource)
            val early = cues.zip(set.stops).map { (c, stop) -> ((stop - c.cueS) * 1000).toLong() }
            val sorted = early.sorted()
            // Before: every cue 200-500 ms ahead of the stop (median 340 ms on these sets).
            assertTrue(sorted[sorted.size / 2] in -100L..120L, "${set.resource} cue-to-stop ms $early")
            assertTrue(early.all { it in -250L..250L }, "${set.resource} cue-to-stop ms $early")
            cues.zipWithNext().forEach { (a, b) -> assertTrue(a.cueS < b.emittedS, "${set.resource} cue after the next count") }
        }
    }

    @Test fun savedV5KeepsItsCueTimesAndEveryVersionTheSameCounts() {
        for (set in sets) {
            val saved = replay(set, "translation-press-return-family-v5")
            assertTrue(saved.all { it.delayMs == 0L }, set.resource)
            assertEquals(saved.map { it.emittedS }, replay(set, "translation-press-return-family-v6").map { it.emittedS }, set.resource)
        }
    }

    @Test fun smithBenchKeepsItsCueTimes() {
        val records = SensorCaptureFormat.read(checkNotNull(javaClass.getResourceAsStream("/captures/${sets[1].resource}"))).records
        val d = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve("smith_flat_bench_press")); d.beginCounting()
        assertTrue(records.drop(1).map(SensorRecordQuality::forCounting).mapNotNull { d.add(it)?.cueDelayMs }.all { it == 0L })
    }
}
