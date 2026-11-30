package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MachineBenchTravelTest {
    // Independent straight rail. Position u - sin(2πu)/2π has zero velocity and
    // acceleration at each endpoint. Express both gravity and travel in the rotating watch.
    private fun rail(halfSteps: Int, wristPitch: Double, reps: Int, travel: Double = .32, slope: Double = 70.0): List<SensorSample> {
        val halfSeconds = halfSteps * .02
        val railAngle = Math.toRadians(slope)
        return (-150 until 2 * halfSteps * reps + 150).map { i ->
            val moving = i in 0 until 2 * halfSteps * reps
            val back = moving && (i / halfSteps) % 2 == 1
            val phase = if (moving) (i % halfSteps).toDouble() / halfSteps else 0.0
            val u = if (back) 1 - phase else phase
            val angle = Math.toRadians(wristPitch)
            val theta = angle * (u - sin(2 * PI * u) / (2 * PI))
            val omega = angle * (1 - cos(2 * PI * u)) / halfSeconds * (if (back) -1 else 1)
            val accel = travel * 2 * PI * sin(2 * PI * u) / (halfSeconds * halfSeconds)
            val x = cos(railAngle) * accel
            val z = sin(railAngle) * accel + 9.80665
            SensorSample((i + 151) * 20_000_000L, (cos(theta) * x - sin(theta) * z).toFloat(), 0f,
                (sin(theta) * x + cos(theta) * z).toFloat(), 0f, omega.toFloat(), 0f, 3)
        }
    }

    private fun replay(samples: List<SensorSample>, version: Int? = null, prep: Int = 150): List<Long> {
        val p = ExerciseTrackingProfiles.resolve("flat_machine_bench_press")
        val d = ProfiledMotionRepDetector(if (version == null) p else TrackingProfileSnapshot.decode(
            TrackingProfileSnapshot.encode(p.copy(id = "translation-press-return-family-v$version"))))
        d.beginCounting(); if (prep > 0) d.prime(samples.take(prep))
        val events = samples.drop(prep).mapNotNull { s ->
            val event = d.add(s)
            assertFalse(d.rackSettled, "no contact on this rail")
            event?.let {
                assertTrue(it.startTimestampNs < it.turnaroundTimestampNs && it.turnaroundTimestampNs < it.endTimestampNs)
                s.timestampNs // When the caller actually receives this rep, not a backdated event end.
            }
        }
        assertTrue(d.finishAll().isEmpty(), "no extra rep in the stationary tail")
        return events
    }

    @Test fun continuousShorterPressesAreNotSeparateOneWayPlacements() {
        val halfSteps = 65
        for (pitch in listOf(-7.0, 7.0)) {
            val samples = rail(halfSteps, pitch, 12)
            assertEquals(1, replay(samples, version = 1).size, "reproduce frozen v1 pitch=$pitch")
            val current = replay(samples)
            assertEquals(12, current.size, "full press/returns, including past ten; pitch=$pitch")
            current.forEachIndexed { i, emitted ->
                val turn = samples[150 + (2 * i + 1) * halfSteps].timestampNs
                val end = samples[150 + (2 * i + 2) * halfSteps].timestampNs
                assertTrue(emitted in turn..(end + 250_000_000L), "rail rep ${i + 1}, pitch=$pitch: $emitted outside return window")
            }
        }
    }

    @Test fun firstPressAndReturnAreNotPairedWithTheFollowingPress() {
        val half = 65
        val samples = rail(half, -15.0, 12, travel = .368, slope = 30.0)
        val old = replay(samples, version = 2)
        assertEquals(12, old.size)
        assertTrue(old.first() > samples[150 + 2 * half].timestampNs + 250_000_000L)
        val current = replay(samples)
        assertEquals(12, current.size)
        assertEquals(current, replay(samples, prep = 0), "a quiet start delivered live also establishes gravity")
        current.forEachIndexed { i, emitted ->
            val turn = samples[150 + (2 * i + 1) * half].timestampNs
            val end = samples[150 + (2 * i + 2) * half].timestampNs
            assertTrue(emitted in turn..(end + 250_000_000L), "rep ${i + 1} emitted ${(emitted - end) / 1_000_000} ms from return")
        }
    }

    @Test fun restartedPreparationDoesNotBlendAnOldWristPoseIntoGravity() {
        val samples = rail(65, -15.0, 6, travel = .368, slope = 30.0)
        // The last 1.5 seconds are a complete new quiet pose after a gap or a bad sample.
        val last = samples.drop(75)
        val expected = replay(last, prep = 75)
        assertEquals(6, expected.size)
        val other = samples.take(75).map { it.copy(accelerationX = 9.80665f, accelerationZ = 0f) }
        val gap = other + last.map { it.copy(timestampNs = it.timestampNs + 600_000_000L) }
        assertEquals(expected.map { it + 600_000_000L }, replay(gap))
        val bad = other.dropLast(1) + other.last().copy(sensorAccuracy = 0) + last
        assertEquals(expected, replay(bad))
        val moving = samples.drop(150 + 32)
        assertEquals(replay(moving, version = 2, prep = 0), replay(moving, prep = 0), "no invented opening pose mid-stroke")
    }
}
