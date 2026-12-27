package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A watch count that reaches the phone late is kept: after an empty finish, and after switching exercise. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LateRepsKeptTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun set(exercise: Int, id: String, name: String) = PlannedSetSnapshot(exercise, name, 0, 10, 30.0, false,
        exerciseName = name, restSeconds = 60, setId = id, attemptId = "try-$id", identityRequired = true)
    private fun workout(sessionId: String) = WorkoutSnapshot(sessionId = sessionId, routineId = "r", routineName = "r",
        exerciseIndex = 0, setIndex = 0, plannedSets = listOf(set(0, "a", "press"), set(1, "b", "row")),
        performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false,
        startedAtMs = System.currentTimeMillis() - 60_000, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
        lastCompletedSetKey = null, captureStates = emptyMap())
    private fun count(sessionId: String) = SetCompletionEvent(sessionId, "press", 0, 7, 0, 0, setId = "a", attemptId = "try-a")
    private fun recorded(sessionId: String) = FinishedWorkoutStore(app).evidenceForSessions(setOf(sessionId))

    @Test fun aWorkoutEndedBeforeItsFirstCountArrivesIsRecordedWhenTheCountDoes() {
        val store = SessionStore(app)
        val snapshot = workout("empty-finish")
        assertTrue(store.saveActive(snapshot))
        val countedAt = System.currentTimeMillis()
        FinishedWorkoutStore(app).finish(snapshot, "r", 1)
        assertTrue(store.clearActive(snapshot.sessionId))
        assertTrue(recorded(snapshot.sessionId).isEmpty())
        store.receiveWatchCompletion(count(snapshot.sessionId), System.currentTimeMillis(), "done-1", countedAt).getOrThrow()
        val set = recorded(snapshot.sessionId).single().snapshot.plannedSets.single { it.setId == "a" }
        assertTrue(set.completed)
        assertEquals(7, set.performedReps)
    }

    @Test fun aCountSentAsTheExerciseWasSwitchedJoinsTheSetThatWasLeft() {
        val store = SessionStore(app)
        val snapshot = workout("switched")
        assertTrue(store.saveActive(snapshot))
        val countedAt = System.currentTimeMillis()
        val switched = snapshot.copy(exerciseIndex = 1, plannedSets = snapshot.plannedSets.map {
            if (it.setId == "a") it.copy(attemptId = "again-a") else it
        })
        assertTrue(store.saveActive(switched))
        store.receiveWatchCompletion(count("switched"), System.currentTimeMillis(), "done-2", countedAt).getOrThrow()
        val now = store.loadActive().getOrThrow()!!
        assertEquals(7, now.plannedSets.single { it.setId == "a" }.performedReps)
        assertFalse(now.plannedSets.single { it.setId == "b" }.completed)
        assertEquals(1, now.exerciseIndex)
    }

    @Test fun aCountMadeLongAfterTheSwitchIsNotAdded() {
        val store = SessionStore(app)
        val snapshot = workout("later")
        assertTrue(store.saveActive(snapshot))
        assertTrue(store.saveActive(snapshot.copy(exerciseIndex = 1, plannedSets = snapshot.plannedSets.map {
            if (it.setId == "a") it.copy(attemptId = "again-a") else it
        })))
        store.receiveWatchCompletion(count("later"), System.currentTimeMillis(), "done-3", System.currentTimeMillis() + 60_000).getOrThrow()
        assertFalse(store.loadActive().getOrThrow()!!.plannedSets.single { it.setId == "a" }.completed)
    }
}
