package dev.kyungmin.watchcoach.wear

import dev.kyungmin.watchcoach.core.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardioStoreTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences("cardio", 0)
    private val id = UUID.randomUUID().toString()

    @Test fun aPausedMeasurementSurvivesARestart() {
        val paused = CardioSession(CardioSettings(CardioMachine.INCLINE), 70.0, 100, 1000, id).sample(true, 120).pause(61000)
        val restored = CardioSession.decode(paused.encode())
        assertEquals(paused, restored)
        assertEquals(60000L, restored.elapsed(100000))
        assertEquals(paused, paused.sample(true, 200))
        val done = restored.copy(runningSince = 100000).sample(true, 140).pause(160000)
        assertEquals(120000L, done.elapsed(300000))
        assertEquals(2, done.steps)
        assertEquals(130, done.average)
    }

    @Test fun paceSurvivesPauseAndIsSentOnlyToPhonesThatCanReadIt() {
        val settings = CardioSettings(CardioMachine.TREADMILL)
        val running = CardioSession(settings, 70.0, 100, 1_000, id, pace = CardioPace())
        val faster = running.accruePace(31_000).copy(paceValue = 100)
        val paused = faster.pause(61_000)
        val restored = CardioSession.decode(paused.encode())
        assertEquals(paused, restored)
        assertEquals(70.0, restored.record(100_000).averagePace, 0.001)

        val store = CardioStore(context)
        val result = CardioMeasurement("session", "set", id, restored.record(100_000), measuredMs = 42_000)
        store.onPhoneHeartbeat(WearSync.heartbeat("phone", cardioMeasured = true))
        val oldPhone = CardioMeasurement.decode(store.outgoingPayload(result.encode()))
        assertEquals(42_000L, oldPhone.measuredMs)
        assertNull(oldPhone.record.pace)
        store.onPhoneHeartbeat(WearSync.heartbeat("phone", cardioMeasured = true, cardioPace = true))
        assertEquals(result, CardioMeasurement.decode(store.outgoingPayload(result.encode())))
    }

    @Test fun aMeasurementWaitsForItsOwnAck() {
        val store = CardioStore(context)
        val sent = CardioMeasurement("session", "set", id, CardioRecord(id, 100, 60000, CardioSettings(CardioMachine.BIKE), null, 9, 120))
        store.queue(sent)
        store.acknowledgeMeasurement("other")
        assertEquals(sent.encode(), prefs.getString("measurement:$id", null))
        store.acknowledgeMeasurement(id)
        store.queue(sent)
        assertFalse(prefs.contains("measurement:$id"))
    }

    @Test fun aResultAnOlderVersionHadNotDeliveredStaysUntilTheAck() {
        val row = CardioRecord(id, 100, 60000, CardioSettings(CardioMachine.BIKE, watts = 120), null, 9, 120)
        prefs.edit().putString("queue:$id", row.encode()).commit()
        val store = CardioStore(context)
        store.retry()
        store.acknowledgeOld("other")
        assertEquals(row, store.oldResults().single())
        store.acknowledgeOld(id)
        assertTrue(store.oldResults().isEmpty())
    }

    @Test fun theCardioAnOlderVersionLeftOpenBecomesAResultOnce() {
        val row = CardioRecord(id, 1700000000000, 600000, CardioSettings(CardioMachine.INCLINE), 900, 80, null)
        // Written before a reboot: the running part since then is unknown, the saved part is not.
        prefs.edit().putString("active", JSONObject().put("record", row.encode()).put("since", 5000).put("kg", 70.0)
            .put("sum", 260).put("count", 2).put("editing", false).put("boot", 99).put("revision", 3).put("sequence", 1).toString()).commit()
        val store = CardioStore(context)
        store.retry(); store.retry()
        val saved = store.oldResults().single()
        assertEquals(listOf<Any?>(id, 600000L, 900, 130), listOf(saved.id, saved.elapsedMs, saved.steps, saved.averageBpm))
        assertFalse(prefs.contains("active"))
        assertTrue(store.closed(id))
    }

    @Test fun anUnreadableOldEntryDoesNotStopTheWatch() {
        prefs.edit().putString("active", "broken").commit()
        CardioStore(context).retry()
        assertEquals("broken", prefs.getString("active", null))
    }

    @Test fun outgoingMeasurementMatchesPhoneHeartbeatCapability() {
        val store = CardioStore(context)
        val packet = CardioMeasurement(
            "session", "set", id,
            CardioRecord(id, 100, 1_500_000L, CardioSettings(CardioMachine.STAIRS, level = 7), 310, 399, 130),
            measuredMs = 300_000L,
        )
        val stored = packet.encode()
        assertTrue(stored.startsWith("2|"))

        // Before any phone heartbeat or with an old phone heartbeat: downgrade cleanly to v1.
        assertEquals(packet.encodeV1(), store.outgoingPayload(stored))
        store.onPhoneHeartbeat(WearSync.heartbeat("phone", compactRest = true, compactSet = true))
        assertEquals(packet.encodeV1(), store.outgoingPayload(stored))

        // New phone heartbeat: send v2 with measuredMs.
        store.onPhoneHeartbeat(WearSync.heartbeat("phone", compactRest = true, compactSet = true, cardioMeasured = true))
        assertEquals(stored, store.outgoingPayload(stored))

        // Watch heartbeat does not overwrite phone capability; old phone heartbeat withdraws it.
        store.onPhoneHeartbeat(WearSync.heartbeat("watch"))
        assertEquals(stored, store.outgoingPayload(stored))
        store.onPhoneHeartbeat(WearSync.heartbeat("phone", compactRest = true))
        assertEquals(packet.encodeV1(), store.outgoingPayload(stored))
    }
}
