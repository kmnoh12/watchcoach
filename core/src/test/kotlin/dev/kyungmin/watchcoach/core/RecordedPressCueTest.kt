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
        // [RecordedSetCues]: before 2026-12-13 these three buzzed 0.3-0.4 s ahead of the stop. Curl and pushdown
        // stops are read from wrist rotation instead of travel velocity.
        Set("flatbench-20261128-155117.kcs", "flat_bench",
            listOf(4.14, 6.51, 8.83, 11.11, 13.37, 15.63, 17.89, 20.07, 22.33, 25.23, 27.51, 29.69)),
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
}
