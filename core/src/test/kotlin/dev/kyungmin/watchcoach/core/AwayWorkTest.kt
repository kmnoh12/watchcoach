package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AwayWorkTest {
    private fun set(exercise: Int, index: Int, done: Boolean = false) = PlannedSetSnapshot(exercise, "dumbbell_curl", index, 10, 12.5, done,
        exerciseName = "덤벨 컬", setId = java.util.UUID(exercise.toLong(), index.toLong()).toString(), attemptId = java.util.UUID.randomUUID().toString(),
        identityRequired = true, performedReps = if (done) 9 else null, exerciseMuscles = "이두")
    private fun workout(sets: List<PlannedSetSnapshot>) = WorkoutSnapshot(sessionId = "w", routineId = "r", exerciseIndex = 0, setIndex = 0, plannedSets = sets,
        performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = 5, pausedSinceMs = 0,
        totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())
    private fun plan(workout: WorkoutSnapshot, rev: Long = 3) = WatchPlan.of(workout, rev, UnilateralFirstSidePolicy.WATCH_SIDE_ONLY, false, setOf("dumbbell_curl"),
        workout.plannedSets.associate { it.setId to "a||b||${it.exerciseId}" })

    @Test fun aPlanArrivesAsItWasAndStaysSmall() {
        val sent = plan(workout((0 until 6).flatMap { e -> (0 until 5).map { set(e, it, done = e == 0) } }))
        assertEquals(sent, WatchPlan.decode(sent.encode()))
        assertTrue(sent.encode().length < 6_000, "${sent.encode().length} characters for 30 sets")
    }

    @Test fun onlyAChangedSetMakesANewPlan() {
        val base = workout(listOf(set(0, 0), set(0, 1)))
        val same = plan(base.copy(phase = WorkoutPhase.RESTING, restEndAtMs = 99, restRev = 4, setIndex = 1), rev = 9)
        assertEquals(plan(base).fingerprint, same.fingerprint)
        assertTrue(plan(base).fingerprint != plan(base.copy(plannedSets = listOf(set(0, 0)))).fingerprint)
    }

    @Test fun aDamagedPlanIsRefused() {
        assertFailsWith<Exception> { WatchPlan.decode(plan(workout(listOf(set(0, 0)))).encode().dropLast(6) + "AAAAAA") }
    }

    @Test fun aReportArrivesAsItWas() {
        val arm = UnilateralProgress(UnilateralStage.BOTH_COMPLETE, 8, SetRepSource.WATCH, 8, SetRepSource.MANUAL)
        val sent = AwayReport("w", 44, "s", "a", AwayPhase.RESTING, 900, 0, 3, null, 0, 7, listOf(
            AwayEntry.Done("i1", "s0", "a0", 500, "dumbbell_curl", 0, 8, SetRepSource.WATCH, arm, null, 41_000),
            AwayEntry.Done("i2", "s1", "a1", 600, "plank", 1, 0, SetRepSource.MANUAL, null, 45, null),
            AwayEntry.Edit("i3", "s1", "a1", 700, true, 9, 22.5)))
        assertEquals(sent, AwayReport.decode(sent.encode()))
        assertEquals(AwayAck("w", 44, false), AwayAck.decode(AwayAck("w", 44, false).encode()))
    }
}
