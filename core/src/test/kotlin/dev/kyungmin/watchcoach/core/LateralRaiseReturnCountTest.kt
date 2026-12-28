package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A lateral raise starts with the arm down, so the cue and the count belong to the return. The cycle-axis detector used to
 * report the first lift and then the same rep's return, so 10 reps read 11 and the first cue fired as the arm went up.
 */
class LateralRaiseReturnCountTest {
    private val stepNs = 20_000_000L

    @Test fun everyRepIsReportedOnTheReturnAndTheFirstLiftIsSilent() {
        val liftPeaks = mutableListOf<Long>()
        val returnPeaks = mutableListOf<Long>()
        val events = replay("dumbbell_lateral_raise", reps = 6, liftPeaks, returnPeaks)
        assertEquals(6, events.size)
        events.forEach { event ->
            val nearest = (liftPeaks.map { it to "lift" } + returnPeaks.map { it to "return" }).minBy { abs(it.first - event.endTimestampNs) }
            assertEquals("return", nearest.second, "rep at ${event.endTimestampNs / 1_000_000} ms is closest to a ${nearest.second}")
        }
        assertTrue(events.first().endTimestampNs > liftPeaks.first() + 1_000_000_000L, "the first cue must come after the lift")
    }

    @Test fun afterAPauseRequireTheSameLiftAndReturnDirection() {
        val profile = ExerciseTrackingProfiles.resolve("dumbbell_lateral_raise")
        val old = DetectorCompatibility.forPhone(profile, emptySet())
        assertEquals("cycle-axis-return-family-v19", old.id)
        fun run(p: ExerciseTrackingProfile, sideways: Boolean): Int {
            val detector = ProfiledMotionRepDetector(p)
            detector.beginCounting()
            var t = 1_000_000_000L
            var count = 0
            fun feed(x: Float = 0f, y: Float = 0f) {
                if (detector.add(SensorSample(t, 0f, 0f, 9.80665f, x, y, 0f, 3)) != null) count++
                t += stepNs
            }
            fun raise(otherAxis: Boolean) {
                repeat(100) {
                    val speed = (2 * sin(2 * PI * it / 100)).toFloat()
                    if (otherAxis) feed(y = speed) else feed(x = speed)
                }
            }
            repeat(50) { feed() }
            repeat(6) { raise(false) }
            repeat(400) { feed() }
            repeat(3) { raise(sideways) }
            repeat(100) { feed() }
            return count + detector.finishAll().size
        }
        assertEquals(9, run(old, false))
        assertEquals(9, run(profile, false))
        assertEquals(6, run(profile, true))
        assertTrue(run(old, true) > 6)
    }

    /** Pausing and taking the dumbbells back in a turned grip moves the swing to other watch axes; v26-v30 then lost the rest. */
    @Test fun aTurnedGripAfterAPauseKeepsCounting() {
        val profile = ExerciseTrackingProfiles.resolve("dumbbell_lateral_raise")
        val v30 = DetectorCompatibility.forPhone(profile,
            DetectorCompatibility.announced - "split-raise-return" - "stable-dumbbell-lateral-axis" - "turned-grip-raise")
        assertEquals("cycle-axis-return-family-v30", v30.id)
        fun run(p: ExerciseTrackingProfile, turn: Double, after: Int, wrist: Int, pause: Int = 330): Int {
            val detector = ProfiledMotionRepDetector(p, wrist)
            detector.beginCounting()
            var t = 1_000_000_000L
            var count = 0
            fun feed(speed: Double, angle: Double) {
                val a = Math.toRadians(angle)
                if (detector.add(SensorSample(t, 0f, 0f, 9.80665f, (.4 * speed).toFloat() * wrist,
                        (speed * kotlin.math.cos(a)).toFloat(), (speed * sin(a)).toFloat(), 3)) != null) count++
                t += stepNs
            }
            repeat(50) { feed(0.0, 0.0) }
            repeat(6) { repeat(100) { feed(2 * sin(2 * PI * it / 100), 0.0) } }
            repeat(pause) { feed(0.0, turn) }
            repeat(after) { repeat(100) { feed(2 * sin(2 * PI * it / 100), turn) } }
            repeat(100) { feed(0.0, turn) }
            return count + detector.finishAll().size
        }
        for (wrist in listOf(1, -1)) for (turn in listOf(0.0, 45.0, 60.0, 90.0)) assertEquals(13, run(profile, turn, 7, wrist), "turned $turn")
        assertTrue(run(v30, 60.0, 7, 1) <= 7, "v30 lost the rest of the set")
        // Turned without resting: the new swing is first found late, which v30 took for the quiet after the set.
        println("turned at once: v30=${listOf(60.0, 90.0).map { run(v30, it, 7, 1, 50) }} now=${listOf(60.0, 90.0).map { run(profile, it, 7, 1, 50) }}")
        for (wrist in listOf(1, -1)) for (turn in listOf(60.0, 90.0)) assertTrue(run(profile, turn, 7, wrist, 50) >= 12, "turned $turn at once")
        // One or two swings of something else are still not reps.
        assertEquals(6, run(profile, 60.0, 1, 1))
    }

    @Test fun aHoldDuringTheReturnDoesNotCountTheRemainderAsAnotherRaise() {
        val profile = ExerciseTrackingProfiles.resolve("dumbbell_lateral_raise")
        val previous = DetectorCompatibility.forPhone(profile, DetectorCompatibility.announced - "split-raise-return")
        assertEquals("cycle-axis-return-family-v41", previous.id)

        fun returns(p: ExerciseTrackingProfile): List<Long> {
            val detector = ProfiledMotionRepDetector(p)
            detector.beginCounting()
            val peaks = mutableListOf<Long>()
            var t = 1_000_000_000L
            fun feed(rate: Float) {
                detector.add(SensorSample(t, 0f, 0f, 9.80665f, rate, 0f, 0f, 3))?.let {
                    peaks += it.endTimestampNs
                }
                t += stepNs
            }
            repeat(50) { feed(0f) }
            repeat(10) { rep ->
                repeat(100) { i ->
                    if (rep == 5 && i == 76) repeat(150) { feed(0f) }
                    feed((2 * sin(2 * PI * i / 100)).toFloat())
                }
            }
            repeat(100) { feed(0f) }
            peaks += detector.finishAll().map { it.endTimestampNs }
            return peaks
        }

        val old = returns(previous)
        assertEquals(11, old.size)
        assertEquals(old.filterIndexed { index, _ -> index != 6 }, returns(profile))
    }

    @Test fun seatedRowsAreReportedOnTheReturnSoThePullAloneDoesNotCount() {
        listOf("seated_row", "cable_seated_row", "seated_cable_row_close",
            "single_arm_machine_seated_row", "single_arm_cable_seated_row").forEach { id ->
            val pulls = mutableListOf<Long>()
            val returns = mutableListOf<Long>()
            val events = replay(id, reps = 6, pulls, returns)
            assertEquals(6, events.size, id)
            assertTrue(events.first().endTimestampNs > pulls.first() + 1_000_000_000L, "$id: the first cue must come after the pull")
        }
    }

    @Test fun otherCycleAxisExercisesStillReportTheirFirstPeak() {
        val none = mutableListOf<Long>()
        val events = replay("barbell_row", reps = 6, none, none)
        assertEquals(6, events.size)
    }

    private fun replay(exerciseId: String, reps: Int, liftPeaks: MutableList<Long>, returnPeaks: MutableList<Long>): List<ProfiledMotionRepEvent> {
        val detector = ProfiledMotionRepDetector(ExerciseTrackingProfiles.resolve(exerciseId))
        val events = mutableListOf<ProfiledMotionRepEvent>()
        var t = 1_000_000_000L
        fun feed(gyroX: Float, accelX: Float = 0f) {
            detector.add(SensorSample(t, accelX, 0f, 9.80665f, gyroX, 0f, 0f, 3))?.let(events::add)
            t += stepNs
        }
        repeat(50) { feed(0f) }
        detector.beginCounting()
        repeat(reps) {
            val liftStart = t
            for (i in 0 until 60) { val phase = i / 60.0; feed((1.6 * sin(PI * phase)).toFloat(), (1.5 * sin(2 * PI * phase)).toFloat()) }
            liftPeaks += liftStart + 30 * stepNs
            repeat(10) { feed(0f) }
            val returnStart = t
            for (i in 0 until 90) { val phase = i / 90.0; feed((-1.0 * sin(PI * phase)).toFloat(), (-1.0 * sin(2 * PI * phase)).toFloat()) }
            returnPeaks += returnStart + 45 * stepNs
            repeat(15) { feed(0f) }
        }
        repeat(100) { feed(0f) }
        events += detector.finishAll()
        return events
    }
}
