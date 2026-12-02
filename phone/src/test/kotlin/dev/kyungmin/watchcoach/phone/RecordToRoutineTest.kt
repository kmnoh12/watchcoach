package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** "기록에서 불러오기" and "이 기록으로 루틴 만들기" both rebuild a routine through [routineExercisesFromSnapshot]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordToRoutineTest {
    private val fallbackIds = mutableListOf<String>()
    private fun fallback(definition: ExerciseDefinition) = newExercise(definition).also { fallbackIds += definition.id }
    private fun newExercise(definition: ExerciseDefinition) = RoutineExercise(definition, mutableListOf(PlannedSet(null, 12)), 120)

    private fun snapshot(vararg sets: PlannedSetSnapshot) = WorkoutSnapshot(
        sessionId = "s", routineId = "routine", exerciseIndex = 0, setIndex = 0, plannedSets = sets.toList(),
        performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
        paused = false, startedAtMs = 1000, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
        lastCompletedSetKey = null, captureStates = emptyMap(),
    )

    private fun set(exerciseId: String, exerciseIndex: Int, setIndex: Int, reps: Int = 8, weight: Double? = 10.0,
                    completed: Boolean = true, setType: String = "NORMAL", rest: Int = 90, equipment: String = "") =
        PlannedSetSnapshot(exerciseIndex, exerciseId, setIndex, reps, weight, completed, setType = setType,
            exerciseRestSeconds = rest, performedReps = reps, equipment = equipment)

    @Test fun completedSetsBecomeSetsInWorkOrderSkippingUnfinished() {
        val dumbbell = WorkoutData.catalog.first { it.id == "dumbbell_curl" }
        val result = routineExercisesFromSnapshot(snapshot(
            set("dumbbell_curl", 1, 1, reps = 6, weight = 15.0),
            set("dumbbell_curl", 1, 0, reps = 10, weight = 10.0, setType = "WARMUP"),
            set("dumbbell_curl", 1, 2, reps = 8, weight = 20.0, completed = false),
            set(dumbbell.id, 0, 0, reps = 9, weight = null, rest = 60),
        ), ::fallback)

        assertEquals(listOf(dumbbell.id, "dumbbell_curl"), result.map { it.exercise.id })
        val warmup = result[1].sets[0]
        assertEquals(10.0, warmup.weightKg)
        assertEquals(10, warmup.targetReps)
        assertEquals(SetType.WARMUP, warmup.setType)
        assertFalse(warmup.completed)
        assertEquals(6, result[1].sets[1].targetReps)
        assertEquals(2, result[1].sets.size)
        assertFalse(result[1].sets.any { it.completed })
        assertEquals(60, result[0].restSeconds)
        assertTrue(fallbackIds.isEmpty())
    }

    @Test fun equipmentChangedSinceTheRecordUsesTheDefaultExercise() {
        val result = routineExercisesFromSnapshot(snapshot(
            newDumbbellSet(equipment = "덤벨 아닌 기구"),
        ), ::fallback)
        assertEquals(listOf("dumbbell_curl"), result.map { it.exercise.id })
        assertEquals(120, result.single().restSeconds)
        assertEquals(listOf("dumbbell_curl"), fallbackIds)
    }

    @Test fun unknownExerciseIdsAreLeftOut() {
        val result = routineExercisesFromSnapshot(snapshot(set("not_in_catalog", 0, 0)), ::fallback)
        assertTrue(result.isEmpty())
    }

    private fun newDumbbellSet(equipment: String) = set("dumbbell_curl", 0, 0, equipment = equipment)
}
