package dev.kyungmin.watchcoach.wear

import dev.kyungmin.watchcoach.core.WearSync
import org.junit.Assert.*
import org.junit.Test

class RestTelemetryTest {
    private val live = listOf(WearSync.PATH_LIVE)
    private val legacy = live + WearSync.PATH_STATE

    @Test fun aNewPhoneGetsImmediateEventsAndFiveSecondRefreshesAlongsideAnOldPhone() {
        val telemetry = RestTelemetry()
        telemetry.onHeartbeat("new", WearSync.heartbeat("phone", compactRest = true), 100L)
        telemetry.onHeartbeat("old", WearSync.heartbeat("phone"), 100L)
        assertEquals(live, telemetry.paths("new", 100L, immediate = true))
        assertEquals(legacy, telemetry.paths("old", 100L, immediate = true))
        for (time in listOf(1100L, 2100L, 3100L, 4100L)) {
            assertTrue(telemetry.paths("new", time, immediate = false).isEmpty())
            assertEquals(legacy, telemetry.paths("old", time, immediate = false))
        }
        assertEquals(live, telemetry.paths("new", 5100L, immediate = false))
        repeat(6) { assertEquals(live, telemetry.paths("new", 5101L + it, immediate = true)) }
        assertTrue(telemetry.paths("new", 6100L, immediate = false).isEmpty())
        assertEquals(live, telemetry.paths("new", 10106L, immediate = false))
    }

    @Test fun unknownDowngradedAndDisconnectedPhonesDefaultToLegacy() {
        val telemetry = RestTelemetry()
        assertEquals(legacy, telemetry.paths("unknown", 100L, immediate = false))
        for (node in listOf("downgraded", "disconnected", "expired"))
            telemetry.onHeartbeat(node, WearSync.heartbeat("phone", compactRest = true), 100L)
        telemetry.onHeartbeat("downgraded", WearSync.heartbeat("phone"), 200L)
        telemetry.forget("disconnected")
        assertEquals(legacy, telemetry.paths("downgraded", 201L, immediate = false))
        assertEquals(legacy, telemetry.paths("disconnected", 201L, immediate = false))
        assertEquals(legacy, telemetry.paths("expired", 12100L, immediate = false))
    }
}
