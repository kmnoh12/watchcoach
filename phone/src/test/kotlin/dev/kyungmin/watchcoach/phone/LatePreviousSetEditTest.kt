package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** An edit typed on the wrist during rest names the set it was typed for, so a later checked set cannot steal it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LatePreviousSetEditTest {
    private val app = RuntimeEnvironment.getApplication()

    private fun restingAfterA3AndA4(sessionId: String): SessionStore {
        val store = SessionStore(app)
        val sets = listOf(
            PlannedSetSnapshot(0, "press", 2, 10, 30.0, true, exerciseName = "press", restSeconds = 60,
                performedReps = 8, repSource = SetRepSource.WATCH, setId = "a3", attemptId = "try-a3", identityRequired = true),
            PlannedSetSnapshot(0, "press", 3, 10, 30.0, true, exerciseName = "press", restSeconds = 60,
                performedReps = 9, repSource = SetRepSource.MANUAL, setId = "a4", attemptId = "try-a4", identityRequired = true),
            PlannedSetSnapshot(1, "row", 0, 10, 40.0, false, exerciseName = "row", restSeconds = 60,
                setId = "b1", attemptId = "try-b1", identityRequired = true))
        val a4 = sets[1]
        val snapshot = WorkoutSnapshot(sessionId = sessionId, routineId = "r", routineName = "r", exerciseIndex = 0, setIndex = 3,
            plannedSets = sets, performedReps = mapOf("press" to 17), phase = WorkoutPhase.RESTING, restEndAtMs = 1_030_000,
            pausedRestRemainingMs = 0, paused = false, startedAtMs = 0, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = SetIdentity.completionKey(sessionId, a4), captureStates = emptyMap())
        assertTrue(store.saveActive(snapshot))
        return store
    }

    @Test fun aTypedRepCountFollowsItsNamedSetAfterAnotherSetWasChecked() {
        val store = restingAfterA3AndA4("late-edit")
        val command = WatchWorkoutControl("edit-named", WatchWorkoutAction.EDIT_SET, "late-edit", "b1", "try-b1",
            which = "PREVIOUS", reps = 12, seq = 1, editSetId = "a3", editAttemptId = "try-a3")
        val applied = store.applyWatchControl(command, 1_000_000).getOrThrow()
        assertEquals(WatchWorkoutControlStatus.APPLIED, applied.ack.status)
        val sets = applied.snapshot!!.plannedSets
        assertEquals(12, sets.single { it.setId == "a3" }.performedReps)
        assertEquals(9, sets.single { it.setId == "a4" }.performedReps)
        assertEquals(10, sets.single { it.setId == "b1" }.targetReps)
        assertEquals(21, applied.snapshot!!.performedReps["press"])
    }

    @Test fun anOlderWatchWithoutASetNameStillEditsTheLastFinishedSet() {
        val store = restingAfterA3AndA4("late-edit-old")
        val command = WatchWorkoutControl("edit-old", WatchWorkoutAction.EDIT_SET, "late-edit-old", "b1", "try-b1",
            which = "PREVIOUS", reps = 12, seq = 1)
        val applied = store.applyWatchControl(command, 1_000_000).getOrThrow()
        assertEquals(WatchWorkoutControlStatus.APPLIED, applied.ack.status)
        val sets = applied.snapshot!!.plannedSets
        assertEquals(8, sets.single { it.setId == "a3" }.performedReps)
        assertEquals(12, sets.single { it.setId == "a4" }.performedReps)
    }
}
