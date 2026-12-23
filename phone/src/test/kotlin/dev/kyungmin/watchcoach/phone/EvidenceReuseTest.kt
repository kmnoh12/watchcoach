package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Statistics and records read the whole history often: an unchanged workout is decoded once, a changed one is never stale. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EvidenceReuseTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("finished-workouts", Context.MODE_PRIVATE)
    private fun snapshot(id: String, reps: Int, startedAtMs: Long) = WorkoutSnapshot(sessionId = id, routineId = "r", exerciseIndex = 0, setIndex = 0,
        plannedSets = listOf(PlannedSetSnapshot(0, "lat_pull_down", 0, 10, 42.0, true, performedReps = reps, repSource = SetRepSource.MANUAL,
            setId = "$id-0", attemptId = "try", identityRequired = true, equipment = "머신")), performedReps = mapOf("lat_pull_down" to reps),
        phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = startedAtMs, pausedSinceMs = 0,
        totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())
    private fun evidence(id: String) = FinishedWorkoutStore(app).allEvidence().single { it.snapshot.sessionId == id }
    private fun reps(id: String) = evidence(id).snapshot.plannedSets.single().performedReps

    @Test fun onlyAChangedWorkoutIsDecodedAgain() {
        FinishedWorkoutStore(app).finish(snapshot("a", 8, 1_000), "하나", 10)
        FinishedWorkoutStore(app).finish(snapshot("b", 9, 2_000), "둘", 10)
        val a = evidence("a").snapshot; val b = evidence("b").snapshot
        assertSame(a, evidence("a").snapshot)
        assertTrue(FinishedWorkoutStore(app).editSets("a", mapOf((0 to 0) to RecordSetEdit(reps = 12))))
        assertEquals(12, reps("a"))
        assertSame("the other workout did not change", b, evidence("b").snapshot)
        assertEquals(12, FinishedWorkoutStore(app).evidenceForSessions(setOf("a")).single().snapshot.plannedSets.single().performedReps)
        assertEquals(12, FinishedWorkoutStore(app).historyForRecords().last("lat_pull_down")!!.let { _ ->
            FinishedWorkoutStore(app).historyForRecords().all.single { it.sessionId == "a" }.sets.single().reps })
        assertTrue(FinishedWorkoutStore(app).delete("a"))
        assertEquals(listOf("b"), FinishedWorkoutStore(app).allEvidence().map { it.snapshot.sessionId })
        // The same id finished again is a new record, also when it is written past this store.
        FinishedWorkoutStore(app).finish(snapshot("a", 5, 3_000), "다시", 10)
        assertEquals(5, reps("a")); assertEquals("다시", evidence("a").title)
        prefs.edit().putString("session:a", prefs.getString("session:a", null)!!.replace("다시", "밖에서")).commit()
        assertEquals("밖에서", evidence("a").title)
        prefs.edit().putString("session:a", "broken").commit()
        assertEquals(listOf("b"), FinishedWorkoutStore(app).allEvidence().map { it.snapshot.sessionId })
    }

    /** Saved for good: a weight moved while finishing would stay moved. */
    @Test fun aWorkoutFinishedInTheMillisecondOfTheMoveKeepsItsWeight() {
        ExerciseHistoryStore(app).load()
        val moved = ExerciseHistoryStore(app).unifiedAtMs()!!
        for ((id, at) in listOf("same" to moved, "next" to moved + 1)) {
            FinishedWorkoutStore(app) { at }.finish(snapshot(id, 8, 1_000), "하나", 10)
            assertEquals(id, 42.0, evidence(id).snapshot.plannedSets.single().weightKg!!, 0.0)
        }
        FinishedWorkoutStore(app) { moved - 1 }.finish(snapshot("before", 8, 1_000), "하나", 10)
        assertEquals(40.0, evidence("before").snapshot.plannedSets.single().weightKg!!, 0.0)
    }

    @Test fun theFiveKiloMoveIsAppliedEvenIfTheRecordWasAlreadyRead() {
        ExerciseHistoryStore(app).load()
        val moved = ExerciseHistoryStore(app).unifiedAtMs()!!
        FinishedWorkoutStore(app) { moved }.finish(snapshot("a", 8, 1_000), "하나", 10)
        val history = app.getSharedPreferences("exercise-history", Context.MODE_PRIVATE)
        fun weight() = evidence("a").snapshot.plannedSets.single().weightKg
        history.edit().putLong("unified-5kg-v1-at", Long.MIN_VALUE).commit()
        assertEquals(42.0, weight()!!, 0.0)
        history.edit().putLong("unified-5kg-v1-at", Long.MAX_VALUE).commit()
        assertEquals(40.0, weight()!!, 0.0)
        history.edit().putLong("unified-5kg-v1-at", Long.MIN_VALUE).commit()
        assertEquals(42.0, weight()!!, 0.0)
    }
}
