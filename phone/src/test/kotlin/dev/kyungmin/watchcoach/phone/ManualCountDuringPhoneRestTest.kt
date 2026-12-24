package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Out of touch, the watch's rest ended first and the next set was done and typed there; the phone is still resting. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ManualCountDuringPhoneRestTest {
    private val app = RuntimeEnvironment.getApplication()
    private val store = SessionStore(app)

    private fun resting(paused: Boolean) {
        val sets = listOf(0, 1, 2).map { PlannedSetSnapshot(0, "curl", it, 10, 10.0, it == 0, performedReps = if (it == 0) 10 else null,
            exerciseName = "curl", restSeconds = 60, setId = "set-$it", attemptId = "try-$it", identityRequired = true) }
        assertTrue(store.saveActive(WorkoutSnapshot(sessionId = "rest", routineId = "r", routineName = "r", exerciseIndex = 0, setIndex = 1,
            plannedSets = sets, performedReps = mapOf("curl" to 10), phase = if (paused) WorkoutPhase.PAUSED else WorkoutPhase.RESTING,
            restEndAtMs = if (paused) 0 else 130_000, pausedRestRemainingMs = if (paused) 30_000 else 0, paused = paused,
            startedAtMs = 1_000, pausedSinceMs = if (paused) 90_000 else 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = SetIdentity.completionKey("rest", sets[0]), captureStates = emptyMap())))
    }
    private fun typed(index: Int): ManualSetStatus {
        val revision = store.manualSetRevision("rest", "set-$index", "try-$index").getOrThrow()!!
        val command = ManualSetCommand("typed-$index", "rest", "curl", index, "set-$index", "try-$index", 8, revision, ManualSetOperation.COMPLETE)
        return PhoneSessionController(store) { _, _ -> }.receiveManual(WireCodec.encode(command.toEnvelope(0, 0)), 100_000).getOrThrow().ack.status
    }
    private fun reps(index: Int) = store.loadActive().getOrThrow()!!.plannedSets[index].performedReps

    @Test fun theTypedCountOfTheNextSetIsTaken() {
        resting(paused = false)
        assertEquals(ManualSetStatus.APPLIED, typed(1))
        assertEquals(8, reps(1))
        assertEquals("its own rest starts", 160_000L, store.loadActive().getOrThrow()!!.restEndAtMs)
    }

    @Test fun aPausedRestTakesItAndStaysPaused() {
        resting(paused = true)
        assertEquals(ManualSetStatus.APPLIED, typed(1))
        assertEquals(8, reps(1))
        assertTrue(store.loadActive().getOrThrow()!!.paused)
    }

    @Test fun aSetFurtherOnIsStillRefused() {
        resting(paused = false)
        assertEquals(ManualSetStatus.REJECTED, typed(2))
        assertNull(reps(2))
    }
}
