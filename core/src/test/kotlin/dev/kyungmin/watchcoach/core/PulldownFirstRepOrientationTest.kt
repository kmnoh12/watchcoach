package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Lat pulldown rep 1 (2026-12-06): until the window held 3 s of motion the pulldown kept the opening vote's sign, so on
 * 9 of 26 saved sets rep 1 counted part-way through the stroke while reps 2+ count when the handle is back up. From
 * 1.75 s gravity points the axis up in time for rep 1. On this set (12 saved reps) the handle's upward return ends
 * 2.62 s in; rep 1 used to count at 1.90 s and now counts with the return like the rest. Count unchanged.
 */
class PulldownFirstRepOrientationTest {
    @Test fun repOneCountsAtTheReturnLikeTheOtherReps() {
        val records = SensorCaptureFormat.read(checkNotNull(javaClass.getResourceAsStream("/captures/latpull-20261116-175905.kcs"))).records
        val samples = records.drop(1).map(SensorRecordQuality::forCounting)
        val first = samples.first()
        val hold = (60 downTo 1).map { first.copy(timestampNs = first.timestampNs - it * 20_000_000L, gyroscopeX = 0f, gyroscopeY = 0f, gyroscopeZ = 0f) }
        val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve("lat_pull_down"))
        detector.beginCounting(); detector.prime(hold)
        val counts = samples.mapNotNull { s -> detector.add(s)?.let { (s.timestampNs - first.timestampNs) / 1e9 } }
        assertEquals(12, counts.size + detector.finishAll().size)
        assertTrue(counts.first() in 2.62..3.40, "rep 1 counted at ${counts.first()} s; the return ends at 2.62 s")
    }
}
