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

/** A weight typed on the wrist without a link must not replace one typed on the phone after it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LateWatchWeightTest {
    private val app = RuntimeEnvironment.getApplication()
    private val store = SessionStore(app)

    private fun begin() = assertTrue(store.saveActive(WorkoutSnapshot(sessionId = "weights", routineId = "routine", routineName = "r",
        exerciseIndex = 0, setIndex = 0, plannedSets = listOf(0, 1).map { PlannedSetSnapshot(0, "leg_press", it, 12, 30.0,
            false, exerciseName = "leg_press", restSeconds = 60, setId = "set-$it", attemptId = "try-$it", identityRequired = true) },
        performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
        paused = false, startedAtMs = 0, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
        lastCompletedSetKey = null, captureStates = emptyMap())))
    private fun later(seconds: Long) = ShadowSystemClock.advanceBy(Duration.ofSeconds(seconds))
    private fun weight(set: Int = 0) = store.loadActive().getOrThrow()!!.plannedSets[set].weightKg
    private fun typedOnPhone(kg: Double, set: Int = 0, completed: Boolean = false) {
        val now = store.loadActive().getOrThrow()!!
        assertTrue(store.saveActive(now.copy(plannedSets = now.plannedSets.mapIndexed { i, it ->
            if (i != set) it else it.copy(weightKg = kg, completed = it.completed || completed, performedReps = if (completed) 12 else it.performedReps)
        }, phase = if (completed) WorkoutPhase.RESTING else now.phase, restEndAtMs = if (completed) 9_999_999L else now.restEndAtMs,
            lastCompletedSetKey = if (completed) SetIdentity.completionKey(now.sessionId, now.plannedSets[set]) else now.lastCompletedSetKey)))
    }
    /** What the watch sends [ageSeconds] after the tap; an old watch sends no age. */
    private fun fromWatch(kg: Double, ageSeconds: Long?, which: String = "CURRENT", reps: Int = -1, id: String = java.util.UUID.randomUUID().toString(), seq: Long = 1): WatchWorkoutControlStatus {
        val command = WatchWorkoutControl(id, WatchWorkoutAction.EDIT_SET, "weights", "set-0", "try-0", which = which, reps = reps, weightKg = kg, seq = seq)
        val envelope = WireCodec.decode(command.encode())
        val payload = if (ageSeconds == null) command.encode()
            else WireCodec.encode(envelope.copy(payload = envelope.payload + ("ageMs" to (ageSeconds * 1000).toString())))
        return WatchWorkoutController(app) { _, _ -> }.receive(payload, 1_000).getOrThrow().ack.status
    }

    @Test fun thePhonesLaterWeightSurvivesAnOlderWatchEdit() {
        begin()
        later(60); typedOnPhone(50.0, completed = true); later(60)
        assertEquals(WatchWorkoutControlStatus.DUPLICATE, fromWatch(40.0, ageSeconds = 120, which = "NEXT", id = "late"))
        assertEquals(50.0, weight())
        assertEquals("a retry gets the same answer", WatchWorkoutControlStatus.DUPLICATE, fromWatch(40.0, ageSeconds = 130, which = "NEXT", id = "late"))
        assertEquals(50.0, weight())
    }

    @Test fun thePhonesLaterWeightAlsoSurvivesOnASetStillToDo() {
        begin()
        later(60); typedOnPhone(50.0); later(60)
        fromWatch(40.0, ageSeconds = 90)
        assertEquals(50.0, weight())
    }

    @Test fun aWatchEditMadeAfterThePhonesOneWins() {
        begin()
        typedOnPhone(50.0); later(60)
        assertEquals(WatchWorkoutControlStatus.APPLIED, fromWatch(40.0, ageSeconds = 10))
        assertEquals(40.0, weight())
    }

    @Test fun anOldWatchStillChangesTheSetInFrontButNotAFinishedSetThePhoneRetyped() {
        begin()
        typedOnPhone(50.0); later(60)
        assertEquals(WatchWorkoutControlStatus.APPLIED, fromWatch(40.0, ageSeconds = null))
        assertEquals(40.0, weight())
        typedOnPhone(55.0, completed = true); later(60)
        fromWatch(42.5, ageSeconds = null, which = "NEXT", seq = 2)
        assertEquals(55.0, weight())
    }

    @Test fun anOldWatchStillWeighsAFinishedSetThePhoneNeverRetyped() {
        begin()
        val now = store.loadActive().getOrThrow()!!
        assertTrue(store.saveActive(now.copy(plannedSets = now.plannedSets.mapIndexed { i, it -> if (i == 0) it.copy(completed = true, performedReps = 12) else it })))
        assertEquals(WatchWorkoutControlStatus.APPLIED, fromWatch(40.0, ageSeconds = null, which = "NEXT"))
        assertEquals(40.0, weight())
    }
}
