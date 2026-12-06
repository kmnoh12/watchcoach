package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Rep 1 of a lat pulldown buzzed a little after reps 2+ (2026-12-06): with nothing measured yet in the set, its cue waited
 * on the pull family's 1.15 ratio, while reps 2+ use this lifter's measured return. The next set now starts from the
 * timing the previous set measured. Replaying 26 saved pulldown sets: rep 1's median scheduled wait 71 -> 50 ms, most
 * seeded sets 0 ms like their reps 2+; counts and event times identical.
 */
class FirstRepCueSeedTest {
    private class Cue(val emittedNs: Long, val endNs: Long, val delayMs: Long)

    private fun replay(resource: String, seed: CueTiming?): Pair<List<Cue>, CueTiming?> {
        val records = SensorCaptureFormat.read(checkNotNull(javaClass.getResourceAsStream("/captures/$resource"))).records
        val samples = records.drop(1).map(SensorRecordQuality::forCounting)
        val first = samples.first()
        val hold = (60 downTo 1).map { first.copy(timestampNs = first.timestampNs - it * 20_000_000L, gyroscopeX = 0f, gyroscopeY = 0f, gyroscopeZ = 0f) }
        val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve("lat_pull_down"), cueSeed = seed)
        detector.beginCounting(); detector.prime(hold)
        val cues = samples.mapNotNull { s -> detector.add(s)?.let { Cue(s.timestampNs, it.endTimestampNs, it.cueDelayMs) } }
        return cues to detector.cueTiming
    }

    @Test fun nextSetRepOneUsesThePreviousSetsTimingWithoutMovingCounts() {
        val (_, timing) = replay("latpull-20261104-092440.kcs", null)
        assertNotNull(timing)
        val (plain, _) = replay("latpull-20261104-092720.kcs", null)
        val (seeded, _) = replay("latpull-20261104-092720.kcs", timing)
        assertEquals(11, plain.size)
        assertEquals(plain.map { it.emittedNs to it.endNs }, seeded.map { it.emittedNs to it.endNs })
        assertTrue(plain.first().delayMs > 0L, "unseeded rep 1 waits on the family guess")
        assertTrue(seeded.first().delayMs < plain.first().delayMs, "seeded rep 1 ${seeded.first().delayMs} ms vs ${plain.first().delayMs} ms")
        // From rep 2 the set's own measurement takes over, so the seed changes nothing there.
        assertEquals(plain.drop(2).map { it.delayMs }, seeded.drop(2).map { it.delayMs })
    }

    @Test fun cueTimingSurvivesStorageAndRejectsNonsense() {
        val t = CueTiming(900_000_000L, 1.1)
        assertEquals(t, CueTiming.decode(t.encode()))
        assertEquals(CueTiming(null, 0.9), CueTiming.decode(CueTiming(null, 0.9).encode()))
        assertNull(CueTiming.decode(null))
        assertNull(CueTiming.decode("garbage"))
        assertNull(CueTiming.decode("2|900000000|1.1"))
        assertNull(CueTiming.decode("1|99999999999|9.0"))
        assertEquals(CueTiming(900_000_000L, null), CueTiming.decode("1|900000000|NaN"))
    }
}
