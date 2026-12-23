package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Counts that recorded sets showed on a wrist that was not repeating anything: after a shoulder press lands and the lifter
 * sits still, on the first jerk of a pulldown, and half a rep early on a fly after a settle. Synthetic versions of each;
 * the recordings themselves stay out of the repository.
 */
class StillAndTwitchRepTest {
    private class Motion {
        val samples = mutableListOf<SensorSample>()
        private var t = 1_000_000_000L
        private var tilt = 0.0
        val nowNs: Long get() = t

        /** [vertical] is the hand's upward acceleration; the watch is tilted by the running roll about x. */
        fun step(vertical: Double, roll: Double, spin: Double = 0.0) {
            tilt += roll * .02
            val a = 9.80665 + vertical
            samples += SensorSample(t, 0f, (a * sin(tilt)).toFloat(), (a * cos(tilt)).toFloat(), roll.toFloat(), 0f, spin.toFloat())
            t += 20_000_000L
        }
        fun still(seconds: Double) = repeat((seconds * 50).toInt()) { step(0.0, 0.0) }
        /** Moves the hand [metres] (up positive) while turning at up to [turn] rad/s (roll) or [spin] rad/s (about gravity). */
        fun stroke(seconds: Double, metres: Double, turn: Double = 0.0, spin: Double = 0.0) {
            val n = (seconds * 50).toInt()
            for (i in 0 until n) {
                val phase = PI * i / n
                step(metres / 2 * (PI / seconds) * (PI / seconds) * cos(phase), turn * sin(phase), spin * sin(phase))
            }
        }
    }

    private fun count(exercise: String, samples: List<SensorSample>, version: String? = null, prime: List<SensorSample> = emptyList()): List<Long> {
        val profile = ExerciseTrackingProfiles.resolve(exercise).let { if (version == null) it else it.copy(id = version) }
        val detector = ProfiledMotionRepDetector(profile)
        detector.beginCounting()
        if (prime.isNotEmpty()) detector.prime(prime)
        return (samples.mapNotNull(detector::add) + detector.finishAll()).map { it.endTimestampNs }
    }

    private fun shoulderPress(reps: Int, up: Double, down: Double, landing: Boolean) = Motion().apply {
        still(1.5)
        repeat(reps) { stroke(up, .4, .25); stroke(down, -.4, -.25) }
        if (landing) {
            // The stack lands, the hands bounce and settle 30 degrees away on the grips; then nothing moves.
            stroke(.4, .10, PI * PI / 6 / 2 / .4)
        }
        still(5.0)
    }.samples

    @Test fun sittingStillAfterTheWeightLandsIsNotAShoulderPress() {
        val set = shoulderPress(10, 1.0, 1.4, landing = true)
        for (id in listOf("machine_shoulder_press", "machine_shoulder_press_plate", "dumbbell_shoulder_press", "smith_shoulder_press")) {
            assertEquals(11, count(id, set, "vertical-press-return-family-v2").size, id)
            assertEquals(count(id, set, "vertical-press-return-family-v2").take(10), count(id, set), id)
        }
    }

    @Test fun shoulderPressesKeepEveryRepAtAnyTempo() {
        for ((up, down) in listOf(.7 to .8, 1.0 to 1.4, 1.5 to 2.0, 2.0 to 2.5)) {
            val set = shoulderPress(8, up, down, landing = false)
            assertEquals(count("machine_shoulder_press", set, "vertical-press-return-family-v2"), count("machine_shoulder_press", set), "$up/$down")
        }
    }

    private fun pulldown(reps: Int, turn: Double, twitch: Boolean) = Motion().apply {
        still(1.2)
        if (twitch) { stroke(.6, -.10, spin = .1); stroke(.6, .10, spin = -.1); still(.8) }
        repeat(reps) { stroke(1.1, -.45, spin = turn); still(.25); stroke(1.3, .45, spin = -turn * 1.1 / 1.3); still(.9) }
        still(3.0)
    }.samples

    @Test fun aSmallJerkBeforeTheFirstPullIsNotAPulldown() {
        val set = pulldown(8, .9, twitch = true)
        for ((id, old) in listOf("lat_pull_down" to "pull-return-family-v7", "machine_pulldown_plate" to "pull-return-family-v5")) {
            val before = count(id, set, old)
            assertEquals(9, before.size, id)
            assertEquals(before.drop(1), count(id, set), id)
        }
    }

    /** Someone whose wrist hardly turns still gets every rep: the second one proves the first. */
    @Test fun pulldownsWithAQuietWristAllCount() {
        for (turn in listOf(.05, .2, .9)) {
            val set = pulldown(8, turn, twitch = false)
            assertEquals(count("lat_pull_down", set, "pull-return-family-v7"), count("lat_pull_down", set), "turn=$turn")
        }
    }

    @Test fun aSettleAfterTheReadyBuzzDoesNotTurnTheFlyAround() {
        val hold = Motion().apply { still(1.3) }
        val set = Motion().apply {
            still(1.3)
            stroke(.4, 0.0, spin = -.35); still(.3)
            repeat(8) { stroke(1.3, 0.0, spin = 1.2); stroke(1.3, 0.0, spin = -1.2); still(.4) }
            still(3.0)
        }.samples.drop(hold.samples.size)
        val firstReturn = hold.nowNs + 700_000_000L + 2_600_000_000L
        val before = count("machine_fly", set, "multi-axis-return-family-v4", hold.samples)
        val now = count("machine_fly", set, prime = hold.samples)
        assertEquals(8, now.size)
        assertTrue(abs(now.first() - firstReturn) < 800_000_000L, "first count ${(now.first() - firstReturn) / 1e9} s from the return")
        assertTrue(abs(before.first() - firstReturn) > 1_500_000_000L, "v4 ${before.size} ${(before.first() - firstReturn) / 1e9}")
    }
}
