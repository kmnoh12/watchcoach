package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A workout goes on until every set is done: after the last position it comes back to what was passed over. */
class LeftoverExerciseTest {
    /** "a2" = two open sets, "a2+1" = the first one done, ":s" = grouped. */
    private fun plan(vararg exercises: String, at: Int = 0, set: Int = 0): WorkoutSnapshot {
        val sets = exercises.flatMapIndexed { index, text ->
            val (body, group) = text.split(':').let { it[0] to it.getOrNull(1) }
            val (count, done) = body.drop(1).split('+').let { it[0].toInt() to (it.getOrNull(1)?.toInt() ?: 0) }
            List(count) { PlannedSetSnapshot(index, body.take(1), it, 10, 20.0, it < done, superset = group,
                setId = "${body.take(1)}$it", attemptId = "try-${body.take(1)}$it", restSeconds = 75) }
        }
        return WorkoutSnapshot(sessionId = "s", routineId = "r", exerciseIndex = at, setIndex = set, plannedSets = sets,
            performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
            paused = false, startedAtMs = 1, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = null, captureStates = emptyMap())
    }

    /** Does every set the workout offers, resting in between; returns their ids and checks it then ends. */
    private fun finish(start: WorkoutSnapshot): List<String> {
        var at = start
        val order = mutableListOf<String>()
        while (true) {
            val next = WorkoutSessionReducer.nextPendingSet(at) ?: break
            order += next.setId
            val done = WorkoutSessionReducer.completeSet(at, SetCompletionEvent("s", next.exerciseId, next.setIndex, 10, 1_000, 0,
                setId = next.setId, attemptId = next.attemptId))
            at = requireNotNull(WorkoutSessionReducer.advanceAfterRest((done as SetCompletionResult.Applied).snapshot, 1_000))
        }
        assertEquals(at.plannedSets.maxOf { it.exerciseIndex } + 1, at.exerciseIndex)
        assertNull(at.plannedSets.firstOrNull { !it.completed })
        return order
    }

    @Test fun `an exercise skipped forward comes back after the last one with its own rest`() {
        val start = plan("a1+1", "b2", "c1", at = 2)
        val done = (WorkoutSessionReducer.completeSet(start, SetCompletionEvent("s", "c", 0, 10, 1_000, 0, setId = "c0",
            attemptId = "try-c0")) as SetCompletionResult.Applied).snapshot
        assertEquals("b0", WorkoutSessionReducer.nextPendingSet(done)?.setId)
        assertEquals(75, Supersets.restSeconds(done, done.plannedSets.last()))
        val next = WorkoutSessionReducer.advanceAfterRest(done, 1_000)!!
        assertEquals(1 to 0, next.exerciseIndex to next.setIndex)
        assertEquals(listOf("b0", "b1"), finish(next))
    }

    @Test fun `an exercise moved above the running one is still done`() {
        // Was a, b, c with b running; c was then dragged above b.
        assertEquals(listOf("b0", "c0"), finish(plan("a1+1", "c1", "b1", at = 2)))
    }

    @Test fun `several skipped exercises and sets come back in list order`() {
        assertEquals(listOf("d0", "a0", "a1", "c1"), finish(plan("a2", "b1+1", "c2+1", "d1", at = 3)))
    }

    @Test fun `a skipped superset comes back in its round order`() {
        assertEquals(listOf("c0", "b0", "a1", "b1"), finish(plan("a2+1:s", "b2:s", "c1", at = 2)))
        assertEquals(listOf("b0", "c0", "a0"), finish(plan("a1", "b1:s", "c1:s", at = 1)))
    }

    @Test fun `a passed over one-arm exercise returns with its watch side kept`() {
        val start = plan("a1", "b1+1", at = 1)
        val half = start.copy(plannedSets = start.plannedSets.map { if (it.setId == "a0")
            it.copy(unilateral = UnilateralProgress(UnilateralStage.AWAITING_OTHER_SIDE, 9, SetRepSource.WATCH)) else it })
        assertEquals(9, WorkoutSessionReducer.nextPendingSet(half)?.unilateral?.watchReps)
    }
}
