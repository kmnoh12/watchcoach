package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.ui.WorkoutActions
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The phone's check mark manually completes the set with the row's rep count, overriding any miscounted watch auto-count. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CheckCompletionSourceTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private fun stored() = SessionStore(app).loadActive().getOrThrow()!!
    private fun seed(exerciseId: String, setType: String = "NORMAL", targetReps: Int = 10): WorkoutSnapshot {
        val snapshot = WorkoutSnapshot(sessionId = "check-session", routineId = "check-routine", exerciseIndex = 0, setIndex = 0,
            plannedSets = List(2) { PlannedSetSnapshot(0, exerciseId, it, targetReps, 20.0, false, setType = setType,
                setId = "set-$it", attemptId = "attempt-$it", identityRequired = true) },
            performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false,
            startedAtMs = 1, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())
        assertTrue(SessionStore(app).saveActive(snapshot))
        return snapshot
    }
    private fun watchCounts(snapshot: WorkoutSnapshot, reps: Int, attempt: String = "attempt-0") {
        val set = snapshot.plannedSets.first()
        WorkoutLiveCount(app).receive(WearSync.liveState(snapshot.sessionId, set.exerciseId, set.exerciseName, 0, reps, set.targetReps, 20.0, 110,
            "WORKING", true, setId = set.setId, attemptId = attempt))
    }
    private fun tapCheck(setIndex: Int = 0) {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            val actions = MainActivity::class.java.getDeclaredField("workoutActions").apply { isAccessible = true }
                .get(controller.get()) as WorkoutActions
            actions.onToggleSet(0, setIndex)
        } finally { controller.destroy() }
    }

    @Test fun theCheckSavesTheRowCountManuallyEvenWhenWatchAutoCountDiffers() {
        watchCounts(seed("flat_bench", targetReps = 10), 11)
        tapCheck()
        val set = stored().plannedSets.first()
        assertTrue(set.completed)
        assertEquals(10, set.performedReps)
        assertEquals(SetRepSource.MANUAL, set.repSource)
        assertEquals(10, set.targetReps)
        assertEquals(10, stored().performedReps["flat_bench"])
        assertEquals(WorkoutPhase.RESTING, stored().phase)
        // Neither a late watch completion nor phone reanalysis may overwrite the user's manual check count.
        val late = SetCompletionEvent("check-session", "flat_bench", 0, 11, 0, 0, setId = "set-0", attemptId = "attempt-0")
        assertTrue(SessionStore(app).completeWatchSet(late, 5_000, "receipt-1").getOrThrow() is SetCompletionResult.Duplicate)
        assertEquals(10, stored().plannedSets.first().performedReps)
        val confirmed = WorkoutSessionReducer.confirmReps(stored(), "flat_bench", 0, 11, "set-0", "attempt-0")
        assertEquals(10, confirmed.plannedSets.first().performedReps)
        assertEquals(SetRepSource.MANUAL, confirmed.plannedSets.first().repSource)
    }

    @Test fun aCountTheUserCorrectedDuringTheSetIsKeptByTheCheck() {
        val snapshot = seed("flat_bench", targetReps = 12)
        watchCounts(snapshot, 8)
        assertTrue(WorkoutLiveCount(app).adjust(stored(), stored().plannedSets.first(), 1))
        tapCheck()
        assertEquals(9, stored().plannedSets.first().performedReps)
        assertEquals(SetRepSource.MANUAL, stored().plannedSets.first().repSource)
        assertEquals(9, stored().performedReps["flat_bench"])
    }

    @Test fun aCorrectionTakenBackOrMadeForAnEarlierAttemptLeavesTheRowCount() {
        val snapshot = seed("flat_bench", targetReps = 12)
        watchCounts(snapshot, 8)
        val counts = WorkoutLiveCount(app)
        assertTrue(counts.adjust(stored(), stored().plannedSets.first(), 1)); assertTrue(counts.adjust(stored(), stored().plannedSets.first(), -1))
        tapCheck()
        assertEquals(12, stored().plannedSets.first().performedReps)
        assertTrue(counts.adjust(stored(), stored().plannedSets[1].copy(attemptId = "older"), 3))
        PhoneSessionController(SessionStore(app)) { _, _ -> }.advanceRest(System.currentTimeMillis(), skip = true).getOrThrow()
        tapCheck(1)
        assertEquals(12, stored().plannedSets[1].performedReps)
    }

    @Test fun theCheckSavesTheRowCountWhenNoWatchMeasurementArrived() {
        seed("dumbbell_curl", targetReps = 12)
        tapCheck()
        val set = stored().plannedSets.first()
        assertTrue(set.completed)
        assertEquals(12, set.performedReps)
        assertEquals(SetRepSource.MANUAL, set.repSource)
        assertEquals(12, stored().performedReps["dumbbell_curl"])
        assertEquals(WorkoutPhase.RESTING, stored().phase)
    }

    @Test fun anExerciseTheWatchCannotCountKeepsItsManualCheck() {
        for (type in listOf("NORMAL", "WARMUP")) {
            SessionStore(app).apply { loadActive(); clearActive() }
            app.getSharedPreferences(SessionStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
            seed("leg_press", type, targetReps = 12)
            tapCheck()
            assertEquals(12, stored().plannedSets.first().performedReps)
            assertEquals(SetRepSource.MANUAL, stored().plannedSets.first().repSource)
        }
    }

    @Test fun aOneArmSetCheckedManuallyKeepsTheManualCountThroughBothSides() {
        watchCounts(seed("concentration_curl", targetReps = 10), 11)
        tapCheck()
        val first = stored().plannedSets.first()
        assertFalse(first.completed)
        assertEquals(10, first.unilateral!!.watchReps)
        assertEquals(SetRepSource.MANUAL, first.unilateral!!.watchRepSource)
        assertEquals(UnilateralStage.OTHER_SIDE_WORKING, first.unilateral!!.stage)
        tapCheck()
        val done = stored().plannedSets.first()
        assertTrue(done.completed)
        assertEquals(10, done.performedReps)
        assertEquals(SetRepSource.MANUAL, done.repSource)
        assertEquals(10, done.unilateral!!.otherReps)
    }
}
