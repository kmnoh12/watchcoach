package dev.kyungmin.watchcoach.phone

import android.content.Intent
import android.os.Bundle
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A workout with no set left is over: it keeps its length, is never left running and is never thrown away. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FinishedSessionTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val hour = 3_600_000L
    private val now = System.currentTimeMillis()

    /** Last set checked three hours ago after a one-hour workout; its rest has long run out. */
    private fun lastRest() = WorkoutSnapshot(sessionId = "all-done", routineId = "routine", exerciseIndex = 0, setIndex = 0,
        plannedSets = listOf(PlannedSetSnapshot(0, "external_rotation", 0, 10, 5.0, true, performedReps = 10,
            repSource = SetRepSource.MANUAL, setId = "set-0", attemptId = "attempt-0")),
        performedReps = mapOf("external_rotation" to 10), phase = WorkoutPhase.RESTING, restEndAtMs = now - 3 * hour,
        pausedRestRemainingMs = 0, paused = false, startedAtMs = now - 4 * hour, pausedSinceMs = 0, totalPausedMs = 0,
        lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())

    private fun saveDone(advanced: Boolean) {
        val store = SessionStore(app)
        assertTrue(store.saveActive(lastRest()))
        if (advanced) assertNotNull(store.advanceAfterRest(now).getOrThrow())
    }

    private fun record() = FinishedWorkoutStore(app).evidenceForSessions(setOf("all-done")).singleOrNull()

    @Test fun openingTheAppLateKeepsTheWorkoutLength() {
        saveDone(advanced = true)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            assertNull(SessionStore(app).loadActive().getOrThrow())
            assertEquals(60, record()!!.minutes)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun aRestoredHomeTabDoesNotLeaveItRunning() {
        saveDone(advanced = true)
        val state = Bundle().apply { putString("visibleRootTab", "HOME") }
        val controller = Robolectric.buildActivity(MainActivity::class.java).create(state).start().resume()
        try {
            assertNull(SessionStore(app).loadActive().getOrThrow())
            assertEquals(60, record()!!.minutes)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun swipingTheAppAwaySavesIt() {
        for (advanced in listOf(false, true)) {
            saveDone(advanced)
            val service = Robolectric.buildService(PhoneWorkoutService::class.java).create()
            service.get().onTaskRemoved(Intent())
            assertNull(SessionStore(app).loadActive().getOrThrow())
            assertEquals(60, record()!!.minutes)
            service.destroy()
            app.getSharedPreferences("workout-session", 0).edit().clear().commit()
            app.getSharedPreferences("finished-workouts", 0).edit().clear().commit()
        }
    }

    @Test fun aUserStopBeforeTheNextLaunchSavesIt() {
        saveDone(advanced = false)
        val stoppedAt = System.currentTimeMillis() + 1_000 // Later than the check the app start just made.
        WorkoutLaunchRecovery(app, updatedAtMs = { null }, exits = {
            listOf(WorkoutProcessExit(android.app.ApplicationExitInfo.REASON_USER_REQUESTED, stoppedAt, app.packageName))
        }).recover(stoppedAt + 1).getOrThrow()
        assertNull(SessionStore(app).loadActive().getOrThrow())
        assertEquals(60, record()!!.minutes)
    }

    @Test fun skippingTheLastRestEndsItThere() {
        val store = SessionStore(app)
        assertTrue(store.saveActive(lastRest().copy(restEndAtMs = now + hour, startedAtMs = now - hour)))
        assertNotNull(store.advanceAfterRest(now, skip = true).getOrThrow())
        WorkoutTermination(app).stop(nowMs = now + 3 * hour).getOrThrow()
        assertEquals(60, record()!!.minutes)
    }

    @Test fun aSetAddedAfterwardsCountsTimeAgain() {
        saveDone(advanced = true)
        val store = SessionStore(app)
        val done = store.loadActive().getOrThrow()!!
        assertTrue(store.saveActive(done.copy(exerciseIndex = 0, plannedSets = done.plannedSets +
            PlannedSetSnapshot(0, "external_rotation", 1, 10, 5.0, false, setId = "set-1", attemptId = "attempt-1"))))
        WorkoutTermination(app).stop(nowMs = now).getOrThrow()
        assertEquals(240, record()!!.minutes)
    }
}
