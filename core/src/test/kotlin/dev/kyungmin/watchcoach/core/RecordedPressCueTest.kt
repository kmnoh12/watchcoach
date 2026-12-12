package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Seated chest press cue timing on recorded sets (2026-12-13, user report "the buzz and count are a little ahead").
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
            // Rep 1 has no tempo yet, so its fixed hold-back may run a little further ahead.
            assertTrue(off.first() in -300..200 && off.drop(1).all { it in -250..200 }, "${set.resource} cue-to-stop ms $off")
            assertTrue(off.sorted()[off.size / 2] in -150..100, "${set.resource} cue-to-stop ms $off")
        }
    }
}
