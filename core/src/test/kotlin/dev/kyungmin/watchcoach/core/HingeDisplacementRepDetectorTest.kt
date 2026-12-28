package dev.kyungmin.watchcoach.core

import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Analytic height cycles (down and back up) fed through the production routing of the hinge lifts. */
class HingeDisplacementRepDetectorTest {
    private val g = 9.80665
    private val stepNs = 20_000_000L

    private fun stream(
        periodS: Double, reps: Int, travelM: Double, accelNoise: Double = 0.0, tiltDeg: Double = 0.0,
        gyroNoise: Double = 0.0, swayOnly: Boolean = false,
    ): Pair<List<SensorSample>, List<SensorSample>> {
        val random = Random(11)
        val tilt = Math.toRadians(tiltDeg)
        fun sample(t: Double, ns: Long, az: Double): SensorSample {
            // Up axis tilted by `tilt` about X: specific force (g + az) along it.
            val f = g + az
            return SensorSample(
                ns,
                (random.nextGaussian() * accelNoise).toFloat(),
                (f * sin(tilt) + random.nextGaussian() * accelNoise).toFloat(),
                (f * cos(tilt) + random.nextGaussian() * accelNoise).toFloat(),
                (random.nextGaussian() * gyroNoise).toFloat(), (random.nextGaussian() * gyroNoise).toFloat(), (random.nextGaussian() * gyroNoise).toFloat(),
                3,
            )
        }
        var ns = 1_000_000_000L
        val prep = (0 until 150).map { val s = sample(0.0, ns, 0.0); ns += stepNs; s }
        val work = ArrayList<SensorSample>()
        val w = 2 * PI / periodS
        val half = travelM / 2
        val total = ((reps * periodS + 8.0) * 50).toInt()
        for (i in 0 until total) {
            val t = i * 0.02
            val inRep = t < reps * periodS
            // height = half * cos(w t) - half: starts at the top (0), goes down by travel, returns.
            val az = if (inRep && !swayOnly) -half * w * w * cos(w * t) else if (swayOnly) -0.02 * w * w * cos(w * t) else 0.0
            work += sample(t, ns, az); ns += stepNs
        }
        return prep to work
    }

    private fun count(prep: List<SensorSample>, work: List<SensorSample>, id: String = "conventional_deadlift"): Int {
        val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve(id))
        detector.beginCounting()
        detector.prime(prep)
        val live = work.mapNotNull { detector.add(it) }
        return live.size + detector.finishAll().size
    }

    @Test fun tenRepsAtEveryTempoAndWatchLevelNoise() {
        for (period in listOf(2.1, 2.6, 3.25, 3.9)) for (noise in listOf(0.0, 0.05, 0.15)) {
            val (prep, work) = stream(period, 10, 0.4, accelNoise = noise, gyroNoise = noise / 5)
            assertEquals(10, count(prep, work), "period $period noise $noise")
        }
    }

    @Test fun startingTiltDoesNotChangeTheCount() {
        for (tilt in listOf(-15.0, 15.0)) {
            val (prep, work) = stream(3.25, 10, 0.4, accelNoise = 0.05, tiltDeg = tilt, gyroNoise = 0.01)
            assertEquals(10, count(prep, work), "tilt $tilt")
        }
    }

    @Test fun stillAndSmallSwayCountNothing() {
        for (id in listOf("conventional_deadlift", "sumo_deadlift", "romanian_deadlift_barbell")) {
            val (prep, still) = stream(3.0, 0, 0.0, accelNoise = 0.15, gyroNoise = 0.03)
            assertEquals(0, count(prep, still, id), "$id still")
            val (prep2, sway) = stream(2.5, 10, 0.0, accelNoise = 0.05, swayOnly = true)
            assertEquals(0, count(prep2, sway, id), "$id sway")
        }
    }

    @Test fun rackPullDoesNotFinalizeAStationaryWristRelease() {
        val profile = DetectorCompatibility.forPhone(
            ExerciseTrackingProfiles.resolve("rack_pull"), DetectorCompatibility.announced,
        )
        val detector = ProfiledMotionRepDetector(profile)
        detector.beginCounting()
        fun roll(timeS: Double): Double {
            val phase = ((timeS - 2.2) / 0.65).coerceIn(0.0, 1.0)
            return 0.75 * sin(phase * PI / 2) * sin(phase * PI / 2)
        }
        // A held bar and then a wrist turn in place, with a small change in the accelerometer baseline.
        val samples = (0..850).map { index ->
            val timeS = index * 0.02
            val angle = roll(timeS)
            val gyroY = (roll(timeS + 0.01) - roll(timeS - 0.01)) / 0.02
            val held = timeS <= 2.0
            val z = if (held) 4.89 else 4.75
            val x = 0.12
            SensorSample(
                1_000_000_000L + index * stepNs,
                (x * cos(angle) - z * sin(angle)).toFloat(),
                if (held) 8.74f else 8.58f,
                (x * sin(angle) + z * cos(angle)).toFloat(),
                0f, gyroY.toFloat(), 0f, 3,
            )
        }
        assertEquals(0, samples.count { detector.add(it) != null })
        assertTrue(detector.finishAll().isEmpty())
    }

    @Test fun aMissingTurnaroundDoesNotKeepThePreGapHingeCandidate() {
        val (prep, work) = stream(periodS = 2.6, reps = 10, travelM = 0.4)
        val firstAfterGap = work[77].timestampNs
        val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve("romanian_deadlift_dumbbell"))
        detector.beginCounting()
        detector.prime(prep)
        // 24 missing 50 Hz samples around the first turnaround give a 500 ms gap.
        val live = work.filterIndexed { i, _ -> i !in 53..76 }.mapNotNull(detector::add)
        assertTrue(live.isNotEmpty(), "Later fully observed repetitions should recover")
        assertTrue(live.all { it.startTimestampNs >= firstAfterGap },
            "The interrupted repetition must not bridge the gap: " + live.firstOrNull())
    }
}
