package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 2027-01-01: a rep let back slowly among normal ones was dropped. */
class UnevenTempoTest {
    private val step = 20_000_000L

    /** An arm swinging up [range] rad about the watch's Y axis and back; every second rep after the third comes back [slow] times slower. */
    private fun set(reps: Int, range: Double, slow: Double, upS: Double = 0.95, downS: Double = 1.3): List<SensorSample> {
        val samples = mutableListOf<SensorSample>()
        fun add(angle: Double, rate: Double) {
            samples += SensorSample((samples.size + 1) * step, (-9.80665 * sin(angle)).toFloat(), 0f, (9.80665 * cos(angle)).toFloat(),
                0f, rate.toFloat(), 0f, 3)
        }
        fun stroke(seconds: Double, up: Boolean) {
            val n = (seconds * 50).toInt()
            for (i in 0 until n) {
                val u = (i + 0.5) / n
                val share = (1 - cos(PI * u)) / 2
                add(range * if (up) share else 1 - share, (if (up) 1 else -1) * range * PI / 2 / seconds * sin(PI * u))
            }
        }
        repeat(60) { add(0.0, 0.0) }
        for (rep in 0 until reps) {
            stroke(upS, true)
            stroke(downS * if (rep >= 3 && rep % 2 == 1) slow else 1.0, false)
            repeat(8) { add(0.0, 0.0) }
        }
        repeat(60) { add(0.0, 0.0) }
        return samples
    }

    private fun count(id: String, samples: List<SensorSample>, old: Boolean = false): Int {
        val profile = DetectorCompatibility.forPhone(ExerciseTrackingProfiles.resolve(id), DetectorCompatibility.announced -
            if (old) DetectorCompatibility.tempoChanges.map { it.name }.toSet() else emptySet())
        if (profile.signal == TrackingSignal.FOREARM_ROTATION) {
            val d = ForearmRotationRepDetector(profile)
            d.beginCounting()
            return samples.count { d.add(it) != null } + if (d.finish() != null) 1 else 0
        }
        val d = ProfiledMotionRepDetector(profile)
        d.beginCounting()
        d.prime(samples.take(60))
        return samples.drop(60).count { d.add(it) != null } + d.finishAll().size
    }

    @Test fun aSlowReturnKeepsItsRep() {
        for (id in listOf("external_rotation", "single_arm_cable_external_rotation", "dumbbell_pullover",
            "dumbbell_lateral_raise", "machine_lateral_raise", "one_arm_cable_lateral")) {
            val back = if (id == "dumbbell_pullover") 1.8 else 1.3
            val slow = set(10, 1.2, 2.4, downS = back)
            assertEquals(10, count(id, set(10, 1.2, 1.0, downS = back)), "$id steady")
            assertEquals(10, count(id, slow), "$id slow returns")
            assertTrue(count(id, slow, old = true) < 10, "$id: the old rules dropped them")
        }
    }

    /** Getting the arm into position slowly is not the first half of a rep: it used to shift the count by half a rep. */
    @Test fun aSlowSetUpMoveDoesNotShiftTheCount() {
        val reps = set(8, 1.2, 1.0)
        val n = 125
        val still = reps.take(60)
        fun at(index: Int, angle: Double, rate: Double) = SensorSample((index + 1) * step, (-9.80665 * sin(angle)).toFloat(), 0f,
            (9.80665 * cos(angle)).toFloat(), 0f, rate.toFloat(), 0f, 3)
        val setUp = (0 until n).map { i ->
            val u = (i + 0.5) / n
            at(60 + i, 1.2 * (1 + cos(PI * u)) / 2, -1.2 * PI / 2 / (n / 50.0) * sin(PI * u))
        }
        val samples = still + setUp + reps.drop(60).map { it.copy(timestampNs = it.timestampNs + n * step) }
        for (id in listOf("external_rotation", "single_arm_cable_external_rotation"))
            assertEquals(count(id, samples, old = true), count(id, samples), id)
    }

    @Test fun olderPhonesKeepTheirRules() {
        for (change in DetectorCompatibility.tempoChanges) for (id in change.exercises) {
            val profile = ExerciseTrackingProfiles.resolve(id)
            assertEquals(change.id, profile.id)
            assertEquals(change.replaces, DetectorCompatibility.forPhone(profile, DetectorCompatibility.announced - change.name)
                .id.substringBefore('+'), id)
        }
    }
}
