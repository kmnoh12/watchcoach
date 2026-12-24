package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The phone's app data was cleared, or it never had this workout: the watch's undelivered count gets an answer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UnknownSessionCompletionTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun completion(session: String, completionId: String = "done-1") =
        WearSync.liveState(session, "external_rotation", "외회전", 0, 8, 10, 5.0, 110, "SET_COMPLETE", false,
            completionId = completionId, setId = "set-old", attemptId = "try-old")

    private fun openWorkout(session: String) = WorkoutSnapshot(
        sessionId = session, routineId = "shoulders", exerciseIndex = 0, setIndex = 0,
        plannedSets = listOf(PlannedSetSnapshot(0, "external_rotation", 0, 10, 5.0, false)),
        performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
        paused = false, startedAtMs = 1, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
        lastCompletedSetKey = null, captureStates = emptyMap(),
    )

    @Test fun aCountForASessionThePhoneNoLongerHasIsAcknowledged() {
        val store = SessionStore(app)
        val sent = mutableListOf<Pair<String, String>>()
        val controller = PhoneSessionController(store) { path, payload -> sent += path to payload }
        assertNull(controller.receiveCompletion(completion("gone-session"), 5_000).getOrThrow())
        assertNull(store.loadActive().getOrThrow())
        val ack = sent.single()
        assertEquals(WearSync.PATH_SET_ACK, ack.first)
        assertEquals(listOf("1", "gone-session", "external_rotation", "0", "done-1", "set-old", "try-old"), WearSync.parse(ack.second))
    }

    @Test fun aCountForAnotherSessionLeavesTheOpenWorkoutUntouched() {
        val store = SessionStore(app)
        val open = openWorkout("open-session")
        assertTrue(store.saveActive(open))
        val sent = mutableListOf<Pair<String, String>>()
        val controller = PhoneSessionController(store) { path, payload -> sent += path to payload }
        assertNull(controller.receiveCompletion(completion("old-session"), 5_000).getOrThrow())
        assertEquals(open, store.loadActive().getOrThrow())
        val ack = sent.single()
        assertEquals(WearSync.PATH_SET_ACK, ack.first)
        val fields = WearSync.parse(ack.second)
        assertEquals("old-session", fields[1]); assertEquals("done-1", fields[4])
    }
}
