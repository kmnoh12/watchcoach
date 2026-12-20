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

/** The phone's check mark must never turn a planned target into a performed count for a set the watch measures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CheckCompletionSourceTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private fun stored() = SessionStore(app).loadActive().getOrThrow()!!
    private fun seed(exerciseId: String, setType: String = "NORMAL"): WorkoutSnapshot {
        val snapshot = WorkoutSnapshot(sessionId = "check-session", routineId = "check-routine", exerciseIndex = 0, setIndex = 0,
            plannedSets = List(2) { PlannedSetSnapshot(0, exerciseId, it, 12, 20.0, false, setType = setType,
                setId = "set-$it", attemptId = "attempt-$it", identityRequired = true) },
            performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false,
            startedAtMs = 1, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())
        assertTrue(SessionStore(app).saveActive(snapshot))
        return snapshot
    }
    private fun watchCounts(snapshot: WorkoutSnapshot, reps: Int, attempt: String = "attempt-0") {
        val set = snapshot.plannedSets.first()
        WorkoutLiveCount(app).receive(WearSync.liveState(snapshot.sessionId, set.exerciseId, set.exerciseName, 0, reps, 12, 20.0, 110,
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

    @Test fun theCheckSavesTheWatchCountOfThatSetNotTheTarget() {
        watchCounts(seed("dumbbell_curl"), 8)
        tapCheck()
        val set = stored().plannedSets.first()
        assertTrue(set.completed)
        assertEquals(8, set.performedReps)
        assertEquals(SetRepSource.WATCH, set.repSource)
        assertEquals(12, set.targetReps)
        assertEquals(8, stored().performedReps["dumbbell_curl"])
        assertEquals(WorkoutPhase.RESTING, stored().phase)
        // A measured count stays open to the phone's own analysis, as after a watch completion.
        val confirmed = WorkoutSessionReducer.confirmReps(stored(), "dumbbell_curl", 0, 9, "set-0", "attempt-0")
        assertEquals(9, confirmed.plannedSets.first().performedReps)
        assertEquals(SetRepSource.PHONE_ANALYSIS, confirmed.plannedSets.first().repSource)
    }

    @Test fun completionUsesMeasuredCountWhileAnnouncementWaitsForHaptic() {
        val snapshot = seed("dumbbell_curl")
        val set = snapshot.plannedSets.first()
        val live = WorkoutLiveCount(app)
        live.receive(WearSync.liveState(snapshot.sessionId, set.exerciseId, set.exerciseName, 0, 7, 12, 20.0, 110,
            "WORKING", true, setId = set.setId, attemptId = set.attemptId, measuredReps = 8))
        assertEquals(7, live.count(snapshot, set))
        assertEquals(8, live.measuredCount(snapshot, set))
        tapCheck()
        assertEquals(8, stored().plannedSets.first().performedReps)
        assertEquals(SetRepSource.WATCH, stored().plannedSets.first().repSource)
    }

    @Test fun withoutAMeasurementTheCountStaysUnknownUntilOneArrives() {
        seed("dumbbell_curl")
        tapCheck()
        val set = stored().plannedSets.first()
        assertTrue(set.completed)
        assertNull(set.performedReps)
        assertNull(set.repSource)
        assertEquals(0, stored().performedReps["dumbbell_curl"] ?: 0)
        assertEquals(WorkoutPhase.RESTING, stored().phase)
        val restEnd = stored().restEndAtMs

        // The watch finishes the same attempt late: the count is filled in, the rest is not restarted.
        val late = SetCompletionEvent("check-session", "dumbbell_curl", 0, 8, 0, 0, setId = "set-0", attemptId = "attempt-0")
        assertTrue(SessionStore(app).completeWatchSet(late, 5_000, "receipt-1").getOrThrow() is SetCompletionResult.Duplicate)
        assertEquals(8, stored().plannedSets.first().performedReps)
        assertEquals(SetRepSource.WATCH, stored().plannedSets.first().repSource)
        assertEquals(8, stored().performedReps["dumbbell_curl"])
        assertEquals(restEnd, stored().restEndAtMs)
        // A known count is never replaced by another late completion.
        SessionStore(app).completeWatchSet(late.copy(reps = 5), 6_000, "receipt-2").getOrThrow()
        assertEquals(8, stored().plannedSets.first().performedReps)
    }

    @Test fun anUnknownCountIsNeitherARecordNorTheNextTarget() {
        seed("dumbbell_curl")
        tapCheck()
        val log = ProgressionPlanStore(app).logs(stored(), 20_000).single()
        assertFalse(log.sets.first().repsEntered)
        assertEquals(0, log.totalReps)
        assertTrue(PersonalRecords.detect(ExerciseHistory(), log).isEmpty())
        assertEquals(12, stored().plannedSets[1].targetReps)
    }

    @Test fun zeroOrAnotherAttemptsReadingIsNotAMeasurement() {
        val snapshot = seed("dumbbell_curl")
        watchCounts(snapshot, 0)
        tapCheck()
        assertNull(stored().plannedSets.first().performedReps)

        SessionStore(app).apply { loadActive(); clearActive() }
        val second = snapshot.copy(sessionId = "check-session-2")
        assertTrue(SessionStore(app).saveActive(second))
        watchCounts(second, 8, attempt = "older-attempt")
        tapCheck()
        assertNull(stored().plannedSets.first().performedReps)
    }

    @Test fun aCountTheUserAdjustedDuringTheSetStaysManual() {
        val snapshot = seed("dumbbell_curl")
        watchCounts(snapshot, 8)
        assertTrue(WorkoutLiveCount(app).adjust(stored(), stored().plannedSets.first(), 1))
        tapCheck()
        assertEquals(9, stored().plannedSets.first().performedReps)
        assertEquals(SetRepSource.MANUAL, stored().plannedSets.first().repSource)
    }

    @Test fun anExerciseTheWatchCannotCountKeepsItsManualCheck() {
        for (type in listOf("NORMAL", "WARMUP")) {
            SessionStore(app).apply { loadActive(); clearActive() }
            app.getSharedPreferences(SessionStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
            seed("leg_press", type)
            tapCheck()
            assertEquals(12, stored().plannedSets.first().performedReps)
            assertEquals(SetRepSource.MANUAL, stored().plannedSets.first().repSource)
        }
    }

    @Test fun aOneArmSetKeepsTheMeasuredArmThroughBothSides() {
        watchCounts(seed("concentration_curl"), 8)
        tapCheck()
        val first = stored().plannedSets.first()
        assertFalse(first.completed)
        assertEquals(8, first.unilateral!!.watchReps)
        assertEquals(SetRepSource.WATCH, first.unilateral!!.watchRepSource)
        assertEquals(UnilateralStage.OTHER_SIDE_WORKING, first.unilateral!!.stage)
        tapCheck()
        val done = stored().plannedSets.first()
        assertTrue(done.completed)
        assertEquals(8, done.performedReps)
        assertEquals(SetRepSource.WATCH, done.repSource)
        assertEquals(8, done.unilateral!!.otherReps)
    }

    @Test fun anUnmeasuredOneArmSetStaysUnknownUntilAnalysisCountsTheWatchArm() {
        seed("concentration_curl")
        tapCheck()
        assertEquals(SetRepSource.ESTIMATED, stored().plannedSets.first().unilateral!!.watchRepSource)
        tapCheck()
        val done = stored()
        assertTrue(done.plannedSets.first().completed)
        assertNull(done.plannedSets.first().performedReps)
        assertEquals(0, done.performedReps["concentration_curl"] ?: 0)
        val confirmed = WorkoutSessionReducer.confirmReps(done, "concentration_curl", 0, 7, "set-0", "attempt-0")
        assertEquals(7, confirmed.plannedSets.first().performedReps)
        assertEquals(SetRepSource.PHONE_ANALYSIS, confirmed.plannedSets.first().repSource)
        assertEquals(7, confirmed.plannedSets.first().unilateral!!.otherReps)
    }

    @Test fun aLateWatchCountReplacesTheOneArmPlaceholderWhileTheOtherArmWorks() {
        seed("concentration_curl")
        tapCheck()
        val late = SetCompletionEvent("check-session", "concentration_curl", 0, 8, 0, 0, setId = "set-0", attemptId = "attempt-0")
        SessionStore(app).completeWatchSet(late, 5_000, "receipt-1").getOrThrow()
        assertEquals(8, stored().plannedSets.first().unilateral!!.watchReps)
        assertEquals(UnilateralStage.OTHER_SIDE_WORKING, stored().plannedSets.first().unilateral!!.stage)
        tapCheck()
        assertEquals(8, stored().plannedSets.first().performedReps)
        assertEquals(SetRepSource.WATCH, stored().plannedSets.first().repSource)
    }
}
