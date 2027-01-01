package dev.kyungmin.watchcoach.phone

import android.app.AlarmManager
import android.app.Service
import android.content.Context
import android.media.AudioManager
import android.os.Looper
import android.os.Vibrator
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowVibrator
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RestCueTimingTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val vibrator get() = shadowOf(app.getSystemService(Vibrator::class.java))

    private fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun invokeApplySnapshot(activity: MainActivity, workout: Any, snapshot: WorkoutSnapshot) {
        val method = MainActivity::class.java.declaredMethods.single { it.name == "applySnapshotToWorkout" }
        method.isAccessible = true
        method.invoke(activity, workout, snapshot)
    }

    private fun invokeRestCue(activity: MainActivity, leftMs: Long) {
        val method = MainActivity::class.java.getDeclaredMethod("restCue", Long::class.javaPrimitiveType)
        method.isAccessible = true
        method.invoke(activity, leftMs)
    }

    private fun restSnapshot(
        sessionId: String,
        completedSetId: String,
        phase: WorkoutPhase,
        restEndAtMs: Long,
        paused: Boolean = false,
        pausedRestRemainingMs: Long = 0L,
    ): WorkoutSnapshot = WorkoutSnapshot(
        sessionId = sessionId,
        routineId = "routine-1",
        exerciseIndex = 0,
        setIndex = 1,
        plannedSets = listOf(
            PlannedSetSnapshot(
                0, "chest_press", 0, 10, 40.0, true,
                exerciseName = "체스트 프레스", performedReps = 10, repSource = SetRepSource.WATCH,
                setId = completedSetId, attemptId = "a1", restSeconds = 60, exerciseRestSeconds = 60,
            ),
            PlannedSetSnapshot(
                0, "chest_press", 1, 10, 40.0, false,
                exerciseName = "체스트 프레스",
                setId = "next-$completedSetId", attemptId = "a2", restSeconds = 60, exerciseRestSeconds = 60,
            ),
        ),
        performedReps = mapOf("chest_press" to 10),
        phase = phase,
        restEndAtMs = restEndAtMs,
        pausedRestRemainingMs = pausedRestRemainingMs,
        paused = paused,
        startedAtMs = System.currentTimeMillis() - 60_000L,
        pausedSinceMs = 0L,
        totalPausedMs = 0L,
        lastSequence = 1L,
        lastCompletedSetKey = "$sessionId:chest_press:0:$completedSetId:a1",
        captureStates = emptyMap(),
    )

    private fun setupActiveRestActivity(restEndAtMs: Long, completedSetId: String = "s1"): Pair<org.robolectric.android.controller.ActivityController<MainActivity>, Any> {
        val snapshot = restSnapshot("rest-cue-session", completedSetId, WorkoutPhase.RESTING, restEndAtMs)
        assertTrue(SessionStore(app).saveActive(snapshot))
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = controller.get()
        val workout = requireNotNull(field("activeWorkout").get(activity))
        return controller to workout
    }

    @Before fun clean() {
        ShadowVibrator.reset()
        SessionStore(app).clearActive("rest-cue-session")
        app.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_VIBRATE
    }

    @Test fun coldStartUsesTheCompletedSetsRestOverrideForTheRing() {
        val store = SessionStore(app)
        val end = System.currentTimeMillis() + 20_000L
        val snapshot = restSnapshot("rest-cue-session", "s1", WorkoutPhase.RESTING, end)
        val completed = snapshot.plannedSets.first().copy(restSeconds = 30, restOverrideSeconds = 30)
        assertTrue(store.saveActive(snapshot.copy(
            plannedSets = listOf(completed, snapshot.plannedSets.last()),
            lastCompletedSetKey = dev.kyungmin.watchcoach.core.SetIdentity.completionKey(snapshot.sessionId, completed),
        )))
        val restored = requireNotNull(ActiveWorkoutSnapshotMapper.restore(app, SessionStore(app), emptyList(), PhoneRestCueTracker()))
        assertEquals(end, restored.restEndAtMs)
        assertEquals(end - 30_000L, restored.restStartAtMs)
    }

    @Test fun extendingRestAfterThreeSecondCueFiresThreeAgainOnReturn() {
        val now = System.currentTimeMillis()
        val (controller, _) = setupActiveRestActivity(now + 10_000L)
        val activity = controller.get()
        try {
            ShadowVibrator.reset()
            invokeRestCue(activity, 2_900L) // 3 s cue fires
            assertEquals(60L, vibrator.milliseconds)

            // User taps +10s (remaining becomes ~12.9s), then counts back down to 3s.
            ShadowVibrator.reset()
            invokeRestCue(activity, 12_900L)
            assertEquals(0L, vibrator.milliseconds)

            invokeRestCue(activity, 2_900L)
            assertEquals("extending past 3s must allow the 3s cue to fire again", 60L, vibrator.milliseconds)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun servicePlaysOneFinalCueWithoutAnActivityWatchOrNotificationPermission() {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val store = SessionStore(app)
        val deadline = System.currentTimeMillis() + 60_000L
        assertTrue(store.saveActive(restSnapshot("rest-cue-session", "s1", WorkoutPhase.RESTING, deadline)))
        val controller = Robolectric.buildService(PhoneWorkoutService::class.java).create()
        try {
            val service = controller.get()
            assertEquals(Service.START_STICKY, service.onStartCommand(null, 0, 1))
            val alarms = shadowOf(service.getSystemService(AlarmManager::class.java))
            val alarm = alarms.scheduledAlarms.first { it.type == AlarmManager.ELAPSED_REALTIME_WAKEUP }
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            assertEquals(WorkoutPhase.RESTING, store.loadActive().getOrThrow()?.phase)
            assertNull(vibrator.pattern)
            // A duration control that reaches zero still runs through the service's expiry path.
            assertNotNull(store.adjustRestDuration("rest-cue-session", 0, System.currentTimeMillis(), toSeconds = 0))
            assertFalse(alarms.scheduledAlarms.contains(alarm))
            main.idleFor(Duration.ofMillis(250))
            assertEquals(WorkoutPhase.WORKING, store.loadActive().getOrThrow()?.phase)
            assertArrayEquals(longArrayOf(0L, 180L, 90L, 260L), vibrator.pattern)

            ShadowVibrator.reset()
            main.idleFor(Duration.ofSeconds(3))
            assertNull(vibrator.pattern)
        } finally {
            controller.destroy()
        }
    }

    @Test fun consecutiveWatchCompletedRestResetsTheCountdownWithoutAnActivityEndCue() {
        val now = System.currentTimeMillis()
        val (controller, workout) = setupActiveRestActivity(now + 5_000L, completedSetId = "s1")
        val activity = controller.get()
        try {
            invokeRestCue(activity, 2_900L)
            assertEquals(60L, vibrator.milliseconds)
            ShadowVibrator.reset()
            invokeRestCue(activity, 0L)
            assertEquals(0L, vibrator.milliseconds)

            // Next set completes on watch and enters a new rest via applySnapshotToWorkout (bypassing showRest).
            val secondRest = restSnapshot("rest-cue-session", "s2", WorkoutPhase.RESTING, now + 5_000L)
            invokeApplySnapshot(activity, workout, secondRest)
            invokeRestCue(activity, 2_900L)
            assertEquals(60L, vibrator.milliseconds)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun pauseResumeDoesNotRepeatTheSameCountdownCue() {
        val tracker = PhoneRestCueTracker()
        val end = 100_000L

        tracker.onRestState("s", "set4", WorkoutPhase.RESTING, false, end)
        assertEquals(3, tracker.tick(2_900L))
        tracker.onRestState("s", "set4", WorkoutPhase.PAUSED, true, 0L)
        tracker.onRestState("s", "set4", WorkoutPhase.RESTING, false, end + 5_000L)
        assertNull("resuming at same second 3 must not double-buzz", tracker.tick(2_900L))
        assertEquals(2, tracker.tick(1_900L))
    }

    @Test fun nextDelayAlignsToWholeSecondBoundaryAndMidRestWake() {
        val tracker = PhoneRestCueTracker()
        val end = 100_000L
        assertEquals(355L, tracker.nextDelayMs(nowMs = 96_650L, restEndAtMs = end))
        assertEquals(1_005L, tracker.nextDelayMs(nowMs = 97_000L, restEndAtMs = end))
        assertEquals(205L, tracker.nextDelayMs(nowMs = 96_650L, restEndAtMs = end, extraWakeAtMs = 96_850L))
        assertEquals(1_000L, tracker.nextDelayMs(nowMs = 96_650L, restEndAtMs = 0L))
    }

    @Test fun phoneAdvanceRestMarksExplicitSkipOnWearCommandButNotNaturalExpiry() {
        val app = RuntimeEnvironment.getApplication()
        val store = SessionStore(app)
        val now = 100_000L
        val sent = mutableListOf<Pair<String, String>>()
        val controller = PhoneSessionController(store) { path, payload -> sent += path to payload }
        val expired = mutableListOf<Long>()

        // Explicit skip marks SET payload with restSkipped=true.
        assertTrue(store.saveActive(restSnapshot("skip-wire-1", "s1", WorkoutPhase.RESTING, now + 200L)))
        assertNotNull(controller.advanceRest(now, skip = true, onRestExpired = { expired += it }).getOrThrow())
        assertTrue(expired.isEmpty())
        val skipFields = WearSync.parse(sent.last { it.first == WearSync.PATH_COMMAND }.second)
        assertEquals("SET", skipFields[1])
        assertTrue("explicit skip must flag SET command with restSkipped", WearSync.restSkipped(skipFields))

        // Natural expiry leaves restSkipped=false so watch keeps 0s fallback cue.
        sent.clear()
        assertTrue(store.saveActive(restSnapshot("skip-wire-2", "s1", WorkoutPhase.RESTING, now)))
        assertNotNull(controller.advanceRest(now, onRestExpired = { expired += it }).getOrThrow())
        assertNull(controller.advanceRest(now + 1, onRestExpired = { expired += it }).getOrThrow())
        assertEquals(listOf(now), expired)
        val naturalFields = WearSync.parse(sent.last { it.first == WearSync.PATH_COMMAND }.second)
        assertEquals("SET", naturalFields[1])
        assertFalse("natural rest expiry must not set restSkipped", WearSync.restSkipped(naturalFields))
    }
}
