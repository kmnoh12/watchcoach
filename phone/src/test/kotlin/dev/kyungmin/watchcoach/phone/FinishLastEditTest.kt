package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Night review 2026-12-01 item 5: a refused final save must not drop the user's last edited number or its PR notice. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FinishLastEditTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun set(index: Int, reps: Int?, completed: Boolean) = PlannedSetSnapshot(0, "external_rotation", index, 10, 5.0, completed,
        performedReps = reps, repSource = reps?.let { SetRepSource.WATCH }, setId = "set-$index", attemptId = "attempt-$index")
    private val snapshot = WorkoutSnapshot(sessionId = "last-edit", routineId = "routine", exerciseIndex = 0, setIndex = 1,
        plannedSets = listOf(set(0, 12, true), set(1, null, false)),
        performedReps = mapOf("external_rotation" to 12), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
        paused = false, startedAtMs = 100_000_000, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null,
        captureStates = emptyMap())

    @Test fun editIsLaidOverAServiceCommitWithoutUndoingIt() {
        val stored = snapshot.copy(plannedSets = listOf(set(0, 12, true), set(1, 9, true)))   // the watch finished set 2
        val edited = snapshot.copy(plannedSets = listOf(set(0, 15, true).copy(repSource = SetRepSource.MANUAL), set(1, null, false)))
        val merged = reapplyUnsavedSetEdits(stored, snapshot, edited)
        assertEquals(15, merged.plannedSets[0].performedReps)
        assertEquals(SetRepSource.MANUAL, merged.plannedSets[0].repSource)
        assertEquals(9, merged.plannedSets[1].performedReps)
        assertTrue(merged.plannedSets[1].completed)
        assertEquals(24, merged.performedReps["external_rotation"])
        assertSame(stored, reapplyUnsavedSetEdits(stored, snapshot, snapshot))
    }

    /** Session-store commits fail while [failing] > 0, like a full disk; reads are untouched. */
    private class Flaky(val app: Context) {
        var failing = 0
        val context: Context = run {
            val real = app.getSharedPreferences("workout-session", Context.MODE_PRIVATE)
            val flaky = object : SharedPreferences by real {
                override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor by real.edit() {
                    private val inner = real.edit()
                    override fun putString(key: String?, value: String?) = apply { inner.putString(key, value) }
                    override fun putLong(key: String?, value: Long) = apply { inner.putLong(key, value) }
                    override fun putBoolean(key: String?, value: Boolean) = apply { inner.putBoolean(key, value) }
                    override fun remove(key: String?) = apply { inner.remove(key) }
                    override fun commit(): Boolean = if (failing > 0) { failing--; false } else inner.commit()
                }
            }
            object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                    if (name == "workout-session") flaky else super.getSharedPreferences(name, mode)
            }
        }
    }

    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }
    private fun method(owner: Any, name: String) = owner.javaClass.declaredMethods.first { it.name == name }.apply { isAccessible = true }

    /** Opens the workout, then edits set 1 from 12 to 15 reps on the row without saving it yet. */
    private fun activityWithUnsavedEdit(flaky: Flaky): org.robolectric.android.controller.ActivityController<MainActivity> {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        assertTrue(SessionStore(app).saveActive(snapshot))
        val store = SessionStore(flaky.context)
        field(activity, "sessionStore").set(activity, store)
        val active = method(activity, "restoreActiveWorkout").invoke(activity)!!
        field(activity, "activeWorkout").set(activity, active)
        method(activity, "beginWorkoutEdit").invoke(activity, active)
        @Suppress("UNCHECKED_CAST")
        val routine = field(active, "routine").get(active) as WorkoutRoutine
        routine.exercises[0].sets[0].apply { performedReps = 15; repSource = SetRepSource.MANUAL }
        return controller
    }

    private fun recordedReps() = FinishedWorkoutStore(app).evidenceForSessions(setOf(snapshot.sessionId)).single()
        .snapshot.plannedSets.first().performedReps

    @Test fun finishAfterARacedServiceCommitKeepsTheEdit() {
        val controller = activityWithUnsavedEdit(Flaky(app))
        try {
            val service = SessionStore(app)   // the watch commits just before the tap: the activity's store is stale
            assertTrue(service.saveActive(service.loadActive().getOrThrow()!!))
            method(controller.get(), "finishWorkout").invoke(controller.get())
            assertEquals(15, recordedReps())
            assertNull(SessionStore(app).loadActive().getOrThrow())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun finishWhenBothSavesAreRefusedStillRecordsTheEditAndItsRecord() {
        // An earlier session at the same weight topped out at 14, so only the edited 15 is a personal record.
        val earlier = snapshot.copy(sessionId = "earlier", startedAtMs = 1_000, plannedSets = listOf(set(0, 14, true)),
            performedReps = mapOf("external_rotation" to 14))
        FinishedWorkoutStore(app).finish(earlier, "운동", 30)
        val flaky = Flaky(app)
        val controller = activityWithUnsavedEdit(flaky)
        try {
            flaky.failing = 2
            method(controller.get(), "finishWorkout").invoke(controller.get())
            assertEquals(0, flaky.failing)
            // Before the fix the rollback put 12 back and that was recorded, with no record notice.
            assertEquals(15, recordedReps())
            assertNull(SessionStore(app).loadActive().getOrThrow())
            assertTrue((field(controller.get(), "lastWorkoutRecords").get(controller.get()) as List<*>).isNotEmpty())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun recordNoticeSurvivesARetryWhoseSessionIsAlreadyInTheHistory() {
        val earlier = snapshot.copy(sessionId = "earlier", startedAtMs = 1_000, plannedSets = listOf(set(0, 14, true)),
            performedReps = mapOf("external_rotation" to 14))
        FinishedWorkoutStore(app).finish(earlier, "운동", 30)
        // A first attempt that wrote the finished record and then failed leaves this session in the history.
        val edited = snapshot.copy(plannedSets = listOf(set(0, 15, true), set(1, null, false)), performedReps = mapOf("external_rotation" to 15))
        FinishedWorkoutStore(app).finish(edited, "운동", 30)
        val controller = activityWithUnsavedEdit(Flaky(app))
        try {
            method(controller.get(), "finishWorkout").invoke(controller.get())
            assertTrue((field(controller.get(), "lastWorkoutRecords").get(controller.get()) as List<*>).isNotEmpty())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun stopAndSaveWhenBothSavesAreRefusedRecordsTheEditFromTheJournal() {
        val flaky = Flaky(app)
        val controller = activityWithUnsavedEdit(flaky)
        try {
            flaky.failing = 2
            method(controller.get(), "endWorkout").invoke(controller.get(), true)
            assertEquals(15, recordedReps())
            assertNull(SessionStore(app).loadActive().getOrThrow())
            assertFalse(WorkoutTermination(app).pending())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun aWatchCountArrivingBetweenTheRecordAndTheCloseIsKept() {
        val controller = activityWithUnsavedEdit(Flaky(app))
        val count = WearSync.liveState(snapshot.sessionId, "external_rotation", "external_rotation", 1, 9, 10, 5.0, 0, "SET_COMPLETE",
            false, completionId = "late", setId = "set-1", attemptId = "attempt-1")
        var listener: Thread? = null
        val recorded = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            if (listener == null) listener = kotlin.concurrent.thread(isDaemon = true) {
                PhoneSessionController(SessionStore(app)) { _, _ -> }.receiveCompletion(count, System.currentTimeMillis())
            }.also { it.join(2_000) }   // the message is handled right here unless the close holds it back
        }
        val finished = app.getSharedPreferences("finished-workouts", Context.MODE_PRIVATE)
        finished.registerOnSharedPreferenceChangeListener(recorded)
        try {
            method(controller.get(), "finishWorkout").invoke(controller.get())
            requireNotNull(listener).join(5_000)
            assertEquals(9, FinishedWorkoutStore(app).evidenceForSessions(setOf(snapshot.sessionId)).single().snapshot.plannedSets[1].performedReps)
        } finally {
            finished.unregisterOnSharedPreferenceChangeListener(recorded)
            controller.pause().stop().destroy()
        }
    }

    @Test fun typingTheSameNumberAgainWinsOverAnAnalysisThatArrivesMeanwhile() {
        val typed = snapshot.copy(plannedSets = listOf(set(0, 12, true).copy(repSource = SetRepSource.MANUAL), set(1, null, false)))
        val analysed = WorkoutSessionReducer.confirmReps(snapshot, "external_rotation", 0, 13, "set-0", "attempt-0")
        assertEquals(13, analysed.plannedSets[0].performedReps)
        val kept = reapplyUnsavedSetEdits(analysed, snapshot, typed)
        assertEquals(12, kept.plannedSets[0].performedReps); assertEquals(SetRepSource.MANUAL, kept.plannedSets[0].repSource)
        assertEquals(12, kept.performedReps["external_rotation"])
    }
}
