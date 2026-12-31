package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A press counts once the handles are back at the chest, whichever way the first second of the set moved. */
class PressReturnCountPhaseTest {
    private val periodS = 2.4
    private val reps = 10

    /**
     * Hand travels 35 cm along the forearm and back, starting and ending at the chest.
     * [handwardX] is the watch X sign toward the hand; [sidewaysLead] adds a sideways settle before the first push.
     */
    private fun pressSet(handwardX: Int, sidewaysLead: Boolean): Pair<List<SensorSample>, Long> {
        val stepNs = 20_000_000L
        var t = 1_000_000_000L
        val out = ArrayList<SensorSample>()
        repeat(50) { out += SensorSample(t, 0f, 0f, 9.80665f, 0f, 0f, 0f, 3); t += stepNs }
        if (sidewaysLead) {
            for (i in 0 until 40) {
                val p = i / 40.0
                // A small settle; the old first-second sign rule counted this set at extension.
                val ay = 0.3 * sin(2 * PI * p)
                out += SensorSample(t, 0f, ay.toFloat(), 9.80665f, 0f, 0f, (0.3 * sin(2 * PI * p)).toFloat(), 3); t += stepNs
            }
        }
        val firstPushNs = t
        val w = 2 * PI / periodS
        val n = (reps * periodS / 0.02).toInt()
        for (i in 0 until n) {
            val s = i * 0.02
            val ax = handwardX * 0.35 / 2 * w * w * cos(w * s)
            val gx = 0.4 * sin(w * s)
            // The wrist rolls a little with each stroke, so gravity moves across the watch axes as the gyro says it does.
            val roll = 0.4 / w * (1 - cos(w * s))
            out += SensorSample(t, ax.toFloat(), (9.80665 * sin(roll)).toFloat(), (9.80665 * cos(roll)).toFloat(), gx.toFloat(), 0f, 0f, 3); t += stepNs
        }
        repeat(150) { out += SensorSample(t, 0f, 0f, 9.80665f, 0f, 0f, 0f, 3); t += stepNs }
        return out to firstPushNs
    }

    private fun assertCountsAtChest(handwardX: Int, sidewaysLead: Boolean) {
        val (samples, firstPushNs) = pressSet(handwardX, sidewaysLead)
        val profile = ExerciseTrackingProfiles.resolve("machine_chest_press_plate")
        assertEquals(MotionFamily.PRESS_RETURN, profile.family)
        val detector = ProfiledMotionRepDetector(profile, handwardX)
        detector.beginCounting()
        val events = samples.mapNotNull { detector.add(it) } + detector.finishAll()
        assertTrue(events.size in reps - 1..reps, "counted ${events.size}")
        events.forEach { e ->
            val cycles = (e.endTimestampNs - firstPushNs) / 1e9 / periodS
            val fromChest = abs(cycles - Math.round(cycles))
            assertTrue(fromChest <= 0.2, "rep ended ${"%.2f".format(cycles)} cycles in: not back at the chest")
            assertFalse(abs(cycles - Math.floor(cycles) - 0.5) < 0.2, "counted at full extension")
        }
    }

    @Test fun pushFirstStartCountsAtTheChestNotAtExtension() = assertCountsAtChest(handwardX = 1, sidewaysLead = false)

    @Test fun sidewaysSettleBeforeTheFirstPushStillCountsAtTheChest() = assertCountsAtChest(handwardX = 1, sidewaysLead = true)

    @Test fun watchWornTheOtherWayRoundUsesItsOwnHandwardAxis() = assertCountsAtChest(handwardX = -1, sidewaysLead = false)

    /**
     * Reaching for the handles pulls the hand back first, and the high-pass eats most of a first push that starts slowly.
     * Press v8 then paired the first return with the second push and counted the whole set at full extension.
     */
    @Test fun slowFirstPushAfterAPullBackStillCountsAtTheChest() {
        val stepNs = 20_000_000L
        for (side in listOf(1, -1)) {
            val samples = ArrayList<SensorSample>()
            var t = 1_000_000_000L
            fun feed(ax: Double) { samples += SensorSample(t, (side * ax).toFloat(), 0f, 9.80665f, 0f, 0f, 0f, 3); t += stepNs }
            repeat(50) { feed(0.0) }
            // Hand drawn back a few centimetres, then the slow first push, then even reps.
            for (i in 0 until 40) feed(-.5 * sin(2 * PI * i / 40))
            val turns = ArrayList<Long>()
            repeat(8) { rep ->
                val push = if (rep == 0) 110 else 60
                val wp = PI / (push * .02)
                for (i in 0 until push) feed(.35 / 2 * wp * wp * cos(PI * i / push))
                turns += t
                val wr = PI / 1.2
                for (i in 0 until 60) feed(-.35 / 2 * wr * wr * cos(PI * i / 60))
            }
            repeat(100) { feed(0.0) }
            val profile = ExerciseTrackingProfiles.resolve("machine_chest_press_plate")
            assertEquals("press-return-family-v10", profile.id)
            val detector = ProfiledMotionRepDetector(profile, side)
            detector.beginCounting()
            val ends = samples.mapNotNull { detector.add(it) }.map { it.endTimestampNs }
            assertEquals(8, ends.size, "side $side")
            ends.forEachIndexed { i, end -> assertTrue(end - turns[i] in 300_000_000L..1_500_000_000L, "rep ${i + 1} not on its return") }
        }
    }

    @Test fun forearmAxisFollowsWristSideAndDisplayRotation() {
        assertEquals(1, ForearmAxis.handwardX("LEFT", false))
        assertEquals(-1, ForearmAxis.handwardX("RIGHT", false))
        assertEquals(-1, ForearmAxis.handwardX("LEFT", true))
        assertEquals(1, ForearmAxis.handwardX(null, false))
        assertEquals(-1, ForearmAxis.decode("-1"))
        assertEquals(1, ForearmAxis.decode(null))
        assertEquals(1, ForearmAxis.decode("garbage"))
    }

    @Test fun replayFillsAnUncountedSetButNeverReplacesAWatchCount() {
        for (uncounted in listOf(null, 0)) assertTrue(PhoneRepAnalyzer.replayMayConfirm(uncounted, 10))
        assertTrue(PhoneRepAnalyzer.replayMayConfirm(10, 10))
        for ((watch, replay) in listOf(12 to 11, 12 to 9, 4 to 10, 1 to 12, 12 to 4)) {
            assertFalse(PhoneRepAnalyzer.replayMayConfirm(watch, replay), "$watch on the watch, $replay in the replay")
        }
    }
}
