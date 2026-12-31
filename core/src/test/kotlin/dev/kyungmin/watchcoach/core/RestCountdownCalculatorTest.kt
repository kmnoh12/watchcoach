package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals

class RestCountdownCalculatorTest {
    @Test
    fun `sixty second rest renders fifty nine over sixty after first tick`() {
        val countdown = RestCountdownCalculator.calculate(
            nowMs = 1_001L,
            endAtMs = 60_000L,
            totalSeconds = 60,
        )

        assertEquals(59, countdown.remainingSeconds)
        assertEquals(60, countdown.totalSeconds)
        assertEquals(58_999f / 60_000f, countdown.remainingFraction)
    }

    @Test
    fun `a rest extended past its configured length shows the real time and a full ring`() {
        assertEquals(RestCountdown(18, 10, 1f),
            RestCountdownCalculator.calculate(nowMs = 2_000L, endAtMs = 20_000L, totalSeconds = 10))
        assertEquals(RestCountdown(5, 10, .5f),
            RestCountdownCalculator.calculate(nowMs = 15_000L, endAtMs = 20_000L, totalSeconds = 10))
    }

    @Test
    fun `time added past the plan becomes the new full ring and lasts only for that rest`() {
        val base = RestRingBase()
        assertEquals(90_000L, base.totalMs("first", 90_000L, 90_000L))
        assertEquals(99_000L, base.totalMs("first", 90_000L, 99_000L)) // 1:29 + 10
        assertEquals(110_000L, base.totalMs("first", 90_000L, 110_000L)) // 1:30 + 20
        assertEquals(110_000L, base.totalMs("first", 90_000L, 60_000L)) // and it keeps draining from there
        assertEquals(110_000L, base.totalMs("first", 90_000L, 70_000L)) // an addition that stays below it changes nothing
        assertEquals(90_000L, base.totalMs("second", 90_000L, 90_000L))
        base.totalMs("second", 90_000L, 120_000L); base.totalMs(null, 90_000L, 0L)
        assertEquals(90_000L, base.totalMs("second", 90_000L, 90_000L)) // the same set done again after an undo
    }

    @Test
    fun `expired and invalid rests are clamped`() {
        assertEquals(
            RestCountdown(0, 60, 0f),
            RestCountdownCalculator.calculate(nowMs = 61_000L, endAtMs = 60_000L, totalSeconds = 60),
        )
        assertEquals(
            RestCountdown(0, 0, 0f),
            RestCountdownCalculator.calculate(nowMs = 0L, endAtMs = 60_000L, totalSeconds = 0),
        )
    }
}
