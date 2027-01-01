package dev.kyungmin.watchcoach.phone

import android.health.connect.datatypes.*
import android.health.connect.datatypes.ExerciseSessionType.*
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HealthExportTest {
    private val start = 1_770_000_000_000L
    private val strength = PlannedSetSnapshot(0, "dumbbell_curl", 0, 10, 12.0, true,
        performedReps = 10, workingStartedAtMs = start, completedDurationMs = 30_000)
    private fun snapshot(id: String = "morning", sets: List<PlannedSetSnapshot> = listOf(strength)) =
        WorkoutSnapshot(sessionId = id, routineId = "r", exerciseIndex = 0, setIndex = 0,
            plannedSets = sets, performedReps = emptyMap(), phase = WorkoutPhase.WORKING,
            restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = start,
            pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())

    @Test fun machineTypesUseSavedTimesAndCaloriesWithoutMakingSamplesFromAverages() {
        val types = mapOf(
            CardioSettings(CardioMachine.TREADMILL, speedTenths = 90) to EXERCISE_SESSION_TYPE_RUNNING_TREADMILL,
            CardioSettings(CardioMachine.TREADMILL, speedTenths = 50) to EXERCISE_SESSION_TYPE_WALKING,
            CardioSettings(CardioMachine.INCLINE) to EXERCISE_SESSION_TYPE_WALKING,
            CardioSettings(CardioMachine.STAIRS) to EXERCISE_SESSION_TYPE_STAIR_CLIMBING_MACHINE,
            CardioSettings(CardioMachine.STAIRWELL) to EXERCISE_SESSION_TYPE_STAIR_CLIMBING,
            CardioSettings(CardioMachine.BIKE) to EXERCISE_SESSION_TYPE_BIKING_STATIONARY,
        )
        for ((settings, type) in types) {
            val row = CardioRecord("203530ce-79ce-4687-b3ff-8f2b29e9b381", start, 125_432,
                settings, null, 21, 130)
            val records = healthRecords(FinishedWorkoutStore.Evidence(row.asSnapshot(), "운동", 2, 0,
                start + row.elapsedMs), emptyList(), 21, 1)
            val exercise = records.filterIsInstance<ExerciseSessionRecord>().single()
            assertEquals(type, exercise.exerciseType)
            assertEquals(row.id, exercise.metadata.clientRecordId)
            assertEquals(start, exercise.startTime.toEpochMilli())
            assertEquals(start + row.elapsedMs, exercise.endTime.toEpochMilli())
            assertEquals(21_000.0, records.filterIsInstance<ActiveCaloriesBurnedRecord>().single().energy.inCalories, 0.0)
            assertEquals(2, records.size)
        }
    }

    @Test fun mixedWorkoutSplitsAtCardioAndUsesEachSampleOnce() {
        val row = CardioRecord("203530ce-79ce-4687-b3ff-8f2b29e9b381", start + 60_000, 120_000,
            CardioSettings(CardioMachine.BIKE), null, 32, 125)
        val bike = row.asSnapshot().plannedSets.single().copy(exerciseIndex = 1)
        val last = strength.copy(exerciseIndex = 2, workingStartedAtMs = start + 200_000)
        val evidence = FinishedWorkoutStore.Evidence(snapshot(sets = listOf(strength, bike, last)), "운동", 4, 0, start + 240_000)
        val points = listOf(10_000L, 60_000L, 180_000L, 240_000L).mapIndexed { i, ms ->
            WorkoutHeartPoint(start + ms, 100 + i, "WORKING")
        }
        val records = healthRecords(evidence, points, 56, 2)
        val sessions = records.filterIsInstance<ExerciseSessionRecord>()
        assertEquals(listOf(EXERCISE_SESSION_TYPE_STRENGTH_TRAINING, EXERCISE_SESSION_TYPE_BIKING_STATIONARY,
            EXERCISE_SESSION_TYPE_STRENGTH_TRAINING), sessions.map { it.exerciseType })
        assertEquals(listOf(60_000L, 180_000L, 240_000L), sessions.map { it.endTime.toEpochMilli() - start })
        assertEquals(3, sessions.map { it.metadata.clientRecordId }.distinct().size)
        assertEquals(listOf(100L, 101L, 102L, 103L), records.filterIsInstance<HeartRateRecord>().flatMap { it.samples }.map { it.beatsPerMinute })
        assertEquals(56_000.0, records.filterIsInstance<ActiveCaloriesBurnedRecord>().sumOf { it.energy.inCalories }, 0.0)
        assertTrue(records.all { it.metadata.clientRecordVersion == 2L })
    }

    @Test fun missingMeasurementsStayMissing() {
        val evidence = FinishedWorkoutStore.Evidence(snapshot(), "운동", 1, 0, start + 61_000)
        val record = healthRecords(evidence, emptyList(), null, 1).single() as ExerciseSessionRecord
        assertEquals("morning", record.metadata.clientRecordId)
        assertEquals(start + 61_000, record.endTime.toEpochMilli())
    }

    @Test fun onlyNewFinishesAreQueuedAndAnEditReplacesTheSameSession() {
        val app = RuntimeEnvironment.getApplication()
        val store = FinishedWorkoutStore(app) { start + 60_000 }
        val queue = HealthQueue(app)
        store.finish(snapshot("old"), "기록", 1)
        assertTrue(queue.pending().isEmpty())
        queue.enable(start + 1)
        store.editSets("old", mapOf((0 to 0) to RecordSetEdit(reps = 8)))
        assertTrue(queue.pending().isEmpty())
        assertFalse(queue.mark("old", start))
        assertTrue(queue.mark("morning", start + 60_000))
        val first = queue.pending().getValue("morning")
        assertTrue(queue.mark("morning", null))
        assertTrue(queue.pending().getValue("morning") > first)
        assertEquals(setOf("morning"), queue.pending().keys)
    }
    @Test fun failedWriteRetriesOnlyPendingAndDeleteUsesEverySentKey() = kotlinx.coroutines.runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val queue = HealthQueue(app)
        val store = FinishedWorkoutStore(app) { start + 60_000 }
        store.finish(snapshot(), "운동", 1)
        WorkoutVitalsStore(app).receive("1|morning|1000000|118|0|3|WORKING", start + 5000)
        queue.enable(start + 1)
        assertTrue(queue.mark("morning", start + 60_000))
        val sent = mutableMapOf<String, Long>()
        val writer = object : HealthWriter {
            var fail = true
            override suspend fun insert(records: List<Record>) {
                if (fail) error("Health Connect unavailable")
                records.forEach { sent[it.metadata.clientRecordId!!] = it.metadata.clientRecordVersion }
            }

            override suspend fun delete(keys: Set<String>) {
                keys.forEach { sent.remove(it.substringAfter(':')) }
            }
        }
        val version = queue.pending().getValue("morning")
        assertTrue(runCatching { queue.deliver("morning", version, writer) }.isFailure)
        assertTrue(store.has("morning"))
        assertEquals(mapOf("morning" to version), HealthQueue(app).pending())
        writer.fail = false
        queue.deliver("morning", version, writer)
        assertEquals(mapOf("morning" to version, "morning:heart" to version), sent)
        assertTrue(queue.pending().isEmpty())
        queue.disable()
        store.editSets("morning", mapOf((0 to 0) to RecordSetEdit(reps = 9)))
        queue.enable(start + 65_000)
        assertTrue(queue.mark("morning", null))
        val newer = queue.pending().getValue("morning")
        queue.deliver("morning", newer, writer)
        assertEquals(mapOf("morning" to newer, "morning:heart" to newer), sent)
        queue.disable()
        store.delete("morning")
        assertEquals(setOf("morning"), queue.pending().keys)
        queue.enable(start + 70_000)
        queue.deliver("morning", queue.pending().getValue("morning"), writer)
        assertTrue(sent.isEmpty())
        assertTrue(queue.pending().isEmpty())
    }
}
