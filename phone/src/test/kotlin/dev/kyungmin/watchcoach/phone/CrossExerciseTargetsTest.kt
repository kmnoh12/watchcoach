package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.ExerciseLog
import dev.kyungmin.watchcoach.core.LoggedSet
import dev.kyungmin.watchcoach.core.ProgressionSettings
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.WorkoutPhase
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrossExerciseTargetsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val history get() = ExerciseHistoryStore(context)
    private val dumbbell get() = WorkoutData.catalog.single { it.id == "dumbbell_lateral_raise" }
    private val machineSets = listOf(45.0 to 12, 30.0 to 20, 20.0 to 25, 10.0 to 30, 5.0 to 30)
    private val dumbbellSets = listOf(10.0 to 15, 6.0 to 20, 4.0 to 30, 8.0 to 10, 4.0 to 15)

    private fun log(id: String, day: Long, sets: List<Pair<Double, Int>>, equipment: String) =
        history.add(ExerciseLog(id, day, sets.map { (kg, reps) -> LoggedSet(kg, reps) }, equipment = equipment))

    private fun routine(sets: List<Pair<Double, Int>>) =
        WorkoutRoutine("r", "루틴", "", "", mutableListOf(RoutineExercise(dumbbell,
            sets.mapTo(mutableListOf()) { (kg, reps) -> PlannedSet(kg, reps) })))

    private fun targets(item: RoutineExercise) = item.sets.map { it.weightKg to it.targetReps }

    @Test fun addingDumbbellLateralRaiseWithOnlyMachineHistoryUsesStartingTargets() {
        log("machine_lateral_raise", 1, machineSets, "머신")

        val expected = ExerciseDefaults.newExercise(dumbbell)
        val actual = ExerciseDefaults.newExercise(dumbbell, history = history.loadForCarry().all)

        assertEquals(targets(expected), targets(actual))
        assertEquals(expected.sets.map { it.setType }, actual.sets.map { it.setType })
    }

    @Test fun onlyTheSameIdAndEquipmentSeedTargetsIncludingKnownLegacyEquipment() {
        log(dumbbell.id, 1, dumbbellSets, "")
        log(dumbbell.id, 2, machineSets, "머신")
        log("single_arm_dumbbell_lateral_raise", 3, machineSets, "덤벨")
        log("retired_lateral_raise", 4, machineSets, "")

        assertEquals(dumbbellSets, targets(ExerciseDefaults.newExercise(dumbbell, history = history.loadForCarry().all)))
        val routine = routine(listOf(1.0 to 5, 1.0 to 6, 1.0 to 7, 1.0 to 8, 1.0 to 9))
        ProgressionPlanStore(context).prefill(routine).getOrThrow()
        assertEquals(dumbbellSets.map { it.first }, targets(routine.exercises.single()).map { it.first })
    }

    @Test fun savedMachineTargetsRecoverOwnDumbbellTargetsAndLaterManualEditsStay() {
        val routine = routine(machineSets)
        val store = ProgressionPlanStore(context)
        store.prefill(routine).getOrThrow()
        val prefs = context.getSharedPreferences("progression-plans", 0)
        val key = "plan:r:0:${dumbbell.id}"
        val saved = JSONObject(prefs.getString(key, null)!!)
        saved.put("source", "rules2/${saved.getString("source").substringAfter('/')}")
        prefs.edit().putString(key, saved.toString()).commit()
        log(dumbbell.id, 1, dumbbellSets, "덤벨")
        log("machine_lateral_raise", 2, machineSets, "머신")
        val library = RoutineLibraryStore(context)
        library.load().getOrThrow()
        library.save(RoutineLibrary(listOf(routine), emptyList())).getOrThrow()

        val restored = library.load().getOrThrow()!!.routines.single()
        store.prefill(restored).getOrThrow()
        assertEquals(dumbbellSets, targets(restored.exercises.single()))
        val stillOnDisk = library.load().getOrThrow()!!.routines.single()
        store.prefill(stillOnDisk).getOrThrow()
        assertEquals(dumbbellSets, targets(stillOnDisk.exercises.single()))

        val item = restored.exercises.single()
        item.sets[1].weightKg = 7.0
        store.prefill(restored).getOrThrow()
        assertEquals(listOf(10.0, 7.0, 4.0, 8.0, 4.0), item.sets.map { it.weightKg })
        assertEquals(dumbbellSets.map { it.second }, item.sets.map { it.targetReps })
    }

    @Test fun savedConvertedMachineTargetsFallBackToDefaultEvenWithProgressionDisabled() {
        log("machine_lateral_raise", 1, machineSets.take(2), "머신")
        val routine = routine(listOf(15.0 to 12, 10.0 to 20))
        ProgressionSettingsStore(context).save(ProgressionSettings(false)).getOrThrow()

        ProgressionPlanStore(context).prefill(routine).getOrThrow()

        assertEquals(targets(ExerciseDefaults.newExercise(dumbbell)), targets(routine.exercises.single()))
        assertEquals(SetType.WARMUP, routine.exercises.single().sets.first().setType)
    }

    @Test fun replacingAnActiveMachineExercisePersistsOnlyTheDumbbellTargets() {
        log(dumbbell.id, 1, dumbbellSets, dumbbell.equipment)
        val machine = WorkoutData.catalog.single { it.id == "machine_lateral_raise" }
        val source = machineSets.mapIndexed { index, (kg, reps) ->
            PlannedSetSnapshot(0, machine.id, index, reps, kg, false, exerciseName = machine.name,
                equipment = machine.equipment, setId = "machine-$index", attemptId = "attempt-$index")
        }
        val snapshot = WorkoutSnapshot(
            sessionId = "swap", routineId = "r", exerciseIndex = 0, setIndex = 0,
            plannedSets = source, performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0,
            pausedRestRemainingMs = 0, paused = false, startedAtMs = 1, pausedSinceMs = 0, totalPausedMs = 0,
            lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap(),
        )
        val store = SessionStore(context)
        store.loadActive().getOrThrow()
        assertTrue(store.saveActive(snapshot))
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            val activity = controller.get()
            val active = activity.javaClass.getDeclaredField("activeWorkout").apply { isAccessible = true }.get(activity)!!
            val routine = active.javaClass.getDeclaredField("routine").apply { isAccessible = true }.get(active) as WorkoutRoutine

            assertTrue(activity.substituteRoutineExercise(routine, 0, dumbbell))

            val saved = store.loadActive().getOrThrow()!!.plannedSets
            assertEquals(dumbbellSets, saved.map { it.weightKg to it.targetReps })
            assertTrue(saved.all { it.exerciseId == dumbbell.id && it.equipment == dumbbell.equipment &&
                it.identityRequired && source.none { old -> old.setId == it.setId } })
        } finally {
            controller.destroy()
        }
    }

    @Test fun openingAnEmptyExerciseTwiceDoesNotInventSets() {
        val routine = routine(emptyList())
        val store = ProgressionPlanStore(context)

        repeat(2) { store.prefill(routine).getOrThrow() }

        assertTrue(routine.exercises.single().sets.isEmpty())
    }

    @Test fun matchingOwnEvidenceProtectsManuallyChosenTargetsFromRepair() {
        log(dumbbell.id, 1, dumbbellSets, "덤벨")
        log("machine_lateral_raise", 2, dumbbellSets, "머신")
        val routine = routine(dumbbellSets)
        ProgressionSettingsStore(context).save(ProgressionSettings(false)).getOrThrow()

        ProgressionPlanStore(context).prefill(routine).getOrThrow()

        assertEquals(dumbbellSets, targets(routine.exercises.single()))
    }
}
