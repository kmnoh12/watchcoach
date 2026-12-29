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
        assertEquals("COMPLETE", WearSync.parse(PhoneCommandOutbox(app).pending()!!)[1])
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
        seedReleasedWorkout(app, snapshot("old", sets), 1_000, 2_000)
        assertEquals(listOf(25.0, 25.0), FinishedWorkoutStore(app).allEvidence().single().snapshot.plannedSets.map { it.weightKg })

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
        seedReleasedWorkout(app, snapshot("old", listOf(done(0, "lat_pulldown", 0, 27.2, 8, "머신"))), 1_000, null)
        ExerciseHistoryStore(app).add(ExerciseLog("lat_pulldown", 0L, listOf(LoggedSet(25.0, 8)),
            exerciseIndex = 0, sessionId = "old", equipment = "머신"))
        Thread.sleep(5)
        FinishedWorkoutStore(app).finish(snapshot("new", listOf(done(0, "lat_pulldown", 0, 31.8, 8, "머신")), startedAtMs = 2_000L), "r", 30)

        assertEquals(25.0, FinishedWorkoutStore(app).allEvidence().single { it.snapshot.sessionId == "old" }
            .snapshot.plannedSets.single().weightKg!!, 0.0)
        app.getSharedPreferences("exercise-history", Context.MODE_PRIVATE).edit().clear().commit()
        val weights = FinishedWorkoutStore(app).historyForRecords().all.associate { it.sessionId to it.sets.single().weightKg }
        assertEquals(mapOf("old" to 25.0, "new" to 31.8), weights)
    }
    @Test fun aHalfDeletedRowNeverResolvesToAnotherWorkoutOnTheSameDay() {
        val other = snapshot("other", listOf(done(0, "dumbbell_curl", 0, 12.5, 8)))
        val store = FinishedWorkoutStore(app)
        store.finish(other, "same", 30)
        // Simulate an interruption after the tombstone and original removal, before the log write.
        app.getSharedPreferences("finished-workouts", 0).edit().putBoolean("deleted:gone", false).commit()
        val row = WorkoutLogStore(app).load().single()
        WorkoutLogStore(app).add(row.copy(sessionId = "gone"))

        val controller = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            val lookup = MainActivity::class.java.getDeclaredMethod("recordEvidence", WorkoutRecord::class.java)
                .apply { isAccessible = true }
            val record = WorkoutRecord(java.time.LocalDate.ofEpochDay(row.epochDay).toString(), "same", 30, 1, 100.0, "gone")
            assertNull(lookup.invoke(controller.get(), record))
            assertEquals("other", (lookup.invoke(controller.get(), record.copy(sessionId = null)) as FinishedWorkoutStore.Evidence).snapshot.sessionId)
        } finally {
            controller.destroy()
        }
        assertTrue(store.hasInterrupted())
        store.replay()
        assertEquals(listOf("other"), WorkoutLogStore(app).load().map { it.sessionId })
        assertEquals(other.plannedSets, store.allEvidence().single().snapshot.plannedSets)
    }

    @Test fun midnightWorkoutStaysOnDecember31InBothCalendarMonths() {
        val zone = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Seoul"))
            val start = java.time.OffsetDateTime.parse("2026-12-31T23:50:00+09:00").toInstant().toEpochMilli()
            val store = FinishedWorkoutStore(app) { start + 1_200_000 }
            store.finish(snapshot("midnight", listOf(done(0, "dumbbell_curl", 0, 10.0, 8)), start), "r", 20)
            val log = WorkoutLogStore(app).load().single()
            val date = java.time.LocalDate.ofEpochDay(log.epochDay).toString()
            assertEquals("2026-12-31", date)
            val rows = listOf(WorkoutRecord(date, "r", 20, 1, 80.0, "midnight"))
            assertEquals(setOf(31), dev.kyungmin.watchcoach.phone.ui.calendarMonthRingProgress(java.time.YearMonth.of(2026, 12), rows).keys)
            assertTrue(dev.kyungmin.watchcoach.phone.ui.calendarMonthRingProgress(java.time.YearMonth.of(2027, 1), rows).isEmpty())
            assertEquals(80.0, StatsAnalytics.weekVolumes(listOf(log), log.epochDay + 1).last(), 0.0)
        } finally {
            java.util.TimeZone.setDefault(zone)
        }
    }

    @Test fun replacingProvisionalCardioAfterTravelKeepsItsDay() {
        val zone = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Seoul"))
            val start = java.time.OffsetDateTime.parse("2026-11-30T00:30:00+09:00").toInstant().toEpochMilli()
            val row = CardioRecord(java.util.UUID.randomUUID().toString(), start, 60_000, CardioSettings(CardioMachine.TREADMILL), null, 0, null)
            val store = FinishedWorkoutStore(app)
            store.importCardio(row, provisional = true)
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
            store.importCardio(row.copy(elapsedMs = 120_000), provisional = false)
            val day = java.time.LocalDate.of(2026, 11, 30)
            assertEquals(day.toEpochDay(), WorkoutLogStore(app).load().single().epochDay)
            assertEquals(day, CardioHistory(app).loadWithDays().single().first)
        } finally {
            java.util.TimeZone.setDefault(zone)
        }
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
            val evidence = FinishedWorkoutStore(app).allEvidence().single()
            val row = WorkoutRecord("2026-11-30", "r", 30, 1, 80.0, null)
            val matched = WorkoutRecordCoordinator.recordEvidenceFrom(row, listOf(evidence))
            val result = dev.kyungmin.watchcoach.phone.ui.loadResultPresentation(app, "tz")
            assertTrue(result.photoDate.startsWith("11.30"))
            val text = ResultTextExport.format(app, evidence, false)
            assertTrue(text.contains("2026.11.30"))
            assertEquals(evidence, matched)
        } finally {
            java.util.TimeZone.setDefault(zone)
        }
    }
}
