package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WallClockProbeTest {
    @Test fun theMiddleOfTheRoundTripGivesTheDifference() {
        val request = WallClockProbe.request(5_000)
        val reply = requireNotNull(WallClockProbe.reply(request, phoneWallMs = 1_000_040))
        assertEquals(WallClockProbe.Sample(offsetMs = 800, roundTripMs = 80), WallClockProbe.sample(reply, 5_080, 1_000_880))
    }

    @Test fun anythingElseIsIgnored() {
        assertNull(WallClockProbe.reply("1|phone|12", 1))
        assertNull(WallClockProbe.sample("1|5000", 5_080, 1))
        assertNull(WallClockProbe.sample("1|6000|1", 5_080, 1))
    }
}
