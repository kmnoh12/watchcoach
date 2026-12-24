package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.DetectorCompatibility
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.WearSync
import dev.kyungmin.watchcoach.core.WorkoutPhase
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SetLiveTelemetryTest {
    private val app: android.app.Application get() = RuntimeEnvironment.getApplication()

    private fun workingSetSnapshot(): WorkoutSnapshot {
        val sets = listOf(PlannedSetSnapshot(0, "lat_pull_down", 0, 10, 60.0, false,
            exerciseName = "랫풀다운", restSeconds = 90, exerciseRestSeconds = 90,
            setId = "set-0", attemptId = "attempt-0", identityRequired = true))
        return WorkoutSnapshot(sessionId = "live-set-session", routineId = "live-routine", exerciseIndex = 0, setIndex = 0,
            plannedSets = sets, performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0,
            pausedRestRemainingMs = 0, paused = false, startedAtMs = 1, pausedSinceMs = 0, totalPausedMs = 0,
            lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())
    }

    @Test
    fun phoneAnnouncesASeparateSetCapabilityWithoutDisturbingExistingHeartbeatFields() {
        val payload = PhoneWearBridge(app).heartbeatPayload()
        val fields = WearSync.parse(payload)
        assertTrue(WearSync.supportsCompactRest(payload))
        assertTrue(WearSync.supportsCompactSet(payload))
        assertEquals("COMPACT_REST_V1", fields[3])
        assertEquals(DetectorCompatibility.announced.sorted().joinToString(","), fields[4])
        assertEquals(AppLanguage.effectiveTag(app), fields[5])
        assertEquals(WearSync.COMPACT_SET_V1, fields[6])

        val restOnly = WearSync.heartbeat("phone", compactRest = true, detectors = setOf("d"), languageTag = "de")
        assertTrue(WearSync.supportsCompactRest(restOnly))
        assertFalse(WearSync.supportsCompactSet(restOnly))
        assertEquals("de", WearSync.phoneLanguage(restOnly))
    }

    @Test
    fun everyWorkingSetValueStoredFromStateArrivesByLiveAndUpdatesThePhoneReaders() {
        val snapshot = workingSetSnapshot()
        assertTrue(SessionStore(app).saveActive(snapshot))

        val state = WearSync.state("live-set-session", "lat_pull_down", 0, 7, 132, true)
        val live = WearSync.liveState(
            sessionId = "live-set-session",
            exerciseId = "lat_pull_down",
            exerciseName = "랫풀다운",
            setIndex = 0,
            reps = 7,
            targetReps = 10,
            weightKg = 60.0,
            heartRate = 132,
            phase = "WORKING",
            recording = true,
            setId = "set-0",
            attemptId = "attempt-0",
        )
        val stateFields = WearSync.parse(state)
        val liveFields = WearSync.parse(live)
        assertEquals("state session", stateFields[1], liveFields[1])
        assertEquals("state exercise", stateFields[2], liveFields[2])
        assertEquals("state set index", stateFields[3], liveFields[4])
        assertEquals("state reps", stateFields[4], liveFields[5])
        assertEquals("state heart rate", stateFields[5], liveFields[8])
        assertEquals("state recording", stateFields[6], liveFields[10])

        shadowOf(app).clearBroadcastIntents()
        val listener = Robolectric.buildService(PhoneWearListenerService::class.java).get()
        PhoneWearListenerService::class.java.getDeclaredMethod("handlePayload", String::class.java, String::class.java)
            .apply { isAccessible = true }.invoke(listener, WearSync.PATH_LIVE, live)

        val intents = shadowOf(app).broadcastIntents
        val liveBroadcast = intents.lastOrNull { it.action == PhoneWearListenerService.ACTION_LIVE }
        assertNotNull("the phone UI reads a working set from ACTION_LIVE", liveBroadcast)
        assertEquals(live, liveBroadcast!!.getStringExtra("payload"))

        val livePrefs = app.getSharedPreferences("wear-live", Context.MODE_PRIVATE)
        assertEquals("the saved last state now comes from LIVE", live, livePrefs.getString("state", null))
        assertTrue(livePrefs.getLong("stateAt", 0L) > 0L)

        val saved = SessionStore(app).loadActive().getOrThrow()!!
        val set = saved.plannedSets.first()
        assertEquals(7, WorkoutLiveCount(app).count(saved, set))
        assertEquals(7, WorkoutLiveCount(app).measuredCount(saved, set))
    }
}
