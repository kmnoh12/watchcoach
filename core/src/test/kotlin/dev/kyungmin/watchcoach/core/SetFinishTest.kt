package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * How a set finishes (recorded sets of 2026-12-24, rebuilt synthetically): the bump of a landing weight must not hold the
 * set open, putting the dumbbells down is not a press, and a raise is not found seconds later in the quiet after the last one.
 */
class SetFinishTest {
    private class Motion(private val wrist: Int, private val pace: Double) {
        val samples = mutableListOf<SensorSample>()
        private var t = 1_000_000_000L
        private var tilt = 0.0
        val nowS: Double get() = (t - 1_000_000_000L) / 1e9

        fun step(vertical: Double, roll: Double) {
            tilt += roll * .02
            val a = 9.80665 + vertical
            samples += SensorSample(t, 0f, (a * sin(tilt)).toFloat() * wrist, (a * cos(tilt)).toFloat(), roll.toFloat(), 0f, 0f, 3)
            t += 20_000_000L
        }
        fun still(seconds: Double) = repeat((seconds * 50).toInt()) { step(0.0, 0.0) }
        fun stroke(seconds: Double, metres: Double, turn: Double) {
            val s = seconds / pace
            val n = (s * 50).toInt()
            for (i in 0 until n) step(metres / 2 * (PI / s) * (PI / s) * cos(PI * i / n), turn * pace * sin(PI * i / n))
        }
        fun press() { stroke(1.0, .4, .5); stroke(1.2, -.4, -.5 / 1.2) }
        /** Lowered at a steady speed (m/s) for some seconds and braked at the bottom in 0.16 s, the forearm turning back at the end. */
        fun land(speed: Double, seconds: Double) {
            val start = (10 / pace).toInt(); val steady = (seconds / pace * 50).toInt(); val brake = 8; val turn = (20 / pace).toInt()
            for (i in 0 until start + steady + brake) {
                val vertical = if (i < start) -speed * pace / (start * .02) else if (i < start + steady) 0.0 else speed * pace / (brake * .02)
                val k = i - (start + steady + brake - turn)
                step(vertical, if (k < 0) 0.0 else -1 / PI * PI / 2 / (turn * .02) * sin(PI * k / turn))
            }
        }
        /** From the top to the thighs: the forearm turns over. */
        fun putDown() = stroke(1.4, -.8, PI * PI / 2 / 1.4)
    }

    private class Result(val reps: Int, val endS: Double?)

    private fun run(exercise: String, version: String?, target: Int, samples: List<SensorSample>): Result {
        val profile = ExerciseTrackingProfiles.resolve(exercise).let { if (version == null) it else it.copy(id = version) }
        val detector = ProfiledMotionRepDetector(profile).apply { beginCounting() }
        val gate = SetEndGate()
        var reps = 0
        for (s in samples) {
            // A frozen version is the engine as it was, before setEndCandidateNs covered it.
            val candidate = if (version == null) detector.setEndCandidateNs(s.timestampNs, reps >= target) else detector.candidateStartNs
            if (gate.shouldEnd(s.timestampNs, candidate, detector.maximumCycleNs,
                    SetEndGate.waitNs(reps, target, 3_000_000_000L), detector.setEndMotionNs(reps >= target)))
                return Result(reps, (s.timestampNs - samples.first().timestampNs) / 1e9)
            val event = detector.add(s) ?: continue
            if ((profile.family != MotionFamily.VERTICAL_PRESS_RETURN || VerticalRepAmplitude.accepts(event)) && gate.rep(event.endTimestampNs)) reps++
        }
        return Result(reps, null)
    }

    private fun variants(block: (Int, Double) -> Unit) { for (wrist in listOf(1, -1)) for (pace in listOf(.75, 1.0, 1.25)) block(wrist, pace) }

    @Test fun aLandingBumpDoesNotKeepTheSetOpen() = variants { wrist, pace ->
        if (pace > 1.0) return@variants // a perfectly sharp fast stop rebounds in the filter as much as a small press
        val motion = Motion(wrist, pace)
        motion.still(1.5)
        repeat(8) { motion.press() }
        motion.stroke(.5, .03, .3)
        val stopped = motion.nowS
        motion.still(12.0)
        val old = run("machine_shoulder_press", "vertical-press-return-family-v3", 8, motion.samples)
        val now = run("machine_shoulder_press", null, 8, motion.samples)
        assertEquals(8, now.reps)
        assertTrue(now.endS!! - stopped in 0.8..1.8, "pace $pace: closed ${now.endS - stopped} s after the stop, v3 ${old.endS?.minus(stopped)}")
    }

    /** 2026-12-27 machine_shoulder_press set2: a weak-peak landing rebound whose leaky tail crosses 0.5x area must not hold the set open. */
    @Test fun aWeakPeakLandingReboundDoesNotStallSetEnd() = variants { wrist, pace ->
        val motion = Motion(wrist, pace)
        motion.still(1.5)
        repeat(8) { motion.press() }
        // Weak upward rebound (small peak, long leaky tail) when the stack lands, then a wrist glance 3.5 s later.
        motion.stroke(0.9, 0.10, 0.25)
        val stopped = motion.nowS
        motion.still(3.5)
        motion.stroke(0.3, 0.0, 0.45) // glancing at the watch while waiting
        motion.still(8.0)
        val old = run("machine_shoulder_press", "vertical-press-return-family-v3", 8, motion.samples)
        val now = run("machine_shoulder_press", null, 8, motion.samples)
        assertEquals(8, now.reps)
        assertTrue((old.endS ?: 99.0) - stopped > 5.0, "v3 baseline must stall on pace $pace")
        assertTrue(now.endS != null && now.endS - stopped < 3.4,
            "pace $pace: closed ${now.endS?.minus(stopped)} s after stop (stalled past the 3.5 s glance)")
    }

    @Test fun restingAtTheTopOfAnExtraPressEndsNoEarlierThanBefore() = variants { wrist, pace ->
        val motion = Motion(wrist, pace)
        motion.still(1.5)
        repeat(9) { motion.press() }
        motion.stroke(1.0, .4, .5); motion.still(2.5); motion.stroke(1.2, -.4, -.5 / 1.2)
        motion.still(6.0)
        val old = run("machine_shoulder_press", "vertical-press-return-family-v3", 9, motion.samples)
        val now = run("machine_shoulder_press", null, 9, motion.samples)
        assertEquals(old.reps, now.reps)
        if (old.endS != null) assertTrue(now.endS!! >= old.endS, "pace $pace: ${old.endS} -> ${now.endS}")
    }

    @Test fun puttingTheDumbbellsDownIsNotAPress() = variants { wrist, pace ->
        fun set(finish: Motion.() -> Unit) = Motion(wrist, pace).apply { still(1.5); repeat(8) { press() }; finish(); still(6.0) }.samples
        fun reps(samples: List<SensorSample>, version: String? = null) = run("dumbbell_shoulder_press", version, 20, samples).reps
        val held = set { stroke(1.0, .4, .5); still(1.6); putDown() }
        // A slow press followed by a motionless hold already counts during the hold, in v3 too.
        if (pace >= 1.0) assertEquals(8, reps(held), "held at the top, pace $pace")
        val lifted = set { stroke(.5, .04, .2); putDown() }
        assertEquals(8, reps(lifted), "lifted a little, pace $pace")
        if (pace < 1.0) assertEquals(9, reps(lifted, "vertical-press-return-family-v3"), "v3, pace $pace")
        val straight = set { stroke(1.0, .4, .5); putDown(); stroke(.6, .02, .4); stroke(.6, -.02, -.4) }
        assertEquals(reps(straight, "vertical-press-return-family-v3"), reps(straight), "pressed and lowered in one go, pace $pace")
        val paused = set { stroke(1.0, .4, .5); still(1.6); stroke(1.2, -.4, -.5 / 1.2) }
        assertEquals(reps(paused, "vertical-press-return-family-v3"), reps(paused), "paused last rep, pace $pace")
        assertEquals(9, reps(set { stroke(2.2, .4, .5 / 2.2); stroke(1.6, -.4, -.5 / 1.6) }), "slow last rep, pace $pace")
    }

    /** Recorded curls and triceps of 2026-10-20..12-22: the bar is put away and the hand rests 25-50 degrees off the starting pose. */
    @Test fun aHandRestingAwayFromTheStartDoesNotKeepACurlSetOpen() = variants { wrist, pace ->
        for (id in listOf("ez_biceps_curl", "incline_curl", "cable_pushdown", "rope_overhead_extension")) {
            fun Motion.turn(degrees: Double, seconds: Double) = stroke(seconds, 0.0, Math.toRadians(degrees) * PI / 2 / seconds)
            fun set(finish: Motion.() -> Unit) = Motion(wrist, pace).apply {
                still(1.5); repeat(8) { turn(100.0, 1.1); turn(-100.0, 1.1) }; finish()
            }
            val rested = set { turn(35.0, .6) }
            val stopped = rested.nowS
            rested.still(15.0)
            val done = run(id, null, 8, rested.samples)
            assertEquals(8, done.reps, id)
            assertTrue(done.endS!! - stopped in 1.0..3.0, "$id pace $pace: closed ${done.endS - stopped} s after the hand stopped")
            // Two reps still owed: the same rest keeps the set open as long as before.
            val owed = run(id, null, 10, rested.samples)
            assertTrue((owed.endS ?: 99.0) - stopped > 5.5, "$id pace $pace: closed ${owed.endS?.minus(stopped)} s into a rest before the target")
            // One more rep, squeezed for 3 s, still counts (overhead extensions already allowed only 2.5 rep lengths).
            val extra = set { turn(100.0, 1.1); still(if (id == "rope_overhead_extension") 1.5 else 3.0); turn(-100.0, 1.1); still(6.0) }
            assertEquals(9, run(id, null, 8, extra.samples).reps, "$id pace $pace")
        }
    }

    /** Recorded shoulder presses of 2026-10-22..12-02: braking the last lowering reads as a new press that never comes back down. */
    @Test fun aHardLandingDoesNotKeepAPressSetOpen() = variants { wrist, pace ->
        for (id in listOf("machine_shoulder_press", "dumbbell_shoulder_press", "machine_shoulder_press_plate")) {
            val motion = Motion(wrist, pace)
            motion.still(1.5)
            repeat(7) { motion.press() }
            motion.stroke(1.0, .4, .5)
            motion.land(.5, 1.0)
            val stopped = motion.nowS
            motion.still(15.0)
            val done = run(id, null, 8, motion.samples)
            assertEquals(8, done.reps, id)
            assertTrue(done.endS!! - stopped in 1.0..4.5, "$id pace $pace: closed ${done.endS - stopped} s after the hand stopped")
            // Two reps still owed: the same landing keeps the set open as long as before.
            val owed = run(id, null, 10, motion.samples)
            assertTrue((owed.endS ?: 99.0) - stopped > 5.5, "$id pace $pace: closed ${owed.endS?.minus(stopped)} s into a rest before the target")
        }
    }

    /** Recorded straight-arm pulldowns and raises of 2026-10-24..12-19: five or more seconds into the rest one more rep came. */
    @Test fun restingAfterTheLastSwingAddsNoRep() {
        for (id in listOf("machine_lateral_raise", "one_arm_cable_lateral", "straight_arm_pulldown")) for (wrist in listOf(1, -1)) {
            fun set(rest: Double) = Motion(wrist, 1.0).apply {
                fun turn(degrees: Double, seconds: Double) = stroke(seconds, 0.0, Math.toRadians(degrees) * PI / 2 / seconds)
                still(1.5); repeat(10) { turn(80.0, 1.33); still(.8); turn(-80.0, 2.67) }; still(rest)
            }.samples
            // Two reps still owed, so the set waits 7 s.
            val before = if (id == "straight_arm_pulldown") "cycle-axis-return-family-v17" else "cycle-axis-return-family-v15"
            println("rest after last swing $id $wrist before=${run(id, before, 12, set(16.0)).reps}")
            assertEquals(10, run(id, null, 12, set(16.0)).reps, "$id wrist $wrist")
            assertEquals(10, run(id, null, 12, set(1.5)).reps, "$id wrist $wrist, before the rest")
        }
    }

    @Test fun theQuietAfterTheLastRaiseIsNotCountedLater() {
        val profile = ExerciseTrackingProfiles.resolve("dumbbell_lateral_raise")
        for (wrist in listOf(1, -1)) for (period in listOf(134, 100, 80)) {
            fun reps(p: ExerciseTrackingProfile): Int {
                val detector = ProfiledMotionRepDetector(p, wrist).apply { beginCounting() }
                var t = 1_000_000_000L
                var count = 0
                fun feed(x: Double, y: Double) {
                    if (detector.add(SensorSample(t, 0f, 0f, 9.80665f, x.toFloat() * wrist, y.toFloat(), 0f, 3)) != null) count++
                    t += 20_000_000L
                }
                repeat(50) { feed(0.0, 0.0) }
                repeat(10) { repeat(period) { feed(0.0, 2 * sin(2 * PI * it / period)) } }
                repeat(period * 3 / 10) { feed(0.0, 0.0) }
                repeat(20) { feed(5 * sin(PI * it / 20), 0.0) } // a twist while taking a new grip
                repeat(300) { feed(0.0, 0.0) }
                // Putting the dumbbells away. Five steady swings in a row would be read as the set going on (v32).
                repeat(4) { repeat(110) { feed(3 * sin(2 * PI * it / 110), 0.0) } }
                repeat(100) { feed(0.0, 0.0) }
                return count
            }
            println("late raise period=$period v26=${reps(profile.copy(id = "cycle-axis-return-family-v26"))} now=${reps(profile)}")
            assertEquals(10, reps(profile), "period $period")
        }
    }
}
