package dev.kyungmin.watchcoach.phone

import android.app.Notification
import android.app.NotificationManager
import android.os.Looper
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.WorkoutPhase
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ForgottenFinishTest {
    private val app = RuntimeEnvironment.getApplication()
    private val manager get() = app.getSystemService(NotificationManager::class.java)

    private fun snapshot(session: String = "forgotten", completed: Boolean = true) = WorkoutSnapshot(
        sessionId = session, routineId = "push", exerciseIndex = if (completed) 1 else 0, setIndex = 0,
        plannedSets = listOf(PlannedSetSnapshot(0, "bench_press", 0, 10, 60.0, completed)),
        performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
        paused = false, startedAtMs = System.currentTimeMillis() - 60_000L, pausedSinceMs = 0, totalPausedMs = 0,
        lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap(),
    )

    private fun startService(): PhoneWorkoutService {
        val controller = Robolectric.buildService(PhoneWorkoutService::class.java).create()
        val service = controller.get()
        service.onStartCommand(null, 0, 1)
        return service
    }

    @Test fun allSetsDoneRemindsOnceAfterTenMinutesAndLeavesTheWorkoutOpen() {
        val store = SessionStore(app)
        assertTrue(store.saveActive(snapshot()))
        val service = startService()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(9))
        assertNull(shadowOf(manager).getNotification(WorkoutIdleReminder.REMINDER_ID))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(65))
        val posted = shadowOf(manager).getNotification(WorkoutIdleReminder.REMINDER_ID)
        assertNotNull("one reminder after ten idle minutes", posted)
        assertEquals(AppLanguage.wrap(app).getString(R.string.notif_workout_idle_title),
            posted!!.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals(AppLanguage.wrap(app).getString(R.string.notif_workout_idle_text),
            posted.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        assertNotNull("the workout must not finish by itself", store.loadActive().getOrNull())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(3))
        assertTrue("nothing is left for the service to do", shadowOf(service).isStoppedBySelf)

        // Swiping the reminder away does not make the same idle period remind again.
        manager.cancel(WorkoutIdleReminder.REMINDER_ID)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(10))
        assertNull(shadowOf(manager).getNotification(WorkoutIdleReminder.REMINDER_ID))
    }

    @Test fun anOpenSetNeverReminds() {
        val store = SessionStore(app)
        assertTrue(store.saveActive(snapshot(completed = false)))
        startService()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(12))
        assertNull(shadowOf(manager).getNotification(WorkoutIdleReminder.REMINDER_ID))
    }

    @Test fun aWorkoutChangeCancelsTheReminderAndStartsANewIdlePeriod() {
        val store = SessionStore(app)
        assertTrue(store.saveActive(snapshot()))
        startService()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(10).plusSeconds(5))
        assertNotNull(shadowOf(manager).getNotification(WorkoutIdleReminder.REMINDER_ID))

        val current = store.loadActive().getOrThrow()!!
        val edited = current.copy(plannedSets = current.plannedSets.map { it.copy(weightKg = 62.0) })
        assertTrue(store.saveActive(edited))
        assertNull("a real edit cancels the reminder", shadowOf(manager).getNotification(WorkoutIdleReminder.REMINDER_ID))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(9))
        assertNull(shadowOf(manager).getNotification(WorkoutIdleReminder.REMINDER_ID))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(65))
        assertNotNull("a new idle period can remind once", shadowOf(manager).getNotification(WorkoutIdleReminder.REMINDER_ID))
    }

    @Test fun openingTheReminderTargetsTheWorkoutScreen() {
        val intent = WorkoutIdleReminder.openWorkoutIntent(app)
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertTrue(intent.getBooleanExtra(WorkoutIdleReminder.EXTRA_OPEN_ACTIVE_WORKOUT, false))
    }
}
