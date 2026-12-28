package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.TimeZone

/** Finished workouts over a long time: many of them, moved to a new phone, across midnight and a flight. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeepsRecordsTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun workout(id: String, startedAtMs: Long, exercises: Int = 5, sets: Int = 4) = WorkoutSnapshot(sessionId = id, routineId = "r", exerciseIndex = exercises, setIndex = 0,
        plannedSets = List(exercises * sets) { i -> val e = listOf("leg_press", "lat_pull_down", "dumbbell_curl", "cable_pushdown", "leg_extension")[(i / sets) % 5]
            PlannedSetSnapshot(i / sets, e, i % sets, 12, 30.0, true, performedReps = 10, repSource = SetRepSource.WATCH, restSeconds = 60, exerciseName = "운동 이름 $e", setId = "$id-set-$i", attemptId = "$id-try-$i", identityRequired = true) },
        performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = startedAtMs,
        pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())

    private val stores = listOf("finished-workouts", "workout-log", "exercise-history")

    @Test fun anInvalidDateDoesNotBlockOpeningTheAppOrHideTheOtherRecords() {
        val firstDay = LocalDate.parse("2021-12-29").toEpochDay()
        val lastDay = LocalDate.parse("2026-12-29").toEpochDay()
        val good = (firstDay..lastDay).map { day -> WorkoutLog(day, "운동", 45, 12, 1_800.0) }
        val damaged = WorkoutLog(999_999_999_999, "날짜가 망가진 기록", 45, 12, 1_800.0)
        val all = good.take(1) + damaged + good.drop(1)
        assertTrue(app.getSharedPreferences("workout-log", 0).edit()
            .putString("logs", WorkoutLogCodec.encode(all)).commit())

        val activity = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            assertEquals(good, WorkoutLogStore(app).load())
        } finally {
            activity.destroy()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun restore(saved: Map<String, Map<String, *>>) = saved.forEach { (name, values) ->
        app.getSharedPreferences(name, 0).edit().clear().apply { values.forEach { (key, value) -> when (value) {
            is String -> putString(key, value); is Boolean -> putBoolean(key, value); is Long -> putLong(key, value); is Int -> putInt(key, value)
            is Set<*> -> putStringSet(key, value as Set<String>); else -> error("$key") } } }.commit()
    }

    @Test fun aLongHistoryRestoredTwiceOnANewPhoneHasEveryWorkoutOnce() {
        val day = 86_400_000L
        repeat(120) { FinishedWorkoutStore(app) { it * day + 3_600_000 }.finish(workout("w$it", it * day + 1_000), "운동 $it", 55) }
        val log = WorkoutLogStore(app).load(); val evidence = FinishedWorkoutStore(app).allEvidence(); val history = ExerciseHistoryStore(app).load().all
        assertEquals(120, log.size); assertEquals(120, evidence.size)
        val backup = stores.associateWith { app.getSharedPreferences(it, 0).all.toMap() }
        repeat(2) {
            restore(backup)
            FinishedWorkoutStore(app).replay()
            assertEquals(log, WorkoutLogStore(app).load()); assertEquals(evidence, FinishedWorkoutStore(app).allEvidence()); assertEquals(history, ExerciseHistoryStore(app).load().all)
        }
        // A backup taken between the record and its projections is completed on the new phone.
        restore(backup + mapOf("workout-log" to emptyMap<String, Any>(), "finished-workouts" to backup.getValue("finished-workouts").mapValues { (key, value) ->
            if (key.startsWith("session:")) (value as String).replace("\"projected\":true", "\"projected\":false") else value }))
        assertTrue(FinishedWorkoutStore(app).hasInterrupted())
        FinishedWorkoutStore(app).replay()
        assertEquals(log.toSet(), WorkoutLogStore(app).load().toSet()); assertFalse(FinishedWorkoutStore(app).hasInterrupted())
    }

    @Test fun aWorkoutAcrossMidnightAndATimeZoneChangeIsOneWorkoutOfTheDayItStarted() {
        val zone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"))
            val started = OffsetDateTime.parse("2026-11-30T23:40:00+09:00").toInstant().toEpochMilli()
            val store = SessionStore(app)
            val open = workout("night", started).let { it.copy(exerciseIndex = 4, setIndex = 3, plannedSets = it.plannedSets.dropLast(1) + it.plannedSets.last().copy(completed = false, performedReps = null, repSource = null)) }
            assertTrue(store.saveActive(open))
            val last = open.plannedSets.last()
            store.completeWatchSet(SetCompletionEvent("night", last.exerciseId, last.setIndex, 8, 0, 0, SetRepSource.WATCH, last.setId, last.attemptId), started + 40 * 60_000L).getOrThrow()
            WorkoutTermination(app).stop(nowMs = started + 45 * 60_000L).getOrThrow()
            val log = WorkoutLogStore(app).load().single()
            assertEquals(LocalDate.parse("2026-11-30").toEpochDay(), log.epochDay); assertEquals(40, log.minutes); assertEquals(20, log.sets) // ended with the last set, not its rest or the later stop
            TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
            FinishedWorkoutStore(app).reconcile("night")
            FinishedWorkoutStore(app).editSets("night", mapOf((0 to 0) to RecordSetEdit(reps = 11)))
            assertEquals(LocalDate.parse("2026-11-30").toEpochDay(), WorkoutLogStore(app).load().single().epochDay)
            assertEquals(5, ExerciseHistoryStore(app).load().all.size)
        } finally { TimeZone.setDefault(zone) }
    }
}
