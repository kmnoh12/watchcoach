package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.ExerciseLog
import dev.kyungmin.watchcoach.core.LoggedSet
import dev.kyungmin.watchcoach.core.ProgressionSettings
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.WorkoutPhase
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import org.json.JSONArray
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

    @Test fun addingDumbbellLateralRaiseWithOnlyMachineHistoryBorrowsConvertedTargets() {
        log("machine_lateral_raise", 1, machineSets, "머신")

        val actual = ExerciseDefaults.newExercise(dumbbell, history = history.loadForCarry().all)

        assertEquals(listOf(15.0 to 12, 10.0 to 20, 7.0 to 25, 3.0 to 30, 2.0 to 30), targets(actual))
        assertTrue(actual.sets.all { it.setType == SetType.NORMAL })
    }

    @Test fun ownTargetsWinOverNewerRelatedRecordsIncludingKnownLegacyEquipment() {
        log(dumbbell.id, 1, dumbbellSets, "")
        log(dumbbell.id, 2, machineSets, "머신")
        log("single_arm_dumbbell_lateral_raise", 3, machineSets, "덤벨")
        log("retired_lateral_raise", 4, machineSets, "")

        assertEquals(dumbbellSets, targets(ExerciseDefaults.newExercise(dumbbell, history = history.loadForCarry().all)))
        val routine = routine(listOf(1.0 to 5, 1.0 to 6, 1.0 to 7, 1.0 to 8, 1.0 to 9))
        ProgressionPlanStore(context).prefill(routine).getOrThrow()
        assertEquals(dumbbellSets.map { it.first }, targets(routine.exercises.single()).map { it.first })
    }

    @Test fun oldSubstituteRoundTripCannotKeepNewerMachineTargetsOverOwnDumbbellHistory() {
        log(dumbbell.id, 1, dumbbellSets, dumbbell.equipment)
        val machine = WorkoutData.catalog.single { it.id == "machine_lateral_raise" }
        history.add(ExerciseLog(machine.id, 2, machineSets.map { (kg, reps) ->
            LoggedSet(kg, reps, targetReps = reps, progressionEligible = false)
        }, equipment = machine.equipment))
        val routine = routine(dumbbellSets)
        val store = ProgressionPlanStore(context)
        store.prefill(routine).getOrThrow()

        // The old substitute screen replaced the definition and kept the old sets, including their IDs.
        routine.exercises[0] = routine.exercises.single().copy(exercise = machine)
        store.prefill(routine).getOrThrow()
        assertEquals(machineSets, targets(routine.exercises.single()))
        routine.exercises[0] = routine.exercises.single().copy(exercise = dumbbell)

        val prefs = context.getSharedPreferences("progression-plans", 0)
        val key = "plan:r:0:${dumbbell.id}"
        val saved = JSONObject(prefs.getString(key, null)!!)
        val token = saved.getString("source")
        if (token.startsWith("rules4/")) saved.put("source", "rules3/${token.substringAfter('/')}")
        // An earlier reopen also persisted the foreign values as manual edits against the original dumbbell plan.
        saved.put("manual", JSONArray(List(machineSets.size) { true }))
        saved.put("targets", JSONArray(machineSets.map { (kg, reps) -> JSONObject().put("weight", kg).put("reps", reps) }))
        assertTrue(prefs.edit().putString(key, saved.toString()).commit())
        val library = RoutineLibraryStore(context)
        library.load().getOrThrow()
        library.save(RoutineLibrary(listOf(routine), emptyList())).getOrThrow()

        val restored = library.load().getOrThrow()!!.routines.single()
        store.prefill(restored).getOrThrow()
        assertEquals(dumbbellSets, targets(restored.exercises.single()))

        val stillOnDisk = library.load().getOrThrow()!!.routines.single()
        store.prefill(stillOnDisk).getOrThrow()
        assertEquals(dumbbellSets, targets(stillOnDisk.exercises.single()))

        restored.exercises.single().sets[1].weightKg = 7.0
        store.prefill(restored).getOrThrow()
        assertEquals(listOf(10.0, 7.0, 4.0, 8.0, 4.0), restored.exercises.single().sets.map { it.weightKg })
    }

    @Test fun repairLeavesTheFirstBorrowAloneEvenIfTheSameMachineTargetsWereLoggedAgainLater() {
        log("machine_lateral_raise", 1, machineSets.take(2), "머신")
        val borrowed = listOf(15.0 to 12, 10.0 to 20)
        val routine = routine(borrowed)
        ProgressionSettingsStore(context).save(ProgressionSettings(false)).getOrThrow()
        val store = ProgressionPlanStore(context)

        store.prefill(routine).getOrThrow()
        assertEquals(borrowed, targets(routine.exercises.single()))
        log(dumbbell.id, 2, dumbbellSets, dumbbell.equipment)
        log("machine_lateral_raise", 3, machineSets.take(2), "머신")

        store.prefill(routine).getOrThrow()

        assertEquals(borrowed, targets(routine.exercises.single()))
    }

    @Test fun replacingWithAnUntriedExerciseCanBorrowItsRelatedTargets() {
        val machine = WorkoutData.catalog.single { it.id == "machine_lateral_raise" }
        log(machine.id, 1, machineSets, machine.equipment)
        val routine = routine(listOf(85.0 to 3))
        routine.exercises[0] = routine.exercises.single().copy(exercise = machine)
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            assertTrue(controller.get().substituteRoutineExercise(routine, 0, dumbbell))

            assertEquals(listOf(15.0 to 12, 10.0 to 20, 7.0 to 25, 3.0 to 30, 2.0 to 30), targets(routine.exercises.single()))
        } finally {
            controller.destroy()
        }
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
