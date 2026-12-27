package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Reverse fly, multi-axis v8: a mid-set breather at the handles does not drop the next rep past maximumRepMs. */
class ReverseFlyPauseReturnTest {
    private class Result(val count: Int, val offPhase: Int, val minEmitGapMs: Long)

    private fun run(profile: ExerciseTrackingProfile, reps: List<Triple<Double, Double, Double>>, side: Int = 1): Result {
        val detector = ProfiledMotionRepDetector(profile, side)
        detector.beginCounting()
        val events = mutableListOf<Pair<ProfiledMotionRepEvent, Long>>()
        val windows = mutableListOf<LongRange>()
        var t = 1_000_000_000L
        fun feed(rate: Double) {
            detector.add(
                SensorSample(
                    t, 0f, 0f, 9.81f,
                    (0.2 * rate).toFloat(), (side * 0.9 * rate).toFloat(), (side * 0.3 * rate).toFloat(), 3,
                ),
            )?.let { events += it to t }
            t += 20_000_000L
        }
        repeat(50) { feed(0.0) }
        for ((seconds, size, rest) in reps) {
            val n = (seconds / 0.02).toInt()
            val start = t
            repeat(n) { feed(size * 4.0 / seconds * sin(2 * PI * it / n)) }
            windows += (start + n * 10_000_000L)..(t + 300_000_000L)
            repeat((rest / 0.02).toInt()) { feed(0.0) }
        }
        repeat(100) { feed(0.0) }
        detector.finishAll().forEach { events += it to t }
        val minGap = events.zipWithNext { a, b -> (b.second - a.second) / 1_000_000L }.minOrNull() ?: Long.MAX_VALUE
        val offPhase = events.count { (e, _) -> windows.none { e.endTimestampNs in it } }
        return Result(events.size, offPhase, minGap)
    }

    @Test fun breathersBetweenRepsDoNotDropFollowingReverseFlyReps() {
        // Mirrors the 2026-12-27 #26 cadence: 8 reps, 4.5s breather, 2 reps, 3.0s pause, 1 rep, 3.5s breather, 1 rep.
        val reps = List(12) { i ->
            val rest = when (i) {
                7 -> 4.5
                9 -> 3.0
                10 -> 3.5
                else -> 0.1
            }
            Triple(2.6, 1.0, rest)
        }
        for (exercise in listOf("machine_reverse_fly", "single_arm_cable_reverse_fly")) {
            val current = ExerciseTrackingProfiles.resolve(exercise)
            val v7 = DetectorCompatibility.forPhone(current, DetectorCompatibility.announced - "reverse-fly-pause-return" - DetectorCompatibility.REST_CHANGE)
            assertEquals("multi-axis-return-family-v8", current.id, exercise)
            assertEquals("multi-axis-return-family-v7", v7.id, exercise)
            for (side in listOf(1, -1)) {
                val out = run(current, reps, side)
                assertEquals(12, out.count, "$exercise side=$side")
                assertEquals(0, out.offPhase, "$exercise side=$side")
                assertTrue(out.minEmitGapMs >= 1_000L, "$exercise side=$side minEmitGapMs=${out.minEmitGapMs}")
            }
            assertTrue(run(v7, reps).count < 12, "$exercise v7 dropped reps after breathers")
        }
    }

    @Test fun olderPhonesFallBackThroughV7ToPreviousVersion() {
        val machine = ExerciseTrackingProfiles.resolve("machine_reverse_fly")
        val cable = ExerciseTrackingProfiles.resolve("single_arm_cable_reverse_fly")
        assertEquals("multi-axis-return-family-v8", machine.id)
        assertEquals("multi-axis-return-family-v7", DetectorCompatibility.forPhone(machine, setOf("grip-machine-reverse-fly")).id)
        assertEquals("multi-axis-return-family-v5", DetectorCompatibility.forPhone(machine, emptySet()).id)
        assertEquals("multi-axis-return-family-v8", cable.id)
        assertEquals("multi-axis-return-family-v7", DetectorCompatibility.forPhone(cable, setOf("grip-reverse-fly")).id)
        assertEquals("multi-axis-return-family-v4", DetectorCompatibility.forPhone(cable, emptySet()).id)
    }

    @Test fun recordedMachineReverseFlyCuesLandNearReturnStops() {
        // Independent zero-phase gyro-axis return stops (10% of peak return angular speed) on reverse-fly-20261117-172650.kcs.
        val stops = listOf(3.47, 5.77, 8.21, 10.74, 13.22, 15.74, 18.23, 20.65, 23.05, 25.52, 27.96, 30.39, 32.89, 35.27, 37.68)
        val records = SensorCaptureFormat.read(
            checkNotNull(javaClass.getResourceAsStream("/captures/reverse-fly-20261117-172650.kcs")),
        ).records
        val firstNs = records.first().sample.timestampNs
        val samples = records.drop(1).map(SensorRecordQuality::forCounting)
        val first = samples.first()
        val hold = (60 downTo 1).map {
            first.copy(timestampNs = first.timestampNs - it * 20_000_000L, gyroscopeX = 0f, gyroscopeY = 0f, gyroscopeZ = 0f)
        }
        val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve("machine_reverse_fly"))
        detector.beginCounting()
        detector.prime(hold)
        val cues = samples.mapNotNull { s -> detector.add(s)?.let { (s.timestampNs - firstNs) / 1e9 + it.cueDelayMs / 1e3 } }
        assertEquals(stops.size, cues.size)
        val offMs = cues.zip(stops).map { (cue, stop) -> ((cue - stop) * 1000).toInt() }
        assertTrue(offMs.all { it in -250..150 }, "cue-to-stop ms $offMs")
        assertTrue(offMs.sorted()[offMs.size / 2] in -150..50, "median cue-to-stop ms $offMs")
    }

    @Test fun cableReverseFlyUsesTempoCueWithoutAffectingCounts() {
        val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve("single_arm_cable_reverse_fly"))
        detector.beginCounting()
        val delays = mutableListOf<Long>()
        var t = 1_000_000_000L
        fun feed(rate: Double) {
            detector.add(
                SensorSample(t, 0f, 0f, 9.81f, (0.2 * rate).toFloat(), (0.9 * rate).toFloat(), (0.3 * rate).toFloat(), 3),
            )?.let { delays += it.cueDelayMs }
            t += 20_000_000L
        }
        repeat(50) { feed(0.0) }
        repeat(5) {
            val n = 130
            repeat(n) { feed(1.5 * sin(2 * PI * it / n)) }
            repeat(5) { feed(0.0) }
        }
        repeat(100) { feed(0.0) }
        assertEquals(5, delays.size)
        assertEquals(550L, delays.first())
        assertTrue(delays.drop(1).all { it in 300L..450L }, "cable reverse fly tempo delays=$delays")
    }
}
