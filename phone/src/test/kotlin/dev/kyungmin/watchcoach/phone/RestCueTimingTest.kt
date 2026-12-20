package dev.kyungmin.watchcoach.phone

import android.content.Context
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

    @Test fun naturalExpiryCommittedByServiceBeforeActivityTickerStillFiresZeroCueOnce() {
        val now = System.currentTimeMillis()
        val (controller, workout) = setupActiveRestActivity(now + 20L)
        val activity = controller.get()
        try {
            invokeRestCue(activity, 950L) // 1 s cue already fired
            ShadowVibrator.reset()

            // PhoneWorkoutService.advanceRest beats MainActivity.ticker and commits WORKING / restEndAtMs=0.
            val expired = restSnapshot("rest-cue-session", "s1", WorkoutPhase.WORKING, 0L)
            invokeApplySnapshot(activity, workout, expired)

            assertArrayEquals(
                "0s end cue must not be dropped when PhoneWorkoutService advances rest first",
                longArrayOf(0L, 180L, 90L, 260L),
                vibrator.pattern,
            )

            // Idempotent: a second refresh of the same WORKING snapshot must not double-buzz.
            ShadowVibrator.reset()
            invokeApplySnapshot(activity, workout, expired)
            assertNull(vibrator.pattern)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun consecutiveWatchCompletedRestResetsCueStateForNextZeroCue() {
        val now = System.currentTimeMillis()
        val (controller, workout) = setupActiveRestActivity(now + 5_000L, completedSetId = "s1")
        val activity = controller.get()
        try {
            // First rest ends at 0.
            invokeRestCue(activity, 0L)
            assertArrayEquals(longArrayOf(0L, 180L, 90L, 260L), vibrator.pattern)

            // Next set completes on watch and enters a new rest via applySnapshotToWorkout (bypassing showRest).
            val secondRest = restSnapshot("rest-cue-session", "s2", WorkoutPhase.RESTING, now + 5_000L)
            invokeApplySnapshot(activity, workout, secondRest)
            ShadowVibrator.reset()

            // Even if immediately shortened to 0, the new rest must still fire its 0s cue.
            invokeRestCue(activity, 0L)
            assertArrayEquals(
                "new rest entered via snapshot must reset lastRestCueSecond",
                longArrayOf(0L, 180L, 90L, 260L),
                vibrator.pattern,
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun skipAndStaleReturnNeverFireZeroCueAndPauseResumeDoesNotDoubleBuzz() {
        val tracker = PhoneRestCueTracker()
        val end = 100_000L

        // 1) Explicit skip even 50ms before deadline must not fire 0.
        assertNull(tracker.onRestState("s", "set1", WorkoutPhase.RESTING, false, end, end - 3_000L))
        assertEquals(1, tracker.tick(900L, true))
        tracker.markSkipped()
        assertNull(tracker.onRestState("s", "set1", WorkoutPhase.WORKING, false, 0L, end - 50L))

        // 2) Early watch skip (20s left) must not fire 0.
        assertNull(tracker.onRestState("s", "set2", WorkoutPhase.RESTING, false, end + 30_000L, end + 10_000L))
        assertNull(tracker.onRestState("s", "set2", WorkoutPhase.WORKING, false, 0L, end + 10_000L))

        // 3) Stale return 10s after natural expiry must not fire a late 0 cue.
        assertNull(tracker.onRestState("s", "set3", WorkoutPhase.RESTING, false, end + 40_000L, end + 35_000L))
        assertNull(tracker.onRestState("s", "set3", WorkoutPhase.WORKING, false, 0L, end + 50_000L))

        // 4) Pause/resume at the same second does not double-buzz 3.
        assertNull(tracker.onRestState("s", "set4", WorkoutPhase.RESTING, false, end + 60_000L, end + 57_100L))
        assertEquals(3, tracker.tick(2_900L, true))
        assertNull(tracker.onRestState("s", "set4", WorkoutPhase.PAUSED, true, 0L, end + 57_500L))
        assertNull(tracker.onRestState("s", "set4", WorkoutPhase.RESTING, false, end + 65_000L, end + 62_100L))
        assertNull("resuming at same second 3 must not double-buzz", tracker.tick(2_900L, true))
        assertEquals(2, tracker.tick(1_900L, true))

        // 5) Once ticker already fired 0, service committing WORKING must not double-buzz.
        assertEquals(1, tracker.tick(900L, true))
        assertEquals(0, tracker.tick(0L, true))
        assertNull(tracker.onRestState("s", "set4", WorkoutPhase.WORKING, false, 0L, end + 65_050L))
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

        // Explicit skip marks SET payload with restSkipped=true.
        assertTrue(store.saveActive(restSnapshot("skip-wire-1", "s1", WorkoutPhase.RESTING, now + 200L)))
        assertNotNull(controller.advanceRest(now, skip = true).getOrThrow())
        val skipFields = WearSync.parse(sent.last { it.first == WearSync.PATH_COMMAND }.second)
        assertEquals("SET", skipFields[1])
        assertTrue("explicit skip must flag SET command with restSkipped", WearSync.restSkipped(skipFields))

        // Natural expiry leaves restSkipped=false so watch keeps 0s fallback cue.
        sent.clear()
        assertTrue(store.saveActive(restSnapshot("skip-wire-2", "s1", WorkoutPhase.RESTING, now)))
        assertNotNull(controller.advanceRest(now, skip = false).getOrThrow())
        val naturalFields = WearSync.parse(sent.last { it.first == WearSync.PATH_COMMAND }.second)
        assertEquals("SET", naturalFields[1])
        assertFalse("natural rest expiry must not set restSkipped", WearSync.restSkipped(naturalFields))
    }
}
