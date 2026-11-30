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

/** QA-O4: a failed final close must never leave the finish button doing nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FinishCloseRecoveryTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val snapshot = WorkoutSnapshot(sessionId = "finish-close", routineId = "routine", exerciseIndex = 1, setIndex = 0,
        plannedSets = listOf(PlannedSetSnapshot(0, "external_rotation", 0, 10, 5.0, true, performedReps = 12, repSource = SetRepSource.WATCH)),
        performedReps = mapOf("external_rotation" to 12), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
        paused = false, startedAtMs = 1000, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null,
        captureStates = emptyMap())

    /** Session-store commits fail [failures] times (or forever when negative), like a full disk. */
    private fun flakySessionContext(failures: Int): Context {
        var left = failures
        val real = app.getSharedPreferences("workout-session", Context.MODE_PRIVATE)
        val flaky = object : SharedPreferences by real {
            override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor by real.edit() {
                private val inner = real.edit()
                override fun putString(key: String?, value: String?) = apply { inner.putString(key, value) }
                override fun putLong(key: String?, value: Long) = apply { inner.putLong(key, value) }
                override fun putBoolean(key: String?, value: Boolean) = apply { inner.putBoolean(key, value) }
                override fun remove(key: String?) = apply { inner.remove(key) }
                override fun commit(): Boolean = if (left != 0) { left--; false } else inner.commit()
            }
        }
        return object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                if (name == "workout-session") flaky else super.getSharedPreferences(name, mode)
        }
    }

    private fun finishedRecordSaved() {
        assertTrue(SessionStore(app).saveActive(snapshot))
        FinishedWorkoutStore(app).finish(snapshot, "운동", 1)
    }

    @Test fun oneFailedCloseIsRetriedAndTheSessionCloses() {
        finishedRecordSaved()
        val context = flakySessionContext(failures = 1)
        assertTrue(closeFinishedSession(context, SessionStore(context), snapshot.sessionId))
        assertNull(SessionStore(app).loadActive().getOrThrow())
        assertTrue(SessionStore(app).isSessionClosed(snapshot.sessionId))
        assertFalse(WorkoutTermination(app).pending())
    }

    @Test fun persistentCloseFailureIsJournalledAndLaunchRecoveryFinishesFromSavedRecords() {
        finishedRecordSaved()
        val context = flakySessionContext(failures = -1)
        // Before the fix the finish button returned here silently and stayed on the workout screen.
        assertTrue(closeFinishedSession(context, SessionStore(context), snapshot.sessionId))
        assertTrue(WorkoutTermination(app).pending())
        assertNotNull(SessionStore(app).loadActive().getOrThrow())

        // Storage works again on the next launch; the journal closes the session without reviving it.
        assertTrue(WorkoutTermination(app).recover().isSuccess)
        assertNull(SessionStore(app).loadActive().getOrThrow())
        assertFalse(WorkoutTermination(app).pending())
        val saved = FinishedWorkoutStore(app).evidenceForSessions(setOf(snapshot.sessionId)).single()
        assertEquals(12, saved.snapshot.plannedSets.single().performedReps)
    }

    @Test fun sessionAlreadyClosedElsewhereCountsAsClosed() {
        finishedRecordSaved()
        assertTrue(SessionStore(app).clearActive(snapshot.sessionId))
        assertTrue(closeFinishedSession(app, SessionStore(app), snapshot.sessionId))
        assertFalse(WorkoutTermination(app).pending())
    }

    /** The service commits (watch completion, rest end) just before the tap reaches the activity. */
    private fun activityWithStaleRevision(): org.robolectric.android.controller.ActivityController<MainActivity> {
        val open = snapshot.copy(exerciseIndex = 0, setIndex = 1, plannedSets = snapshot.plannedSets +
            PlannedSetSnapshot(0, "external_rotation", 1, 10, 5.0, false))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val store = SessionStore(activity)
        assertTrue(store.saveActive(open))
        MainActivity::class.java.getDeclaredField("sessionStore").apply { isAccessible = true }.set(activity, store)
        val active = MainActivity::class.java.getDeclaredMethod("restoreActiveWorkout").apply { isAccessible = true }.invoke(activity)!!
        MainActivity::class.java.getDeclaredField("activeWorkout").apply { isAccessible = true }.set(activity, active)
        val service = SessionStore(app)
        assertTrue(service.saveActive(service.loadActive().getOrThrow()!!))
        assertFalse("the activity's store is now stale", store.saveActive(open))
        return controller
    }

    @Test fun finishButtonFinishesEvenWhenAServiceCommitRacedTheTap() {
        val controller = activityWithStaleRevision()
        try {
            // Before the fix the first save was refused and the finish button silently did nothing.
            MainActivity::class.java.getDeclaredMethod("finishWorkout").apply { isAccessible = true }.invoke(controller.get())
            assertNull(SessionStore(app).loadActive().getOrThrow())
            assertTrue(SessionStore(app).isSessionClosed(snapshot.sessionId))
            assertNull(MainActivity::class.java.getDeclaredField("activeWorkout").apply { isAccessible = true }.get(controller.get()))
            assertEquals(12, FinishedWorkoutStore(app).evidenceForSessions(setOf(snapshot.sessionId)).single()
                .snapshot.plannedSets.first().performedReps)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun stopAndSaveWorksEvenWhenAServiceCommitRacedTheTap() {
        val controller = activityWithStaleRevision()
        try {
            MainActivity::class.java.getDeclaredMethod("endWorkout", Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(controller.get(), true)
            assertNull(SessionStore(app).loadActive().getOrThrow())
            assertFalse(WorkoutTermination(app).pending())
            assertEquals(12, FinishedWorkoutStore(app).evidenceForSessions(setOf(snapshot.sessionId)).single()
                .snapshot.plannedSets.first().performedReps)
        } finally { controller.pause().stop().destroy() }
    }
}
