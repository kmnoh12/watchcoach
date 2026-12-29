package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExerciseRecordOverviewTest {
    @Test
    @Config(qualifiers = "en-rUS")
    fun exerciseHistoryConvertsStoredWeightsToTheSelectedUnit() {
        val app = RuntimeEnvironment.getApplication()
        val history = ExerciseHistory(listOf(ExerciseLog("bench", 19000, listOf(
            LoggedSet(60.0, 10), LoggedSet(WeightUnit.LB.toKg(135.0), 8),
        ))))
        val units = WorkoutUnitStore(app)
        units.saveDefaultUnitIsPounds(true)
        val pounds = ExerciseRecordOverview.from(app, history, "bench", false)
        assertEquals("132.3lb × 10 reps\n135lb × 8 reps", pounds.records.single().second)
        units.saveDefaultUnitIsPounds(false)
        val kilograms = ExerciseRecordOverview.from(app, history, "bench", false)
        assertTrue(kilograms.records.single().second.startsWith("60kg × 10 reps"))
    }

    @Test fun aBrokenDateInOldExerciseHistoryDoesNotHideTheValidRecords() {
        val app = RuntimeEnvironment.getApplication()
        val good = ExerciseLog("curl", 19_000, listOf(LoggedSet(20.0, 8)))
        val damaged = good.copy(epochDay = 999_999_999_999)
        assertTrue(app.getSharedPreferences("exercise-history", 0).edit()
            .putString("logs", ExerciseHistoryCodec.encode(listOf(good, damaged))).commit())

        val records = ExerciseRecordOverview.from(app, FinishedWorkoutStore(app).historyForRecords(), "curl", false)
        assertEquals(listOf("2022-01-08"), records.records.map { it.first })
    }

    @Test fun aBrokenArchiveDateCanBeReadFromTheWorkoutStart() {
        val app = RuntimeEnvironment.getApplication()
        val store = FinishedWorkoutStore(app)
        val day = LocalDate.parse("2026-12-01")
        val time = day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val snapshot = WorkoutSnapshot(sessionId = "archived", routineId = "routine", exerciseIndex = 0, setIndex = 0,
            plannedSets = listOf(PlannedSetSnapshot(0, "curl", 0, 10, 20.0, true, performedReps = 8, repSource = SetRepSource.MANUAL)),
            performedReps = mapOf("curl" to 8), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
            paused = false, startedAtMs = time, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = null, captureStates = emptyMap())
        store.finish(snapshot, "운동", 3)
        val prefs = app.getSharedPreferences("finished-workouts", 0)
        val record = JSONObject(prefs.getString("session:archived", null)!!)
            .put("epochDay", 999_999_999_999).put("projected", false)
        assertTrue(prefs.edit().putString("session:archived", record.toString()).commit())

        val records = ExerciseRecordOverview.from(app, store.historyForRecords(), "curl", false)
        assertEquals(listOf("2026-12-01"), records.records.map { it.first })
        assertEquals(1, store.replay())
        assertFalse(store.hasInterrupted())
        assertEquals(day.toEpochDay(), WorkoutLogStore(app).load().single().epochDay)
    }

    @Test fun countsActualCompletedValuesAndKeepsTimeSeparate() {
        val history = ExerciseHistory(listOf(
            ExerciseLog("curl", 3, listOf(LoggedSet(20.0, 8, targetReps = 10), LoggedSet(20.0, 10, completed = false), LoggedSet(20.0, 10, repsEntered = false))),
            ExerciseLog("curl", 2, listOf(LoggedSet(15.0, 12))),
            ExerciseLog("plank", 3, listOf(LoggedSet(null, 0, durationSeconds = 42, targetDurationSeconds = 60)))))
        val reps = ExerciseRecordOverview.from(org.robolectric.RuntimeEnvironment.getApplication(), history, "curl", false)
        assertTrue(reps.stats.contains("2세트" to "완료 세트"))
        assertTrue(reps.stats.contains("20회" to "수행 횟수"))
        assertTrue(reps.records.first().second.contains("20kg × 8회"))
        assertFalse(reps.records.first().second.contains("10회"))
        val time = ExerciseRecordOverview.from(org.robolectric.RuntimeEnvironment.getApplication(), history, "plank", true)
        assertTrue(time.stats.contains(HoldExercise.time(42) to "누적 시간"))
        assertTrue(time.records.first().second.contains(HoldExercise.time(42)))
        assertTrue(ExerciseRecordOverview.from(org.robolectric.RuntimeEnvironment.getApplication(), history, "unknown", false).stats.contains("0세트" to "완료 세트"))
    }

    @Test fun finishedEvidenceDoesNotDoubleCountItsProjectedCacheOrDropRepeatedExercises() {
        val app = RuntimeEnvironment.getApplication()
        val sets = (0..1).map { index -> PlannedSetSnapshot(index, "curl", 0, 10, 20.0, true,
            performedReps = 8, repSource = SetRepSource.MANUAL, setId = "set-$index", attemptId = "a") }
        val snapshot = WorkoutSnapshot(sessionId = "session", routineId = "routine", exerciseIndex = 1, setIndex = 0,
            plannedSets = sets, performedReps = mapOf("curl" to 16), phase = WorkoutPhase.WORKING,
            restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = 1,
            pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())
        val store = FinishedWorkoutStore(app)
        store.finish(snapshot, "운동", 3)
        ExerciseHistoryStore(app).add(ExerciseLog("curl", -1, listOf(LoggedSet(10.0, 5))))
        val history = store.historyForRecords()
        assertEquals(2, history.all.count { it.sessionId == "session" })
        assertEquals(3, history.all.size)
        assertTrue(ExerciseRecordOverview.from(org.robolectric.RuntimeEnvironment.getApplication(), history, "curl", false).stats.contains("21회" to "수행 횟수"))
    }
}
