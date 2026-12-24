package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.SetCompletionEvent
import dev.kyungmin.watchcoach.core.SetRepSource
import dev.kyungmin.watchcoach.core.WorkoutPhase
import dev.kyungmin.watchcoach.core.WorkoutSessionReducer
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LastSetCompletionTimeTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val start = 1_000L
    private val minute = 60_000L

    private fun snapshot(id: String = "last-set-time", completedSets: Boolean = false) = WorkoutSnapshot(
        sessionId = id, routineId = "routine", exerciseIndex = 0, setIndex = 0,
        plannedSets = listOf(
            PlannedSetSnapshot(0, "bench_press", 0, 10, 40.0, completedSets, exerciseName = "벤치프레스",
                setId = "set-1", attemptId = "try-1", completedActiveMs = if (completedSets) 0 else -1L),
            PlannedSetSnapshot(0, "bench_press", 1, 10, 40.0, false, exerciseName = "벤치프레스",
                setId = "set-2", attemptId = "try-2"),
        ),
        performedReps = if (completedSets) mapOf("bench_press" to 10) else emptyMap(),
        phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false,
        startedAtMs = start, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
        lastCompletedSetKey = null, captureStates = emptyMap(),
    )

    private fun complete(base: WorkoutSnapshot, atMs: Long, setIndex: Int = 0): WorkoutSnapshot {
        val set = base.plannedSets[setIndex]
        val rest = 90_000L
        val result = WorkoutSessionReducer.completeSet(base, SetCompletionEvent(
            sessionId = base.sessionId, exerciseId = set.exerciseId, setIndex = setIndex, reps = 10,
            restEndAtMs = atMs + rest, sequence = setIndex + 1L, repSource = SetRepSource.MANUAL,
            setId = set.setId, attemptId = set.attemptId, completedAtMs = atMs,
        ))
        return (result as dev.kyungmin.watchcoach.core.SetCompletionResult.Applied).snapshot
    }

    private fun saved(id: String = "last-set-time") = FinishedWorkoutStore(app).evidenceForSessions(setOf(id)).single()

    @Test fun totalTimeEndsAtLastCompletedSetNotFinishPress() {
        val doneAt = start + 60 * minute
        val active = complete(snapshot(), doneAt)
        assertTrue(SessionStore(app).saveActive(active))
        assertTrue(WorkoutTermination(app).stop(saveCompleted = true, nowMs = doneAt + 15 * minute).isSuccess)
        assertEquals(60, saved().minutes)
    }

    @Test fun pausesBeforeCompletionAreLeftOutOnceAndAfterDoNotShortenIt() {
        val pausedBefore = snapshot().copy(totalPausedMs = 5 * minute)
        val doneAt = start + 15 * minute // 10 active minutes after a 5 minute pause
        val active = complete(pausedBefore, doneAt)
        val restingAfter = active.copy(paused = true, pausedSinceMs = doneAt + 5 * minute, phase = WorkoutPhase.PAUSED)
        assertTrue(SessionStore(app).saveActive(restingAfter))
        assertTrue(WorkoutTermination(app).stop(saveCompleted = true, nowMs = doneAt + 20 * minute).isSuccess)
        assertEquals(10, saved().minutes)
    }

    @Test fun laterRepsOrWeightCorrectionDoesNotMoveTheEnd() {
        val doneAt = start + 60 * minute
        val active = complete(snapshot(), doneAt)
        val corrected = active.copy(plannedSets = active.plannedSets.mapIndexed { index, set ->
            if (index == 0) set.copy(performedReps = 8, weightKg = 45.0) else set
        })
        assertTrue(SessionStore(app).saveActive(corrected))
        assertTrue(WorkoutTermination(app).stop(saveCompleted = true, nowMs = doneAt + 15 * minute).isSuccess)
        assertEquals(60, saved().minutes)
        assertEquals(8, saved().snapshot.plannedSets.first().performedReps)
        assertEquals(45.0, saved().snapshot.plannedSets.first().weightKg!!, 0.0)
    }

    @Test fun noCompletedSetKeepsFinishTimeBehaviour() {
        val base = snapshot()
        assertTrue(SessionStore(app).saveActive(base))
        // No completed set: the finish-time value is used unchanged (5 minutes here).
        assertEquals(5, dev.kyungmin.watchcoach.core.WorkoutElapsed.finishMinutes(base, 5 * minute))
    }

    @Test fun aSetDoneBeforeTheFinishButHeardOfLaterMovesTheEnd() {
        val doneAt = start + 60 * minute
        val active = complete(snapshot(), doneAt)
        assertTrue(SessionStore(app).saveActive(active))
        assertTrue(WorkoutTermination(app).stop(saveCompleted = true, nowMs = doneAt + 15 * minute).isSuccess)
        val lateSet = active.plannedSets[1]
        assertTrue(SessionStore(app).addToFinished(SetCompletionEvent(
            sessionId = active.sessionId, exerciseId = lateSet.exerciseId, setIndex = 1, reps = 10,
            restEndAtMs = 0, sequence = 2, repSource = SetRepSource.MANUAL, setId = lateSet.setId,
            attemptId = lateSet.attemptId, completedAtMs = doneAt + 2 * minute,
        ), doneAt + 2 * minute))
        assertEquals(62, saved().minutes)
    }
}
