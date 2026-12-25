package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.WearSync
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A watch still counting a workout the phone ended gets the stop again when it speaks up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EndedWorkoutStopTest {
    private val app = RuntimeEnvironment.getApplication()
    private fun live(session: String) {
        val listener = Robolectric.buildService(PhoneWearListenerService::class.java).get()
        while (shadowOf(app).nextStartedService != null) Unit
        PhoneWearListenerService::class.java.getDeclaredMethod("handlePayload", String::class.java, String::class.java).apply { isAccessible = true }
            .invoke(listener, WearSync.PATH_LIVE, WearSync.liveState(session, "leg_press", "leg_press", 0, 3, 12, 30.0, 100, "WORKING", true))
    }
    private fun retries() = generateSequence { shadowOf(app).nextStartedService }
        .count { it.component?.className == PhoneWorkoutService::class.java.name && it.extras?.keySet()?.size == 1 }

    @Test fun theStopIsSentAgainToTheWatchStillInThatWorkout() {
        PhoneCommandOutbox(app).enqueue(WearSync.command("STOP", "ended", "", 0, 0))
        live("ended")
        assertEquals(1, retries())
    }

    @Test fun aWatchAlreadyInANewerWorkoutIsLeftAlone() {
        PhoneCommandOutbox(app).enqueue(WearSync.command("STOP", "ended", "", 0, 0))
        live("newer")
        assertEquals(0, retries())
    }

    @Test fun aClosedSessionStopsTheWatchEvenAfterOutboxMovedOn() {
        val store = SessionStore(app)
        val snap = dev.kyungmin.watchcoach.core.WorkoutSnapshot(
            sessionId = "ended-old", routineId = "r", exerciseIndex = 0, setIndex = 0,
            plannedSets = listOf(dev.kyungmin.watchcoach.core.PlannedSetSnapshot(0, "leg_press", 0, 10, 40.0, true,
                performedReps = 10, repSource = dev.kyungmin.watchcoach.core.SetRepSource.MANUAL, setId = "s0", attemptId = "a0")),
            performedReps = mapOf("leg_press" to 10), phase = dev.kyungmin.watchcoach.core.WorkoutPhase.WORKING,
            restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = 1_000, pausedSinceMs = 0,
            totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap(),
        )
        assertTrue(store.saveActive(snap))
        FinishedWorkoutStore(app).finish(snap, "운동", 1)
        assertTrue(store.clearActive("ended-old"))
        // Simulate the outbox moving on to a different session or being cleared.
        PhoneCommandOutbox(app).enqueue(WearSync.command("STOP", "later", "", 0, 0))
        val listener = Robolectric.buildService(PhoneWearListenerService::class.java).get()
        val handle = PhoneWearListenerService::class.java.getDeclaredMethod("handlePayload", String::class.java, String::class.java)
            .apply { isAccessible = true }
        // Reconnect from a watch still holding ended-old must enqueue COMPLETE for ended-old.
        handle.invoke(listener, WearSync.PATH_RECONNECT, WearSync.watchUiReady("ended-old"))
        val pendingAfterReconnect = WearSync.parse(PhoneCommandOutbox(app).pending()!!)
        assertEquals("COMPLETE", pendingAfterReconnect[1])
        assertEquals("ended-old", pendingAfterReconnect[2])

        // Away report after phone ended the workout also triggers COMPLETE for ended-old.
        PhoneCommandOutbox(app).enqueue(WearSync.command("STOP", "later-2", "", 0, 0))
        handle.invoke(listener, WearSync.PATH_AWAY, dev.kyungmin.watchcoach.core.AwayReport("ended-old", 5L).encode())
        val pendingAfterAway = WearSync.parse(PhoneCommandOutbox(app).pending()!!)
        assertEquals("COMPLETE", pendingAfterAway[1])
        assertEquals("ended-old", pendingAfterAway[2])
    }

    @Test fun aFinalStoppedLiveFromWatchDoesNotResendStop() {
        val store = SessionStore(app)
        val snap = dev.kyungmin.watchcoach.core.WorkoutSnapshot(
            sessionId = "done-now", routineId = "r", exerciseIndex = 0, setIndex = 0,
            plannedSets = listOf(dev.kyungmin.watchcoach.core.PlannedSetSnapshot(0, "leg_press", 0, 10, 40.0, false, setId = "s0", attemptId = "a0")),
            performedReps = emptyMap(), phase = dev.kyungmin.watchcoach.core.WorkoutPhase.WORKING,
            restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = 1_000, pausedSinceMs = 0,
            totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap(),
        )
        assertTrue(store.saveActive(snap))
        assertTrue(store.clearActive("done-now"))
        val listener = Robolectric.buildService(PhoneWearListenerService::class.java).get()
        PhoneWearListenerService::class.java.getDeclaredMethod("handlePayload", String::class.java, String::class.java)
            .apply { isAccessible = true }
            .invoke(listener, WearSync.PATH_LIVE, WearSync.liveState("done-now", "leg_press", "leg_press", 0, 0, 10, 40.0, 0, "STOPPED", false))
        assertNull(PhoneCommandOutbox(app).pending())
    }
}
