package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A timed set finished on the wrist without a link ends when it was tapped, not when the message arrives. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LateManualFinishTest {
    private val app = RuntimeEnvironment.getApplication()
    private val store = SessionStore(app)

    private fun finish(ageMs: Long?): PlannedSetSnapshot {
        val sets = listOf(0, 1).map { PlannedSetSnapshot(0, "plank", it, 0, null, false, exerciseName = "plank", restSeconds = 60,
            setId = "set-$it", attemptId = "try-$it", identityRequired = true, exerciseKind = ExerciseKind.HOLD,
            targetDurationSeconds = 30, workingStartedAtMs = if (it == 0) 100_000 else 0) }
        assertTrue(store.saveActive(WorkoutSnapshot(sessionId = "plank", routineId = "r", routineName = "r", exerciseIndex = 0, setIndex = 0,
            plannedSets = sets, performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
            paused = false, startedAtMs = 100_000, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null,
            captureStates = emptyMap())))
        val command = WatchWorkoutControl("finish", WatchWorkoutAction.COMPLETE_MANUAL_SET, "plank", "set-0", "try-0")
        val payload = if (ageMs == null) command.encode() else WatchWorkoutControl.withAge(command.encode(), ageMs)
        assertEquals(WatchWorkoutControlStatus.APPLIED,
            WatchWorkoutController(app) { _, _ -> }.receive(payload, 430_000).getOrThrow().ack.status)
        return store.loadActive().getOrThrow()!!.plannedSets[0]
    }

    @Test fun theHoldTimeStopsAtTheTap() = assertEquals(30_000L, finish(300_000).completedDurationMs)

    @Test fun anOldWatchKeepsTodaysBehaviour() = assertEquals(330_000L, finish(null).completedDurationMs)

    @Test fun anAgeOlderThanTheSetNeverGoesBeforeItsStart() = assertEquals(0L, finish(900_000).completedDurationMs)
}
