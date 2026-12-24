package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A rest command overtaken by the phone ending that rest must not replace the newer set command in the outbox. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StaleRestOutboxTest {
    private val app: Context = RuntimeEnvironment.getApplication()

    @Test fun aStaleRestCommandDoesNotOverwriteTheNewerSetCommand() {
        val store = SessionStore(app)
        val sets = listOf(PlannedSetSnapshot(0, "press", 0, 10, 30.0, false, exerciseName = "press", restSeconds = 60,
            setId = "s1", attemptId = "a1", identityRequired = true))
        assertTrue(store.saveActive(WorkoutSnapshot(sessionId = "f7", routineId = "r", routineName = "r", exerciseIndex = 0, setIndex = 0,
            plannedSets = sets, performedReps = mapOf("press" to 0), phase = WorkoutPhase.RESTING, restEndAtMs = 1_030_000,
            pausedRestRemainingMs = 0, paused = false, startedAtMs = 0, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = "", captureStates = emptyMap())))
        val resting = store.loadActive().getOrThrow()!!
        val staleRest = PhoneSessionController.command(resting, "REST")
        val working = requireNotNull(store.advanceAfterRest(1_031_000, false, "f7").getOrThrow())
        assertTrue(working.restRev > resting.restRev)
        val setCommand = PhoneSessionController.command(working, "SET")
        val outbox = PhoneCommandOutbox(app)
        outbox.enqueue(setCommand)
        val pendingSet = outbox.pending()!!
        assertEquals("SET", WearSync.parse(pendingSet)[1])

        outbox.enqueue(staleRest)

        assertEquals(pendingSet, outbox.pending())
        assertEquals(working.restRev, WearSync.parse(outbox.pending()!!)[22].toLong())
    }

    /** The set command may be made before the save that raises the rest number; losing it would leave the watch not counting. */
    @Test fun aSetCommandWithAnOlderRestNumberIsStillSent() {
        val store = SessionStore(app)
        val sets = listOf(PlannedSetSnapshot(0, "press", 0, 10, 30.0, false, exerciseName = "press", restSeconds = 60,
            setId = "s1", attemptId = "a1", identityRequired = true))
        assertTrue(store.saveActive(WorkoutSnapshot(sessionId = "f7", routineId = "r", routineName = "r", exerciseIndex = 0, setIndex = 0,
            plannedSets = sets, performedReps = mapOf("press" to 0), phase = WorkoutPhase.RESTING, restEndAtMs = 1_030_000,
            pausedRestRemainingMs = 0, paused = false, startedAtMs = 0, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = "", captureStates = emptyMap())))
        val resting = store.loadActive().getOrThrow()!!
        val working = requireNotNull(store.advanceAfterRest(1_031_000, false, "f7").getOrThrow())
        assertTrue(working.restRev > resting.restRev)
        val outbox = PhoneCommandOutbox(app)

        outbox.enqueue(PhoneSessionController.command(working.copy(restRev = resting.restRev), "SET"))

        assertEquals("SET", WearSync.parse(outbox.pending()!!)[1])
    }
}
