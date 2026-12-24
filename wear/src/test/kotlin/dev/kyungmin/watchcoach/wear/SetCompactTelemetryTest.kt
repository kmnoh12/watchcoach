package dev.kyungmin.watchcoach.wear

import dev.kyungmin.watchcoach.core.WearSync
import org.junit.Assert.assertEquals
import org.junit.Test

class SetCompactTelemetryTest {
    private val both = listOf(WearSync.PATH_LIVE, WearSync.PATH_STATE)
    private val liveOnly = listOf(WearSync.PATH_LIVE)

    @Test
    fun newPhoneGetsOnlyLiveForASetWalk() {
        val telemetry = RestTelemetry()
        val now = 10_000L
        telemetry.onHeartbeat("new", WearSync.heartbeat("phone", compactRest = true, compactSet = true), now)
        for (at in listOf(now, now + 100, now + 1_000, now + 4_999, now + 11_999)) {
            assertEquals("at $at", liveOnly, telemetry.setPaths("new", at))
        }
    }

    @Test
    fun oldCompactRestPhoneUnknownAndDisconnectedPhonesKeepBothMessages() {
        val telemetry = RestTelemetry()
        val now = 10_000L
        telemetry.onHeartbeat("legacy", WearSync.heartbeat("phone", compactRest = true), now)
        assertEquals(both, telemetry.setPaths("legacy", now))

        assertEquals(both, telemetry.setPaths("unknown", now))

        telemetry.onHeartbeat("gone", WearSync.heartbeat("phone", compactRest = true, compactSet = true), now)
        assertEquals(liveOnly, telemetry.setPaths("gone", now))
        telemetry.forget("gone")
        assertEquals(both, telemetry.setPaths("gone", now))
    }

    @Test
    fun setCapabilityExpiresAndCanBeWithdrawnByALaterHeartbeat() {
        val telemetry = RestTelemetry()
        val now = 10_000L
        telemetry.onHeartbeat("phone", WearSync.heartbeat("phone", compactRest = true, compactSet = true), now)
        assertEquals(liveOnly, telemetry.setPaths("phone", now + 11_999))
        assertEquals("expired peer keeps both messages", both, telemetry.setPaths("phone", now + 12_000))

        telemetry.onHeartbeat("phone", WearSync.heartbeat("phone", compactRest = true, compactSet = true), now + 20_000)
        assertEquals(liveOnly, telemetry.setPaths("phone", now + 20_001))
        telemetry.onHeartbeat("phone", WearSync.heartbeat("phone", compactRest = true), now + 20_002)
        assertEquals("old heartbeat drops the set capability", both, telemetry.setPaths("phone", now + 20_003))
        assertEquals("rest capability is still independent",
            listOf(WearSync.PATH_LIVE), telemetry.paths("phone", now + 20_004, immediate = true))
    }
}
