package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** Reps added on the phone while the watch was out of touch are the same reps the watch counted, not more. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OutOfTouchCorrectionTest {
    private val app = RuntimeEnvironment.getApplication()
    private val store = SessionStore(app)
    private val counts = WorkoutLiveCount(app)
    private val set = PlannedSetSnapshot(0, "curl", 0, 10, 10.0, false, exerciseName = "curl", restSeconds = 60,
        setId = "set", attemptId = "try", identityRequired = true)

    private fun begin(): WorkoutSnapshot {
        val snapshot = WorkoutSnapshot(sessionId = "touch", routineId = "r", routineName = "r", exerciseIndex = 0, setIndex = 0,
            plannedSets = listOf(set, set.copy(setIndex = 1, setId = "set-2", attemptId = "try-2")), performedReps = emptyMap(),
            phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = 1_000,
            pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())
        assertTrue(store.saveActive(snapshot))
        return snapshot
    }
    private fun watchSays(reps: Int) = counts.receive(WearSync.liveState("touch", "curl", "curl", 0, reps, 10, 10.0,
        0, "WORKING", true, setId = "set", attemptId = "try"))
    private fun finish(reps: Int): Int? {
        assertTrue(store.completeWatchSet(SetCompletionEvent("touch", "curl", 0, reps, 0, 0, setId = "set", attemptId = "try",
            completedAtMs = 50_000), 50_000, "done").getOrThrow() is SetCompletionResult.Applied)
        return store.loadActive().getOrThrow()!!.plannedSets[0].performedReps
    }
    private fun add(snapshot: WorkoutSnapshot, reps: Int) = repeat(reps) { assertTrue(counts.adjust(snapshot, set, 1)) }
    private fun silence() = ShadowSystemClock.advanceBy(Duration.ofSeconds(60))

    @Test fun whatTheWatchCountedMeanwhileIsNotAddedAgain() {
        val workout = begin(); watchSays(5); silence()
        add(workout, 5)
        assertEquals(10, finish(10))
    }

    @Test fun theLargerNumberStandsWhenTheWatchCountedFewer() {
        val workout = begin(); watchSays(5); silence()
        add(workout, 5)
        assertEquals(10, finish(8))
    }

    @Test fun theShownCountSettlesWhenTheWatchIsBack() {
        val workout = begin(); watchSays(5); silence()
        add(workout, 2)
        watchSays(7)
        assertEquals(7, counts.count(workout, set))
        watchSays(9)
        assertEquals("later reps are counted on top", 9, counts.count(workout, set))
        assertEquals(9, finish(9))
    }

    @Test fun aRepTheWatchMissedWhileInTouchStillAdds() {
        val workout = begin(); watchSays(5)
        add(workout, 2)
        watchSays(8)
        assertEquals(10, counts.count(workout, set))
        assertEquals(12, finish(10))
    }

    @Test fun anUnsettledAwayAdjustmentIsNotSentToTheWatchBeforeReconnect() {
        val workout = begin(); watchSays(5); silence()
        add(workout, 5)
        val sync = WearSync.workoutCommand(workout, "SYNC", null, 50_000L)
        // Before the watch reconnects, stamping +5 onto SYNC would make the watch double-count (10 + 5 = 15).
        val decoratedWhileAway = counts.decorateCommand(sync)
        assertNull(WearSync.repAdjustment(WearSync.parse(decoratedWhileAway)))

        // When the watch returns with 8 reps, the settled offset is +2 and is now safe to send.
        assertTrue(watchSays(8))
        val decoratedAfterSettle = counts.decorateCommand(sync)
        assertEquals(2, WearSync.repAdjustment(WearSync.parse(decoratedAfterSettle)))
    }

    @Test fun aNonWorkingPacketBetweenAwayTapsDoesNotClearAwayAndDoubleCount() {
        val workout = begin(); watchSays(5); silence()
        add(workout, 3)
        // A non-working packet (e.g. PAUSED) refreshes HEARD without settling the working reading.
        assertFalse(counts.receive(WearSync.liveState("touch", "curl", "curl", 0, 5, 10, 10.0,
            0, "PAUSED", false, setId = "set", attemptId = "try")))
        // Another +2 tap must remain AWAY instead of flipping to in-touch +5.
        add(workout, 2)
        assertEquals(10, finish(10))
    }

    @Test fun adjustingBeforeAnyLiveReadingForTheNewSetDoesNotDoubleCount() {
        val workout = begin()
        // Previous set's completion refreshed HEARD 5 seconds ago (< 15s OUT_OF_TOUCH_MS),
        // then link dropped before any working reading for the current set arrived.
        counts.receive(WearSync.liveState("touch", "curl", "curl", 0, 10, 10, 10.0,
            0, "SET_COMPLETE", false, setId = "prev-set", attemptId = "prev-try"))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        add(workout, 5)
        assertTrue(counts.prefs.getBoolean(WorkoutLiveCount.AWAY, false))
        assertEquals(10, finish(10))
    }

    @Test fun aBufferedPreDisconnectWorkingPacketDoesNotPrematurelySettleAndDoubleCount() {
        val workout = begin()
        val t0 = System.currentTimeMillis()
        fun liveAt(reps: Int, seq: Long) = WearSync.parse(
            WearSync.liveState("touch", "curl", "curl", 0, reps, 10, 10.0, 0, "WORKING", true, setId = "set", attemptId = "try"),
        ).toMutableList().apply { this[11] = seq.toString() }.joinToString("|")

        assertFalse(counts.receive(liveAt(5, t0)))
        silence() // 60s silence on phone clock
        add(workout, 5) // user matched 10 reps while away

        // A buffered packet emitted by the watch 1s after t0 (before disconnect) arrives first on reconnect.
        assertFalse("pre-disconnect buffered packet must not settle AWAY", counts.receive(liveAt(5, t0 + 1_000L)))
        assertTrue(counts.prefs.getBoolean(WorkoutLiveCount.AWAY, false))
        // The watch's real completion at 10 reps must NOT become 10 + 5 = 15.
        assertEquals(10, finish(10))
    }
}
