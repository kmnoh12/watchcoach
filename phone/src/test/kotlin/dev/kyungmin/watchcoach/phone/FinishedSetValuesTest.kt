package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A rest tells the watch what is saved for the finished set, however it was counted. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FinishedSetValuesTest {
    @Test fun theRestCarriesTheSavedCountAndWeightOfASetTheWatchCounted() {
        val app = RuntimeEnvironment.getApplication()
        val sets = listOf(0, 1).map { PlannedSetSnapshot(0, "leg_press", it, 12, 30.0, it == 0, exerciseName = "leg_press",
            restSeconds = 60, performedReps = if (it == 0) 9 else null, repSource = if (it == 0) SetRepSource.WATCH else null,
            setId = "set-$it", attemptId = "try-$it", identityRequired = true) }
        val snapshot = WorkoutSnapshot(sessionId = "done", routineId = "routine", routineName = "r", exerciseIndex = 0, setIndex = 1,
            plannedSets = sets, performedReps = mapOf("leg_press" to 9), phase = WorkoutPhase.RESTING, restEndAtMs = 99_000,
            pausedRestRemainingMs = 0, paused = false, startedAtMs = 0, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = SetIdentity.completionKey("done", sets[0]), captureStates = emptyMap())
        assertTrue(SessionStore(app).saveActive(snapshot))
        val sent = WearSync.parse(PhoneCommandOutbox(app).enqueue(PhoneSessionController.command(snapshot, "REST")))
        assertEquals(9, WearSync.lastSetReps(sent))
        assertEquals("30.0", WearSync.lastSetWeight(sent))
    }
}
