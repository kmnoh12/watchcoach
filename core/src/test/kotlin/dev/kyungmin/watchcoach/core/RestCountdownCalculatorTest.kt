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
