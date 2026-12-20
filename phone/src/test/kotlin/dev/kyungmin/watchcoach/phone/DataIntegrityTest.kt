package dev.kyungmin.watchcoach.phone

import android.app.ApplicationExitInfo
import android.content.Context
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** docs/DATA_QA_20261201.md: finished-record projection, interrupted finish, stats window, 5 kg move. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DataIntegrityTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    private fun snapshot(id: String, sets: List<PlannedSetSnapshot>, startedAtMs: Long = 1_000L, routineId: String = "routine") =
        WorkoutSnapshot(sessionId = id, routineId = routineId, exerciseIndex = 0, setIndex = 0,
            plannedSets = sets, performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
            paused = false, startedAtMs = startedAtMs, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = null, captureStates = emptyMap())

    private fun done(exercise: Int, id: String, set: Int, kg: Double, reps: Int, equipment: String = "") =
        PlannedSetSnapshot(exercise, id, set, reps, kg, true, exerciseName = id, performedReps = reps,
            repSource = SetRepSource.MANUAL, equipment = equipment, setId = "$id-$exercise-$set", attemptId = "a")

    @Test fun aSkippedExerciseIsNotWrittenToHistory() {
        FinishedWorkoutStore(app).finish(snapshot("s", listOf(
            done(0, "dumbbell_curl", 0, 10.0, 8),
            PlannedSetSnapshot(1, "lat_pulldown", 0, 8, 40.0, false, exerciseName = "랫풀다운", setId = "lp", attemptId = "a"))), "r", 30)

        assertEquals(listOf("dumbbell_curl"), ExerciseHistoryStore(app).load().all.map { it.exerciseId })
        assertTrue(FinishedWorkoutStore(app).historyForRecords().recent("lat_pulldown").isEmpty())
    }

    @Test fun aFinishInterruptedBeforeTheCloseIsClosedAtLaunchInsteadOfResumed() {
        val first = done(0, "dumbbell_curl", 0, 10.0, 8)
        val active = snapshot("s", listOf(first, PlannedSetSnapshot(0, "dumbbell_curl", 1, 8, 10.0, false, exerciseName = "dumbbell_curl",
            setId = "c1", attemptId = "a")))
        app.getSharedPreferences("workout-launch-recovery", 0).edit().clear().commit()
        assertTrue(SessionStore(app).saveActive(active))
        // "운동 완료" saved the record, then the process died before clearActive.
        FinishedWorkoutStore(app).finish(active, "r", 30)

        assertTrue(WorkoutLaunchRecovery(app) { listOf(WorkoutProcessExit(ApplicationExitInfo.REASON_CRASH, 2_000, app.packageName)) }
            .recover(3_000).isSuccess)

        assertNull(SessionStore(app).loadActive().getOrThrow())
        assertEquals(listOf("s"), WorkoutLogStore(app).load().map { it.sessionId })
        assertEquals("STOP", WearSync.parse(PhoneCommandOutbox(app).pending()!!)[1])
    }

    @Test fun aUserSwipeAfterTheFinishKeepsTheFinishedRecord() {
        val active = snapshot("s", listOf(done(0, "dumbbell_curl", 0, 10.0, 8)))
        app.getSharedPreferences("workout-launch-recovery", 0).edit().clear().commit()
        assertTrue(SessionStore(app).saveActive(active))
        FinishedWorkoutStore(app).finish(active, "r", 30)

        assertTrue(WorkoutLaunchRecovery(app) { listOf(WorkoutProcessExit(ApplicationExitInfo.REASON_USER_REQUESTED, 2_000, app.packageName)) }
            .recover(3_000).isSuccess)

        assertNull(SessionStore(app).loadActive().getOrThrow())
        assertTrue(FinishedWorkoutStore(app).has("s"))
        assertEquals(1, WorkoutLogStore(app).load().size)
    }

    @Test fun anActiveSessionWithoutAFinishStillResumesAfterACrash() {
        val active = snapshot("s", listOf(done(0, "dumbbell_curl", 0, 10.0, 8)))
        app.getSharedPreferences("workout-launch-recovery", 0).edit().clear().commit()
        assertTrue(SessionStore(app).saveActive(active))

        assertTrue(WorkoutLaunchRecovery(app) { listOf(WorkoutProcessExit(ApplicationExitInfo.REASON_CRASH, 2_000, app.packageName)) }
            .recover(3_000).isSuccess)

        assertEquals("s", SessionStore(app).loadActive().getOrThrow()?.sessionId)
    }

    @Test fun statsHistoryKeepsABestThatTheBoundedCacheDropped() {
        // One heavy day, then more lighter sessions of the same routine slot than the cache keeps (20).
        FinishedWorkoutStore(app).finish(snapshot("s0", listOf(done(0, "barbell_bench_press", 0, 100.0, 5)), startedAtMs = 86_400_000L), "r", 30)
        for (i in 1..21) FinishedWorkoutStore(app).finish(snapshot("s$i",
            listOf(done(0, "barbell_bench_press", 0, 80.0, 5)), startedAtMs = 86_400_000L * (1 + i)), "r", 30)
        FinishedWorkoutStore(app).finish(snapshot("s22", listOf(done(0, "barbell_bench_press", 0, 90.0, 5)),
            startedAtMs = 86_400_000L * 23), "r", 30)
        val now = 86_400_000L * 30

        // The cache alone reports 90 kg as a new record because 100 kg fell out of it.
        assertEquals(1, StatsAnalytics.records(ExerciseHistoryStore(app).load().all, now).size)
        val full = FinishedWorkoutStore(app).historyForRecords().all
        assertTrue(StatsAnalytics.records(full, now).isEmpty())
        assertEquals(23, full.count { it.exerciseId == "barbell_bench_press" })
    }

    @Test fun reprojectingAnOldPoundStackSessionKeepsTheFiveKgMove() {
        val sets = listOf(done(0, "lat_pulldown", 0, 27.2, 8, "머신"), done(0, "lat_pulldown", 1, 27.2, 8, "머신"))
        FinishedWorkoutStore(app).finish(snapshot("old", sets), "r", 30)
        // The session predates the one-time move: clear its marker so the next read runs it, as after the update.
        app.getSharedPreferences("exercise-history", Context.MODE_PRIVATE).edit().remove("unified-5kg-v1").remove("unified-5kg-v1-at").commit()
        assertEquals(listOf(25.0, 25.0), ExerciseHistoryStore(app).load().all.single().sets.map { it.weightKg })

        // A later edit of one set re-projects the session: the other set must stay on the moved number.
        assertTrue(FinishedWorkoutStore(app).editSets("old", mapOf((0 to 1) to RecordSetEdit(25.0, 9))))
        assertEquals(listOf(25.0, 25.0), ExerciseHistoryStore(app).load().all.single().sets.map { it.weightKg })
        assertEquals(listOf(25.0, 25.0), FinishedWorkoutStore(app).historyForRecords().all.single().sets.map { it.weightKg })
    }

    @Test fun aSessionFinishedAfterTheMoveKeepsItsTypedNumbers() {
        ExerciseHistoryStore(app).load() // the move runs on an empty history
        Thread.sleep(5)
        FinishedWorkoutStore(app).finish(snapshot("new", listOf(done(0, "lat_pulldown", 0, 27.2, 8, "머신"))), "r", 30)
        assertEquals(27.2, FinishedWorkoutStore(app).historyForRecords().all.single().sets.single().weightKg!!, 0.0)
        assertEquals(27.2, FinishedWorkoutStore(app).allEvidence().single().snapshot.plannedSets.single().weightKg!!, 0.0)
    }

    @Test fun anInstallThatMovedBeforeTheTimeWasKeptFindsItFromTheCache() {
        // Already moved on 11-28 without a saved time: old session cached as 25, a later pound session cached as typed.
        FinishedWorkoutStore(app).finish(snapshot("old", listOf(done(0, "lat_pulldown", 0, 27.2, 8, "머신"))), "r", 30)
        app.getSharedPreferences("exercise-history", Context.MODE_PRIVATE).edit().remove("unified-5kg-v1").remove("unified-5kg-v1-at").commit()
        ExerciseHistoryStore(app).load()
        app.getSharedPreferences("exercise-history", Context.MODE_PRIVATE).edit().remove("unified-5kg-v1-at").commit()
        Thread.sleep(5)
        FinishedWorkoutStore(app).finish(snapshot("new", listOf(done(0, "lat_pulldown", 0, 31.8, 8, "머신")), startedAtMs = 2_000L), "r", 30)

        val weights = FinishedWorkoutStore(app).historyForRecords().all.associate { it.sessionId to it.sets.single().weightKg }
        assertEquals(mapOf("old" to 25.0, "new" to 31.8), weights)
    }
    @Test fun aTimeZoneChangeDoesNotMoveAFinishedSessionToAnotherDay() {
        val zone = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Seoul"))
            val startedAtMs = java.time.OffsetDateTime.parse("2026-11-30T00:30:00+09:00").toInstant().toEpochMilli()
            FinishedWorkoutStore(app).finish(snapshot("tz", listOf(done(0, "dumbbell_curl", 0, 10.0, 8)), startedAtMs), "r", 30)
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
            val logDay = WorkoutLogStore(app).load().single().epochDay
            assertEquals(java.time.LocalDate.parse("2026-11-30").toEpochDay(), logDay)
            assertEquals(logDay, FinishedWorkoutStore(app).historyForRecords().all.single().epochDay)
        } finally {
            java.util.TimeZone.setDefault(zone)
        }
    }
}
