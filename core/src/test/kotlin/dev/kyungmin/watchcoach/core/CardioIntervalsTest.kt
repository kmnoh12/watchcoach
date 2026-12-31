package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.Test

class CardioIntervalsTest {
    @Test fun liveTreadmillKeepsInputUntilItLearnsThenUsesHalfKmh() {
        val settings = CardioSettings(CardioMachine.INCLINE, speedTenths = 48, gradeHalves = 30)
        val live = CardioIntervals.Live(settings)
        var phase = 0.0
        for (i in 0..3000) {
            val at = i * 40L
            val rate = if (at < 60_000L) 110 else 130
            phase += 2 * kotlin.math.PI * rate / 120 * 0.04
            live.sample(at, (4 * kotlin.math.sin(phase)).toFloat(), (2 * kotlin.math.cos(phase)).toFloat(), 9.8f)
            if (at < 60_000L) assertEquals(48, live.value)
        }
        assertEquals(65, live.value)
        live.gap()
        assertEquals(65, live.value)
        val edit = CardioIntervals.Live(settings.copy(speedTenths = 55))
        assertEquals(55, edit.value)
        assertEquals(30, settings.gradeHalves)
    }

    @Test fun liveTreadmillKeepsConfirmingASmallDropThroughAWobble() {
        val live = CardioIntervals.Live(CardioSettings(CardioMachine.INCLINE, speedTenths = 40, gradeHalves = 14))
        var phase = 0.0
        var droppedAt = -1L
        for (i in 0..3750) {
            val at = i * 40L
            val rate = when {
                at < 60_000L -> 105.0
                at < 100_000L -> 117.0
                at < 110_000L -> 110.0
                at < 115_000L -> 111.4
                else -> 110.0
            }
            phase += 2 * kotlin.math.PI * rate / 120 * 0.04
            live.sample(at, (4 * kotlin.math.sin(phase)).toFloat(), (2 * kotlin.math.cos(phase)).toFloat(), 9.8f)
            if (at == 100_000L) assertEquals(50, live.value)
            if (at > 100_000L && droppedAt < 0 && live.value == 45) droppedAt = at
        }
        assertTrue(droppedAt in 100_000L..120_000L, "dropped at $droppedAt")
    }

    @Test fun liveStairmillKeepsInputUntilCadenceIsSteady() {
        val live = CardioIntervals.Live(CardioSettings(CardioMachine.STAIRS, level = 6))
        var phase = 0.0
        for (i in 0..3000) {
            val at = i * 40L
            val rate = if (at < 60_000L) 30 else 45
            phase += 2 * kotlin.math.PI * rate / 120 * 0.04
            live.sample(at, (3 * kotlin.math.sin(phase)).toFloat(), (2 * kotlin.math.cos(phase)).toFloat(), 9.8f)
            if (at < 60_000L) assertEquals(6, live.value)
        }
        assertEquals(9, live.value)
        kotlin.test.assertTrue(requireNotNull(live.cadence) in 42..48)
    }

    /** Made-up wrist signal: (seconds, steps per minute, swing strength). It only checks the arithmetic, not real runs. */
    private fun trace(vararg parts: Triple<Int, Int, Double>): CardioIntervals.Trace {
        val lines = ArrayList<String>()
        var t = 0L
        var phase = 0.0
        for ((seconds, cadence, strength) in parts) repeat(seconds * 25) {
            phase += 2 * PI * cadence / 60.0 / 25
            val z = 9.81 + strength * 0.5 * sin(phase)
            lines += "a,$t,${strength * sin(phase / 2)},0,$z"
            t += 40
        }
        lines += "h,1000,101"
        return CardioIntervals.parse(lines.asSequence())
    }

    @Test fun stairMachineReadsSlowAndFastStepsAndKeepsTheLevelSeparate() {
        for (rate in listOf(24, 36, 54, 66, 72, 100, 130, 160)) {
            val segments = CardioIntervals.analyzeStairs(trace(Triple(90, rate, 2.5)), 7)
            assertTrue(segments.all { it.cadence != null && kotlin.math.abs(it.cadence - rate) <= 3 }, "$rate: $segments")
            assertEquals(7.0, segments.first().unverifiedLevelCandidate!!, 0.5)
        }
        val change = CardioIntervals.analyzeStairs(trace(Triple(90, 36, 2.5), Triple(90, 72, 2.5)), 5)
        assertEquals(5.0, change.first().unverifiedLevelCandidate!!)
        assertEquals(10.0, change.last().unverifiedLevelCandidate!!, 0.5)
        assertEquals(0L, change.first().startMs)
        assertEquals(179_960L, change.last().endMs)
        assertTrue(change.zipWithNext().all { (a, b) -> a.endMs == b.startMs })
    }

    @Test fun stairMachineDoesNotInventAnUnreadableStartOrFillAGap() {
        val segments = CardioIntervals.analyzeStairs(trace(Triple(60, 36, 0.0), Triple(90, 42, 2.5)), 7)
        assertEquals(null, segments.first().cadence)
        assertEquals(42, segments.last().cadence)
        assertTrue(segments.all { it.unverifiedLevelCandidate == null })
        assertTrue(CardioIntervals.analyzeStairs(trace(Triple(29, 36, 2.5)), 7).isEmpty())
    }

    @Test fun walkRunWalk() {
        val segments = CardioIntervals.analyze(trace(Triple(90, 110, 2.5), Triple(60, 165, 7.0), Triple(90, 110, 2.5)), 4.5)
        assertEquals(listOf(CardioIntervals.Gait.WALK, CardioIntervals.Gait.RUN, CardioIntervals.Gait.WALK), segments.map { it.gait })
        assertTrue(segments[1].startMs in 82_000..98_000 && segments[1].endMs in 142_000..158_000)
        assertTrue(segments[0].cadence in 105..115 && segments[1].cadence in 158..172)
        assertTrue(segments[0].speedKmh!! in 4.2..4.8)
        assertEquals(101, segments[0].averageBpm)
    }

    @Test fun fasterRunIsItsOwnInterval() {
        val segments = CardioIntervals.analyze(trace(Triple(80, 158, 6.0), Triple(80, 178, 7.0)))
        assertEquals(2, segments.size)
        assertTrue(segments[0].endMs in 70_000..92_000)
    }

    @Test fun aStrongerSwingSupportsASmallChangeInRunningCadence() {
        val segments = CardioIntervals.analyze(trace(Triple(80, 160, 18.0), Triple(80, 166, 23.0)), 9.0)
        assertEquals(2, segments.size)
        assertEquals(9.0, segments.first().speedKmh)
        assertTrue(segments.last().rawKmh!! > 10.0)
    }

    @Test fun aWalkingStartDoesNotCalibrateTheRun() {
        val segments = CardioIntervals.analyze(trace(Triple(80, 110, 2.5), Triple(80, 165, 22.0)), 4.5)
        assertEquals(4.5, segments.first().speedKmh)
        assertTrue(segments.last().rawKmh!! in 10.5..10.8)
    }

    @Test fun extremeSwingDoesNotSendRunningSpeedSoaring() {
        val segments = CardioIntervals.analyze(trace(Triple(80, 165, 10.0), Triple(80, 175, 1000.0)), 10.0)
        assertEquals(2, segments.size)
        assertTrue(segments.last().rawKmh!! in 14.0..14.5)
    }

    @Test fun machineValuesAreReadAndOtherLinesDoNotDisturbTheMotion() {
        val first = CardioSettings(CardioMachine.INCLINE)
        val second = first.adjust(true, -5)
        val parsed = CardioIntervals.parse(sequenceOf("c,0,${first.encode()}", "a,40,0,0,9.8", "g,40,1,2,3", "s,50", "c,60,broken", "c,90000,${second.encode()}"))
        assertEquals(listOf(0L to first, 90_000L to second), parsed.settings)
        assertEquals(1, parsed.times.size)
    }

    @Test fun theSteadyRateAfterTheStartIsHeldAgainstTheSetSpeed() {
        // The belt needs 20 s to reach 5.0; then 5.0, 3.0 and 4.5 km/h by the square of the step rate.
        val segments = CardioIntervals.analyze(trace(Triple(10, 80, 2.0), Triple(10, 98, 2.2), Triple(120, 115, 2.5), Triple(120, 89, 1.8), Triple(120, 109, 2.3)), 5.0)
        fun speedAt(second: Int) = segments.first { second * 1000L in it.startMs until it.endMs }.speedKmh!!
        assertEquals(5.0, speedAt(80), 0.2)
        assertEquals(3.0, speedAt(200), 0.2)
        assertEquals(4.5, speedAt(320), 0.2)
    }

    @Test fun halfAKilometreSlowerIsItsOwnInterval() {
        val segments = CardioIntervals.analyze(trace(Triple(100, 115, 2.5), Triple(100, 109, 2.4)), 5.0)
        assertEquals(2, segments.size)
        assertEquals(4.5, segments[1].speedKmh!!, 0.2)
    }

    @Test fun speedsComeInHalvesAndAnInclineWobbleIsNotANewSpeed() {
        // 5.0, a brief 5.4 while the incline changes, 3.0, and back at a slightly quicker step than before.
        val segments = CardioIntervals.analyze(trace(Triple(120, 117, 2.5), Triple(40, 122, 2.6), Triple(120, 90, 1.8), Triple(120, 120, 2.6)), 5.0)
        assertEquals(listOf(5.0, 3.0, 5.0), segments.map { it.speedKmh })
    }

    @Test fun stillAndTooShort() {
        assertEquals(listOf(CardioIntervals.Gait.STILL), CardioIntervals.analyze(trace(Triple(40, 100, 0.1))).map { it.gait })
        assertTrue(CardioIntervals.analyze(trace(Triple(3, 110, 2.5))).isEmpty())
    }
}
