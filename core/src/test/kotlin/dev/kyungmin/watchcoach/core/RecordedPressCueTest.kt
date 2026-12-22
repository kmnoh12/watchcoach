package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Cue timing on recorded sets (2026-12-13, user report on the chest press "the buzz and count are a little ahead").
 *
 * The stops are independent of the detector: velocity along the set's main motion axis from gyro-tracked gravity,
 * zero-phase filtered, the first time the return falls below 10% of its peak speed.
 */
class RecordedPressCueTest {
    private class Set(val resource: String, val exercise: String, val stops: List<Double>)

    private val sets = listOf(
        Set("chestpress-20261128-162248.kcs", "chest_press",
            listOf(3.10, 5.42, 7.84, 10.14, 12.37, 14.61, 16.97, 19.21, 21.41, 23.67, 25.99, 28.15)),
        Set("chestpress-plate-20261110-163852.kcs", "machine_chest_press_plate",
            listOf(3.40, 6.00, 8.51, 11.07, 13.79, 16.41, 18.95, 21.59, 24.11, 26.68, 29.12, 31.66)),
        // [RecordedSetCues]: barbell flat bench starts at the top (DOWN -> UP), so each rep completes at top lockout.
        // Curl and pushdown stops are read from wrist rotation instead of travel velocity.
        Set("flatbench-20261128-155117.kcs", "flat_bench",
            listOf(2.78, 5.17, 7.51, 9.81, 12.11, 14.31, 16.63, 18.79, 21.01, 23.37, 26.19, 28.51)),
        Set("ezcurl-20261109-175111.kcs", "ez_biceps_curl",
            listOf(2.96, 5.25, 7.65, 10.01, 12.47, 14.93, 17.52, 20.04, 22.70, 25.15)),
        Set("pushdown-20261128-164417.kcs", "cable_pushdown",
            listOf(3.10, 5.36, 7.80, 10.44, 13.26, 15.79, 18.31, 20.89, 23.37, 25.95, 28.59, 30.79)),
    )

    @Test fun everyRepCountsAndItsCueLandsAsTheHandlesGetBack() {
        for (set in sets) {
            val records = SensorCaptureFormat.read(checkNotNull(javaClass.getResourceAsStream("/captures/${set.resource}"))).records
            val firstNs = records.first().sample.timestampNs
            // The watch drops the start-trigger sample and primes with its ready hold, which exports do not keep.
            val samples = records.drop(1).map(SensorRecordQuality::forCounting)
            val first = samples.first()
            val hold = (60 downTo 1).map { first.copy(timestampNs = first.timestampNs - it * 20_000_000L, gyroscopeX = 0f, gyroscopeY = 0f, gyroscopeZ = 0f) }
            val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve(set.exercise))
            detector.beginCounting(); detector.prime(hold)
            val cues = samples.mapNotNull { s -> detector.add(s)?.let { (s.timestampNs - firstNs) / 1e9 + it.cueDelayMs / 1e3 } }
            assertEquals(set.stops.size, cues.size, set.resource)
            val off = cues.zip(set.stops).map { (cue, stop) -> ((cue - stop) * 1000).toInt() }
            // A rep after an uneven pause can sit further ahead. The last rep has no rep after it to disturb; on the flat
            // bench set it was counted only as the bar was racked, so the hold-back adds to an already late count.
            assertTrue(off.dropLast(1).all { it in -350..200 } && off.last() in -350..600, "${set.resource} cue-to-stop ms $off")
            assertTrue(off.sorted()[off.size / 2] in -220..100, "${set.resource} cue-to-stop ms $off")
        }
    }

    @Test fun barbellBenchesCountAtTopLockoutEvenWithUnrackAndWristTilt() {
        val half = 65
        val reps = 6
        val halfSeconds = half * 0.02
        val angle = Math.toRadians(20.0)
        // Start with a short upward unrack, then 6 top-start reps (DOWN -> UP) with wrist pitch.
        val samples = mutableListOf<SensorSample>()
        var idx = 0
        fun addSample(accelUp: Double, omega: Double, theta: Double) {
            val z = 9.80665 + accelUp
            samples += SensorSample(
                (idx++ + 1) * 20_000_000L,
                (-kotlin.math.sin(theta) * z).toFloat(),
                0f,
                (kotlin.math.cos(theta) * z).toFloat(),
                0f,
                omega.toFloat(),
                0f,
                3,
            )
        }
        repeat(25) { addSample(0.0, 0.0, 0.0) }
        // Opening unrack (UP): should NOT lock direction to UP -> DOWN.
        repeat(45) { i ->
            val u = i.toDouble() / 45
            val a = 0.20 * 2 * Math.PI * kotlin.math.sin(2 * Math.PI * u) / (0.9 * 0.9)
            addSample(a, 0.0, 0.0)
        }
        repeat(20) { addSample(0.0, 0.0, 0.0) }
        val firstRepStartIdx = idx
        repeat(reps) {
            // Lowering (DOWN) then press (UP) with wrist pitch.
            for (phaseIdx in 0 until 2 * half) {
                val up = phaseIdx >= half
                val p = (phaseIdx % half).toDouble() / half
                val u = if (up) 1.0 - p else p
                val theta = angle * (u - kotlin.math.sin(2 * Math.PI * u) / (2 * Math.PI))
                val omega = angle * (1.0 - kotlin.math.cos(2 * Math.PI * u)) / halfSeconds * (if (up) -1.0 else 1.0)
                val a = -0.35 * 2 * Math.PI * kotlin.math.sin(2 * Math.PI * u) / (halfSeconds * halfSeconds)
                addSample(a, omega, theta)
            }
        }
        repeat(50) { addSample(0.0, 0.0, 0.0) }

        for (exercise in listOf("flat_bench", "incline_bench", "decline_barbell_bench_press")) {
            val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve(exercise))
            detector.beginCounting()
            val emitted = samples.mapNotNull { s -> detector.add(s)?.let { s.timestampNs } }
            assertEquals(reps, emitted.size, exercise)
            val rep1Turn = samples[firstRepStartIdx + half].timestampNs
            val rep1Top = samples[firstRepStartIdx + 2 * half].timestampNs
            assertTrue(
                emitted.first() in rep1Turn..(rep1Top + 250_000_000L),
                "$exercise rep 1 emitted ${(emitted.first() - rep1Top) / 1_000_000} ms from top lockout (must not wait for 1.5-rep lowering)",
            )
        }
    }
}
