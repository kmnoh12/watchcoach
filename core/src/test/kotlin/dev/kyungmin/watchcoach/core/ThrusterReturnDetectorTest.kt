package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ThrusterReturnDetectorTest {
    @Test fun countsEveryRackReturnWithOrWithoutAShoulderPause() {
        for ((period, hold) in listOf(1.4 to 0.0, 2.6 to 0.0, 2.6 to 0.55, 6.0 to 0.0)) {
            for (side in listOf(1, -1)) {
                val events = replay(period, hold, squat = 0.36, press = 0.46, side = side)
                assertEquals(8, events.size, "period=$period hold=$hold side=$side")
                events.forEachIndexed { index, event ->
                    val elapsed = (event.endTimestampNs - START_NS) / 1e9 - 1.5
                    val start = index * (period + hold)
                    assertTrue(elapsed in (start + period * 0.59 + hold)..(start + period + hold))
                }
            }
        }
    }

    @Test fun verticalTravelCountsEvenWhenTheForearmDoesNotBecomeMoreUpright() {
        for ((period, hold) in listOf(1.4 to 0.0, 2.6 to 0.0, 5.0 to 0.55)) {
            for ((rack, top) in listOf(5.0 to 5.0, 5.0 to 20.0, 25.0 to 20.0)) {
                for (side in listOf(1, -1)) {
                    val events = replay(period, hold, 0.36, 0.46, side, rack, top)
                    assertEquals(8, events.size, "period=$period hold=$hold rack=$rack top=$top side=$side")
                }
            }
        }
    }

    @Test fun alreadyMovingAtStartupRecoversByTheSecondRep() {
        val events = replay(2.6, 0.55, 0.36, 0.46, rackTilt = 5.0, topTilt = 5.0, start = 0.12)
        val cycles = events.map { ((it.endTimestampNs - START_NS) / 1e9 + 0.12 * 2.6) / 3.15 }
            .map(Double::toInt)
        assertTrue(cycles == (0..7).toList() || cycles == (1..7).toList(), "events in cycles $cycles")
    }

    @Test fun aSquatOrAPressAloneIsNotAThruster() {
        assertTrue(replay(2.6, 0.0, squat = 0.36, press = 0.0).isEmpty())
        assertTrue(replay(2.6, 0.0, squat = 0.0, press = 0.46).isEmpty())
        assertTrue(replay(2.6, 0.0, squat = 0.0, press = 0.0).isEmpty())
    }

    @Test fun newAndOldPhonesGetDifferentFrozenVersions() {
        val current = ExerciseTrackingProfiles.resolve("thruster")
        val known = DetectorCompatibility.announced
        val old = DetectorCompatibility.forPhone(current, known - "thruster-squat-press-return")
        assertEquals("vertical-press-return-family-v2+rest1", old.id)
        assertEquals("vertical-press-return-family-v2", DetectorCompatibility.forPhone(current, emptySet()).id)
        val updated = DetectorCompatibility.forPhone(current, known)
        assertEquals(ThrusterReturnDetector.ID, updated.id)
        assertEquals(updated, TrackingProfileSnapshot.decode(TrackingProfileSnapshot.encode(updated)))
        assertEquals(old, TrackingProfileSnapshot.decode(TrackingProfileSnapshot.encode(old)))
    }

    private fun replay(
        period: Double, hold: Double, squat: Double, press: Double, side: Int = 1,
        rackTilt: Double = 50.0, topTilt: Double = 12.0, start: Double? = null,
    ): List<ProfiledMotionRepEvent> {
        val phases = doubleArrayOf(0.0, 0.22, 0.40, 0.59, 0.81, 1.0)
        val heights = doubleArrayOf(0.0, -squat, 0.0, press, press * 0.35, 0.0)
        val squatTilt = if (squat > 0.0) rackTilt + 4.0 else rackTilt
        val overheadTilt = if (press > 0.0) topTilt else rackTilt
        val loweringTilt = overheadTilt + (rackTilt - overheadTilt) * 0.69
        val tilts = doubleArrayOf(rackTilt, squatTilt, rackTilt, overheadTilt, loweringTilt, rackTilt)
        val slopes = DoubleArray(phases.size)
        if (hold == 0.0 && squat > 0.0 && press > 0.0) slopes[2] = 1.9

        fun phase(time: Double): Double {
            val elapsed = time + (start?.times(period) ?: -1.5)
            val cycle = period + hold
            if (elapsed <= 0.0 || elapsed >= 8 * cycle) return 0.0
            val inCycle = elapsed % cycle
            return (inCycle - (inCycle - period * 0.40).coerceIn(0.0, hold)) / period
        }
        fun tilt(time: Double) = curve(phase(time), phases, tilts) * PI / 180.0
        fun height(time: Double) = curve(phase(time), phases, heights, slopes)

        val step = 0.02
        val profile = DetectorCompatibility.forPhone(
            ExerciseTrackingProfiles.resolve("thruster"), DetectorCompatibility.announced,
        )
        val detector = ProfiledMotionRepDetector(profile, handwardX = side)
        val samples = (0..((8 * (period + hold) + 4) / step).toInt()).map { index ->
            val time = index * step
            val pitch = tilt(time)
            val vertical = (height(time + step) - 2 * height(time) + height(time - step)) / (step * step)
            val force = 9.80665 + vertical
            val rate = (tilt(time + step / 2) - tilt(time - step / 2)) / step
            SensorSample(
                START_NS + index * 20_000_000L,
                0f, (side * force * cos(pitch)).toFloat(), (-force * sin(pitch)).toFloat(),
                (side * rate).toFloat(), 0f, 0f, 3,
            )
        }
        val prep = if (start == null) 35 else 0
        detector.prime(samples.take(prep))
        val live = samples.drop(prep).mapNotNull(detector::add)
        assertTrue(detector.finishAll().isEmpty())
        assertTrue(live.all(VerticalRepAmplitude::accepts))
        return live
    }

    private fun curve(phase: Double, grid: DoubleArray, values: DoubleArray, slopes: DoubleArray? = null): Double {
        val i = grid.indexOfFirst { it > phase }.let { if (it == -1) grid.lastIndex else it } - 1
        val span = grid[i + 1] - grid[i]
        val t = (phase - grid[i]) / span
        val blend = t * t * (3 - 2 * t)
        val fromSlope = slopes?.get(i) ?: 0.0
        val toSlope = slopes?.get(i + 1) ?: 0.0
        return values[i] * (1 - blend) + values[i + 1] * blend +
            span * t * (1 - t) * ((1 - t) * fromSlope - t * toSlope)
    }

    private companion object {
        const val START_NS = 1_000_000_000L
    }
}
