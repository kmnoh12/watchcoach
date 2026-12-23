package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** "모든 세트 완료" used to drop typed counts whenever anything in the snapshot changed, e.g. the rest ending meanwhile. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BulkCompletionStalenessTest {
    private fun set(index: Int, completed: Boolean) = PlannedSetSnapshot(0, "flat_bench", index, 8, 60.0, completed,
        performedReps = if (completed) 8 else null, restSeconds = 90, setId = "set$index", attemptId = "a$index", identityRequired = true)

    @Test fun restEndingWhileCountsAreTypedKeepsTheBulkCompletion() {
        val store = SessionStore(RuntimeEnvironment.getApplication())
        val resting = WorkoutSnapshot(sessionId = "s", routineId = "r", exerciseIndex = 0, setIndex = 1,
            plannedSets = listOf(set(0, true), set(1, false), set(2, false)),
            performedReps = mapOf("flat_bench" to 8), phase = WorkoutPhase.RESTING, restEndAtMs = 91_000, pausedRestRemainingMs = 0,
            paused = false, startedAtMs = 1, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = SetIdentity.completionKey("s", set(0, true)), captureStates = emptyMap())
        assertTrue(store.saveActive(resting))
        val before = store.loadActive().getOrThrow()!!
        val identities = listOf("set1" to "a1", "set2" to "a2")
        // The phone service ends the rest while the sheet is open.
        store.advanceAfterRest(200_000).getOrThrow()
        val current = store.loadActive().getOrThrow()!!
        assertNotEquals(before, current)
        assertTrue(bulkTargetsStillOpen(current, before, identities))
    }

    @Test fun aSetFinishedMeanwhileOrAnotherSessionStillRejects() {
        val base = WorkoutSnapshot(sessionId = "s", routineId = "r", exerciseIndex = 0, setIndex = 1,
            plannedSets = listOf(set(0, true), set(1, true), set(2, false)),
            performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
            paused = false, startedAtMs = 1, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = null, captureStates = emptyMap())
        assertFalse(bulkTargetsStillOpen(base, base, listOf("set1" to "a1", "set2" to "a2")))
        assertFalse(bulkTargetsStillOpen(base, base.copy(sessionId = "other"), listOf("set2" to "a2")))
        assertFalse(bulkTargetsStillOpen(base, base, listOf("gone" to "a9")))
        assertTrue(bulkTargetsStillOpen(base, base, listOf("set2" to "a2")))
    }
}
