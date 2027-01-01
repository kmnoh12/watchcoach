package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProgressionPlanStoreTest {
    private val context get() = RuntimeEnvironment.getApplication()
    @Before fun clear() {
        listOf("progression-plans", "exercise-history", "progression-settings", "progression-increments", "finished-workouts").forEach {
            context.getSharedPreferences(it, 0).edit().clear().commit()
        }
    }
    private fun routine() = WorkoutRoutine("r", "루틴", "", "", mutableListOf(RoutineExercise(
        ExerciseDefinition("bench", "벤치", "", "가슴", "바벨", pattern = "chest_press"),
        mutableListOf(PlannedSet(20.0, 15, setType = SetType.WARMUP, setId = "warm"), PlannedSet(70.0, 8, setId = "work")))))
    private fun completed(routine: WorkoutRoutine, id: String, start: Long = 1000) = WorkoutSnapshot(
        sessionId = id, routineId = routine.id, exerciseIndex = 0, setIndex = 0,
        plannedSets = routine.exercises.flatMapIndexed { ei, item -> item.sets.mapIndexed { si, set ->
            PlannedSetSnapshot(ei, item.exercise.id, si, set.targetReps, set.weightKg, true,
                setType = set.setType.name, performedReps = set.targetReps, repSource = SetRepSource.MANUAL,
                equipment = item.exercise.equipment, pattern = item.exercise.pattern,
                setId = if (ei == 0) "$id-$si" else "$id-$ei-$si", attemptId = "a")
        } }, performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
        paused = false, startedAtMs = start, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
        lastCompletedSetKey = null, captureStates = emptyMap())
    private fun record(r: WorkoutRoutine, id: String = "session", day: Long = 1): WorkoutSnapshot {
        val store = ProgressionPlanStore(context)
        store.prefill(r).getOrThrow()
        val snapshot = completed(r, id, day * 1000)
        store.register(id, r, snapshot.plannedSets.map { it.setId }).getOrThrow()
        store.logs(snapshot, day).forEach { ExerciseHistoryStore(context).add(it) }
        return snapshot
    }
    @Test fun switchingUnitsRecalculatesOnlyTheGeneratedGoal() {
        val units = WorkoutUnitStore(context)
        val r = routine()
        val work = r.exercises.single().sets.last()
        work.targetReps = 10
        val store = ProgressionPlanStore(context)
        try {
            units.saveDefaultUnitIsPounds(false)
            record(r, "first", 1)
            record(r, "second", 2)
            val history = ExerciseHistoryStore(context)
            val original = history.load().all
            store.prefill(r).getOrThrow()
            assertEquals(75.0, work.weightKg)
            units.saveDefaultUnitIsPounds(true)
            store.prefill(r).getOrThrow()
            assertEquals(WeightUnit.LB.toKg(165.0), work.weightKg)
            store.prefill(r, emptySet()).getOrThrow()
            assertEquals(75.0, work.weightKg)
            assertEquals(original, history.load().all)
        } finally {
            units.prefs.edit().clear().commit()
            ExerciseDefaults.poundSteps = false
        }
    }

    @Test fun repeatedOpenAndStoreRecreationNeverApplyTwiceAndManualEditsWin() {
        val r = routine()
        record(r)
        ProgressionPlanStore(context).prefill(r).getOrThrow()
        assertEquals(9, r.exercises[0].sets[1].targetReps)
        ProgressionPlanStore(context).prefill(r).getOrThrow()
        assertEquals(9, r.exercises[0].sets[1].targetReps)
        r.exercises[0].sets[1].targetReps = 4
        ProgressionPlanStore(context).prefill(r).getOrThrow()
        assertEquals(4, r.exercises[0].sets[1].targetReps)
        assertEquals(15, r.exercises[0].sets[0].targetReps)
    }
    @Test fun settingsChangesDoNotOverwriteManualTargetsWithinTheSameEvidence() {
        val r = routine()
        record(r)
        ProgressionPlanStore(context).prefill(r).getOrThrow()
        r.exercises[0].sets[1].targetReps = 4
        ProgressionPlanStore(context).prefill(r).getOrThrow()
        ProgressionSettingsStore(context).save(ProgressionSettings(speed = ProgressionSpeed.FAST)).getOrThrow()
        ProgressionPlanStore(context).prefill(r).getOrThrow()
        assertEquals(4, r.exercises[0].sets[1].targetReps)
        record(r, "next-session", 2)
        ProgressionPlanStore(context).prefill(r).getOrThrow()
        assertEquals(5, r.exercises[0].sets[1].targetReps)
    }
    @Test fun correctionToSameFinishedSessionPreservesManualNextTarget() {
        val r = routine()
        record(r)
        val store = ProgressionPlanStore(context)
        store.prefill(r).getOrThrow()
        r.exercises[0].sets[1].targetReps = 4
        store.prefill(r).getOrThrow()
        val history = ExerciseHistoryStore(context)
        val old = history.load().all.single()
        history.add(old.copy(sets = old.sets.map { it.copy(reps = it.reps + 1) }))
        store.prefill(r).getOrThrow()
        assertEquals(4, r.exercises[0].sets[1].targetReps)
    }
    @Test fun everyCountedSetDrivesTheNextGoalAndAnEstimatedOneDoesNot() {
        val snapshot = record(routine())
        fun eligible(source: SetRepSource) = ProgressionPlanStore(context)
            .logs(snapshot.copy(plannedSets = snapshot.plannedSets.map { it.copy(repSource = source) }), 1).single().sets[1].progressionEligible
        for (source in listOf(SetRepSource.WATCH, SetRepSource.MANUAL, SetRepSource.PHONE_ANALYSIS)) assertTrue(eligible(source))
        assertFalse(eligible(SetRepSource.ESTIMATED))
    }
    @Test fun recoveryUpdatesAnOpenPreviewBeforeStartingTheWorkout() = recoverOpenPreview(false)

    @Test fun recoveryWaitsForTheKeypadAndKeepsTheTypedTarget() = recoverOpenPreview(true)

    private fun recoverOpenPreview(editing: Boolean) {
        val planned = routine()
        val snapshot = record(planned)
        val finished = FinishedWorkoutStore(context)
        finished.finish(snapshot, "루틴", 1)
        val history = ExerciseHistoryStore(context)
        val log = history.load().all.single()
        history.add(log.copy(sets = log.sets.map { it.copy(progressionEligible = false) }))
        val controller = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)
            @Suppress("UNCHECKED_CAST")
            (field("routines") as MutableList<WorkoutRoutine>).add(planned)
            MainActivity::class.java.getDeclaredMethod("showExercisePreview", WorkoutRoutine::class.java, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(activity, planned, 0)
            val work = planned.exercises.single().sets.last()
            assertEquals(8, work.targetReps)
            val actions = field("workoutActions") as dev.kyungmin.watchcoach.phone.ui.WorkoutActions
            if (editing) actions.onEditStarted()
            assertTrue(finished.replay() > 0)
            (field("wearEventHandler") as MainWearEventHandler).onReceive(
                android.content.Intent(PhoneWorkoutService.ACTION_SESSION_CHANGED).putExtra("recordsRecovered", true))
            if (editing) {
                assertEquals(8, work.targetReps)
                actions.onEditValue(0, 1, dev.kyungmin.watchcoach.phone.ui.SetField.REPS, "10")
                assertTrue(actions.onEditFinished())
                assertEquals(10, work.targetReps)
            } else {
                assertEquals(9, work.targetReps)
            }
            ProgressionPlanStore(context).prefill(planned).getOrThrow()
            assertEquals(if (editing) 10 else 9, work.targetReps)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun setsHeldByTheOldRuleAreJudgedAgainOnce() {
        val snapshot = record(routine())
        val finished = FinishedWorkoutStore(context)
        finished.finish(snapshot, "루틴", 1)
        val history = ExerciseHistoryStore(context)
        fun hold() = history.load().all.single().let { log -> history.add(log.copy(sets = log.sets.map { it.copy(progressionEligible = false) })) }
        fun held() = history.load().all.single().sets.any { !it.progressionEligible }
        hold()
        finished.replay()
        assertFalse(held())
        hold()
        finished.replay()
        assertTrue(held())
    }
    @Test fun firstDayAndSwitchOffPreserveInputs() {
        val r = routine()
        ProgressionPlanStore(context).prefill(r).getOrThrow()
        assertEquals(8, r.exercises[0].sets[1].targetReps)
        record(r)
        ProgressionSettingsStore(context).save(ProgressionSettings(false)).getOrThrow()
        ProgressionPlanStore(context).prefill(r).getOrThrow()
        assertEquals(8, r.exercises[0].sets[1].targetReps)
    }
    @Test fun largeJumpTargetsSurviveReopeningAndAdvanceThroughTwentyBeforeRaising() {
        val r = routine()
        r.exercises[0].sets.removeAt(0)
        r.exercises[0].sets[0].weightKg = 10.0
        r.exercises[0].sets[0].targetReps = 10
        ProgressionIncrementStore(context).save("bench", 5.0).getOrThrow()
        for (reps in 10..19) {
            record(r, "s$reps", reps.toLong())
            ProgressionPlanStore(context).prefill(r).getOrThrow()
            assertEquals(10.0, r.exercises[0].sets[0].weightKg!!, 0.0)
            assertEquals(reps + 1, r.exercises[0].sets[0].targetReps)
            ProgressionPlanStore(context).prefill(r).getOrThrow()
            assertEquals(reps + 1, r.exercises[0].sets[0].targetReps)
        }
        record(r, "first-twenty", 20)
        ProgressionPlanStore(context).prefill(r).getOrThrow()
        assertEquals(10.0, r.exercises[0].sets[0].weightKg!!, 0.0)
        record(r, "second-twenty", 21)
        ProgressionPlanStore(context).prefill(r).getOrThrow()
        assertEquals(15.0, r.exercises[0].sets[0].weightKg!!, 0.0)
    }

    @Test fun settingsAndExerciseSpecificIncrementSurviveNewStore() {
        assertEquals(ProgressionSettings(), ProgressionSettingsStore(context).load().getOrThrow())
        ProgressionSettingsStore(context).save(ProgressionSettings(false, ProgressionSpeed.SLOW)).getOrThrow()
        assertEquals(ProgressionSettings(false, ProgressionSpeed.SLOW), ProgressionSettingsStore(context).load().getOrThrow())
        val increments = ProgressionIncrementStore(context)
        assertEquals(IncrementCandidate(5.0, false), increments.candidate("machine", "머신", listOf(20.0, 30.0, 40.0)).getOrThrow())
        increments.save("machine", 5.0).getOrThrow()
        assertEquals(IncrementCandidate(5.0, false, confirmed = true), ProgressionIncrementStore(context).candidate("machine", "머신").getOrThrow())
        assertEquals(IncrementCandidate(5.0, false), increments.candidate("other", "머신").getOrThrow())
        assertTrue(increments.save("machine", -1.0).isFailure)
    }
    @Test fun projectionPreservesTargetsWarmupAndMissingUnfinishedPositions() {
        val r = routine()
        val s = record(r)
        val changed = s.copy(plannedSets = s.plannedSets.mapIndexed { i, set ->
            if (i == 1) set.copy(performedReps = null, completed = false) else set
        })
        val rows = ProgressionPlanStore(context).logs(changed, 1).single().sets
        assertEquals(2, rows.size)
        assertTrue(rows[0].isWarmup)
        assertEquals(15, rows[0].targetReps)
        assertFalse(rows[1].repsEntered)
        assertFalse(rows[1].completed)
        assertEquals(8, rows[1].targetReps)
    }
    @Test fun movingTheWarmupKeepsWorkProgressAndBothExercisePositions() {
        val r = routine()
        record(r)
        r.exercises[0].sets.reverse()
        ProgressionPlanStore(context).prefill(r).getOrThrow()
        assertEquals(9, r.exercises[0].sets[0].targetReps)
        assertEquals(15, r.exercises[0].sets[1].targetReps)
        val history = ExerciseHistoryStore(context)
        val existing = history.load().all.single()
        history.add(existing.copy(exerciseIndex = 1))
        assertEquals(2, history.load().all.size)
    }
    @Test fun finishedStoreProjectsTheCompleteShapeAndManualCorrectionHasPriority() {
        val r = routine()
        val s = record(r)
        val changed = s.copy(plannedSets = s.plannedSets.map { if (it.setIndex == 1) it.copy(performedReps = 7) else it })
        FinishedWorkoutStore(context).finish(changed, "루틴", 1)
        assertEquals(7, ExerciseHistoryStore(context).load().last("bench")!!.sets[1].reps)
        ProgressionPlanStore(context).prefill(r).getOrThrow()
        assertEquals(8, r.exercises[0].sets[1].targetReps)
    }

    @Test fun reorderedSessionDoesNotInheritUpperBoundsByArrayIndex() {
        val r = routine()
        record(r)
        r.exercises[0].sets.reverse()
        val snapshot = completed(r, "reordered", 2000)
        val store = ProgressionPlanStore(context)
        store.register(snapshot.sessionId, r, snapshot.plannedSets.map { it.setId }).getOrThrow()
        val sets = store.logs(snapshot, 2).single().sets
        assertEquals(10, sets[0].upperReps)
        assertEquals(15, sets[1].upperReps)
        assertFalse(sets[0].isWarmup)
        assertTrue(sets[1].isWarmup)
    }

    @Test fun finishedRecordComparisonsRetainTheBestBeyondTheProgressionWindow() {
        val r = routine()
        r.exercises[0].sets.removeAt(0)
        val store = FinishedWorkoutStore(context)
        for (day in 1L..23L) {
            r.exercises[0].sets[0].weightKg = when (day) { 1L -> 100.0; 23L -> 80.0; else -> 70.0 }
            store.finish(completed(r, "s$day", day * 1000), "루틴", 1)
        }
        assertEquals(20, ExerciseHistoryStore(context).load().all.size)
        assertEquals(100.0, store.historyForRecords().heaviestSet("bench")!!.second.weightKg)
        assertTrue(store.recordHits("s23").isEmpty())
    }

    @Test fun movedExerciseUsesLatestHistoryAcrossRoutinesAndPositionsOnlyOnce() {
        val original = routine()
        record(original)
        val history = ExerciseHistoryStore(context)
        val old = history.load().all.single()
        history.add(old.copy(sessionId = "latest", epochDay = 2, startedAtMs = 2000,
            routineId = "another", exerciseIndex = 4, sets = old.sets.map {
                if (it.isWarmup) it else it.copy(weightKg = 80.0, reps = 7, targetReps = 7) }))
        history.add(old.copy(exerciseId = "unrelated", sessionId = "unrelated", epochDay = 3))
        val moved = routine().copy(id = "destination")
        moved.exercises.add(0, RoutineExercise(original.exercises[0].exercise.copy(id = "new"), mutableListOf(PlannedSet(5.0, 3))))
        val store = ProgressionPlanStore(context)
        store.prefill(moved).getOrThrow()
        assertEquals(80.0, moved.exercises[1].sets[1].weightKg!!, 0.0)
        assertEquals(8, moved.exercises[1].sets[1].targetReps)
        assertEquals(3, moved.exercises[0].sets.single().targetReps)
        store.prefill(moved).getOrThrow()
        assertEquals(8, moved.exercises[1].sets[1].targetReps)
    }

    @Test fun removeAndReaddWithFreshSetIdsContinuesThroughTheSavedSlot() {
        val r = routine()
        record(r)
        val store = ProgressionPlanStore(context)
        store.prefill(r).getOrThrow()
        val definition = r.exercises.removeAt(0).exercise
        r.exercises.add(ExerciseDefaults.newExercise(definition, history = ExerciseHistoryStore(context).load().all))
        store.prefill(r).getOrThrow()
        assertEquals(1, r.exercises[0].sets.size)
        assertEquals(70.0, r.exercises[0].sets.single().weightKg!!, 0.0)
        assertEquals(9, r.exercises[0].sets.single().targetReps)
        store.prefill(r).getOrThrow()
        assertEquals(9, r.exercises[0].sets.single().targetReps)
    }

    @Test fun holdProgressionFollowsExerciseAcrossRoutinesAndPositionsOnlyOnce() {
        val definition = WorkoutData.catalog.single { it.id == "plank" }
        val history = ExerciseHistoryStore(context)
        history.add(ExerciseLog("plank", 1, listOf(LoggedSet(null, 0, durationSeconds = 30, targetDurationSeconds = 30)),
            sessionId = "hold", routineId = "other", exerciseIndex = 3))
        val r = WorkoutRoutine("destination", "루틴", "", "", mutableListOf(ExerciseDefaults.newExercise(definition)))
        val store = ProgressionPlanStore(context)
        store.prefill(r).getOrThrow()
        assertEquals(listOf(35, 35, 35), r.exercises.single().sets.map { it.targetDurationSeconds })
        store.prefill(r).getOrThrow()
        assertEquals(listOf(35, 35, 35), r.exercises.single().sets.map { it.targetDurationSeconds })
        history.add(ExerciseLog("side_plank", 2, listOf(LoggedSet(null, 0, durationSeconds = 60, targetDurationSeconds = 30)),
            sessionId = "unrelated", routineId = "other", exerciseIndex = 1))
        store.prefill(r).getOrThrow()
        assertEquals(listOf(35, 35, 35), r.exercises.single().sets.map { it.targetDurationSeconds })
    }

    @Test fun generatedRampKeepsWarmupAndProgressesOnlyTheHeaviestWorkingSetOnce() {
        val definition = WorkoutData.catalog.single { it.id == "flat_bench" }
        // At the default 20 kg, the empty bar floor makes every set equally heavy.
        val profile = WorkoutProfile(gender = "MALE", experience = "ADVANCED", weightKg = 75.0, weightMeasuredOn = "2026-12-27")
        val item = ExerciseDefaults.newExercise(definition, profile)
        val ramp = listOf(30.0, 40.0, 50.0, 60.0)
        val r = WorkoutRoutine("ramp", "루틴", "", "", mutableListOf(item))
        val store = ProgressionPlanStore(context)
        store.prefill(r).getOrThrow()
        assertEquals(listOf(15, 12, 10, 8), item.sets.map { it.targetReps })
        assertEquals(ramp, item.sets.map { it.weightKg })
        record(r)
        val logged = ExerciseHistoryStore(context).load().all.single().sets
        assertEquals(listOf(true, false, false, false), logged.map { it.isWarmup })
        store.prefill(r).getOrThrow()
        assertEquals(listOf(15, 12, 10, 9), item.sets.map { it.targetReps })
        assertEquals(ramp, item.sets.map { it.weightKg })
        store.prefill(r).getOrThrow()
        assertEquals(listOf(15, 12, 10, 9), item.sets.map { it.targetReps })
    }

    @Test fun targetSavedByAnOlderRuleIsRecomputedWithoutNewEvidence() {
        val ex = WorkoutData.catalog.first { it.id == "single_arm_cable_external_rotation" }
        val r = WorkoutRoutine("r", "루틴", "", "", mutableListOf(RoutineExercise(ex,
            mutableListOf(PlannedSet(5.0, 20, setId = "a"), PlannedSet(5.0, 20, setId = "b")))))
        record(r, "one", 1)
        record(r, "two", 2)
        ProgressionPlanStore(context).prefill(r).getOrThrow()
        // An older build (before the shoulder guard) jumped to 10 kg x 14 and saved it under the same evidence.
        val prefs = context.getSharedPreferences("progression-plans", 0)
        val key = "plan:r:0:${ex.id}"
        val saved = org.json.JSONObject(prefs.getString(key, null)!!)
        saved.put("source", saved.getString("source").substringAfter('/'))
        saved.put("targets", org.json.JSONArray(List(2) { org.json.JSONObject().put("weight", 10.0).put("reps", 14) }))
        prefs.edit().putString(key, saved.toString()).commit()
        r.exercises[0].sets.forEach { it.weightKg = 10.0; it.targetReps = 14 }
        ProgressionPlanStore(context).prefill(r).getOrThrow()
        assertEquals(listOf(5.0, 5.0), r.exercises[0].sets.map { it.weightKg })
        assertEquals(listOf(20, 20), r.exercises[0].sets.map { it.targetReps })
    }

    /** #41: the default seated row (50x12, 60x10, 68x10), a set added that day and "루틴 저장" left on. */
    private fun seatedRowAfterAddedSetDay(): WorkoutRoutine {
        val base = WorkoutData.defaultRoutines().single { it.id == "back_biceps" }
        val r = base.copy(exercises = mutableListOf(base.exercises.single { it.exercise.id == "seated_row" }))
        val store = ProgressionPlanStore(context)
        store.prefill(r).getOrThrow()
        assertEquals(listOf(50.0, 60.0, 68.0), r.exercises[0].sets.map { it.weightKg })
        // The day starts from the routine's three sets, the lifter adds a fourth and lifts lighter than planned.
        val day = r.copy(exercises = r.exercises.map { item -> item.copy(sets = item.sets.map { it.copy() }.toMutableList()) }.toMutableList())
        day.exercises[0].sets.add(PlannedSet(60.0, 8, setId = "added-that-day"))
        listOf(40.0 to 12, 40.0 to 12, 50.0 to 10, 60.0 to 8).forEachIndexed { i, (kg, reps) ->
            day.exercises[0].sets[i].weightKg = kg; day.exercises[0].sets[i].targetReps = reps }
        val snapshot = completed(day, "row-day", 1000)
        // Registered at start: only the three routine sets have a saved position.
        store.register("row-day", r, snapshot.plannedSets.take(3).map { it.setId }).getOrThrow()
        store.logs(snapshot, 1).forEach { ExerciseHistoryStore(context).add(it) }
        val last = ExerciseHistoryStore(context).load().all.single().sets
        assertEquals(listOf(40.0, 40.0, 50.0, 60.0), last.map { it.weightKg })
        assertEquals(listOf(12, 12, 10, 8), last.map { it.reps })
        // "루틴 저장" carries the day's shape (the fourth set) back; weights stay for progression to set.
        val carried = RoutineDayStructure.carried(r.exercises, day.exercises)!!
        r.exercises.clear(); r.exercises.addAll(carried)
        assertEquals(listOf(50.0, 60.0, 68.0, 60.0), r.exercises[0].sets.map { it.weightKg })
        return r
    }

    @Test fun planFollowsLastTimeAfterTheDayAddedASet() {
        val r = seatedRowAfterAddedSetDay()
        val store = ProgressionPlanStore(context)
        store.prefill(r).getOrThrow()
        // Last time 40x12, 40x12, 50x10, 60x8: same weights, one more rep on the top set. Never the old 50/60/68.
        assertEquals(listOf(40.0, 40.0, 50.0, 60.0), r.exercises[0].sets.map { it.weightKg })
        assertEquals(listOf(12, 12, 10, 9), r.exercises[0].sets.map { it.targetReps })
        store.prefill(r).getOrThrow()
        assertEquals(listOf(12, 12, 10, 9), r.exercises[0].sets.map { it.targetReps })
        // A hand edit after that still wins.
        r.exercises[0].sets[2].weightKg = 55.0
        store.prefill(r).getOrThrow()
        assertEquals(listOf(40.0, 40.0, 55.0, 60.0), r.exercises[0].sets.map { it.weightKg })
    }

    @Test fun staleSeatedRowIsRebuiltByWorkOrderAndManualEditsSurviveAnAddedWarmup() {
        val r = routine()
        val stale = listOf(40.0 to 12, 50.0 to 10, 50.0 to 10, 60.0 to 9, 68.0 to 7)
        val rows = stale.mapIndexed { i, (kg, reps) -> PlannedSet(kg, reps, setId = "s$i") }.toMutableList()
        val exercise = WorkoutData.catalog.single { it.id == "seated_row" }
        r.exercises[0] = RoutineExercise(exercise, rows)
        val store = ProgressionPlanStore(context)
        val actual = listOf(50.0 to 10, 50.0 to 10, 60.0 to 9, 68.0 to 7, 68.0 to 7)
        val log = ExerciseLog(exercise.id, 1, actual.mapIndexed { i, (kg, reps) ->
            LoggedSet(kg, reps, reps, positionKey = if (i == 4) "" else "s${i + 1}:NORMAL:노멀")
        }, "row-day", equipment = exercise.equipment)
        ExerciseHistoryStore(context).add(log)
        store.prefill(r).getOrThrow()
        val prefs = context.getSharedPreferences("progression-plans", 0)
        val key = "plan:r:0:seated_row"
        val saved = org.json.JSONObject(prefs.getString(key, null)!!)
        saved.put("source", "rules6/" + saved.getString("source").substringAfter('/'))
        saved.put("targets", org.json.JSONArray(stale.map { (kg, reps) ->
            org.json.JSONObject().put("weight", kg).put("reps", reps)
        }))
        prefs.edit().putString(key, saved.toString()).commit()
        stale.forEachIndexed { i, (kg, reps) -> rows[i].weightKg = kg; rows[i].targetReps = reps }
        store.prefill(r).getOrThrow()
        val expected = listOf(50.0 to 10, 50.0 to 10, 60.0 to 9, 68.0 to 8, 68.0 to 7)
        assertEquals(expected, rows.map { it.weightKg to it.targetReps })
        rows[2].targetReps = 6
        rows.add(0, PlannedSet(40.0, 12, setType = SetType.WARMUP))
        repeat(2) { store.prefill(r).getOrThrow() }
        assertEquals(listOf(40.0 to 12, 50.0 to 10, 50.0 to 10, 60.0 to 6, 68.0 to 8, 68.0 to 7),
            rows.map { it.weightKg to it.targetReps })
        val preview = ActiveWorkoutUiPresenter.buildWorkoutModel(
            context, MainActivity.ActiveWorkout(routine = r, exerciseIndex = 0), false, 0, 0, 0,
            ExerciseHistoryStore(context).loadForCarry(), null, null, null,
        )
        assertEquals(listOf(null, "50×10", "50×10", "60×9", "68×7", "68×7"),
            preview.exercises.single().sets.map { it.previous })
    }

    @Test fun stalePlanAlreadySavedByTheOlderRuleIsReplacedFromLastTime() {
        val r = seatedRowAfterAddedSetDay()
        val store = ProgressionPlanStore(context)
        store.prefill(r).getOrThrow()
        // What phones already hold: the older rule kept 50/60/68/60 and saved it against the latest record.
        val prefs = context.getSharedPreferences("progression-plans", 0)
        val key = "plan:${r.id}:0:seated_row"
        val saved = org.json.JSONObject(prefs.getString(key, null)!!)
        val stale = listOf(50.0 to 12, 60.0 to 10, 68.0 to 10, 60.0 to 8)
        saved.put("source", "rules4/${saved.getString("source").substringAfter('/')}")
        saved.put("manual", org.json.JSONArray(List(4) { false }))
        saved.put("targets", org.json.JSONArray(stale.map { (kg, reps) -> org.json.JSONObject().put("weight", kg).put("reps", reps) }))
        prefs.edit().putString(key, saved.toString()).commit()
        stale.forEachIndexed { i, (kg, reps) -> r.exercises[0].sets[i].weightKg = kg; r.exercises[0].sets[i].targetReps = reps }
        store.prefill(r).getOrThrow()
        assertEquals(listOf(40.0, 40.0, 50.0, 60.0), r.exercises[0].sets.map { it.weightKg })
        assertEquals(listOf(12, 12, 10, 9), r.exercises[0].sets.map { it.targetReps })
    }

    @Test fun aDropAddedForOneDayDoesNotHideTheMissedTopSetInTheSavedRoutine() {
        val r = routine()
        val rows = r.exercises.single().sets
        rows.add(1, PlannedSet(60.0, 10, setId = "lighter"))
        rows.last().targetReps = 10
        val store = ProgressionPlanStore(context)
        store.prefill(r).getOrThrow()
        val start = completed(r, "day")
        store.register("day", r, start.plannedSets.map { it.setId }).getOrThrow()
        val day = start.copy(plannedSets = start.plannedSets.mapIndexed { i, set ->
            set.copy(performedReps = listOf(15, 9, 6)[i])
        }.map { if (it.setIndex == 2) it.copy(setIndex = 3) else it } +
            start.plannedSets.last().copy(setId = "extra", setIndex = 2, weightKg = 40.0,
            targetReps = 12, performedReps = 12, setType = "DROP"))
        ExerciseHistoryStore(context).addAll(store.logs(day, 1))
        repeat(2) { store.prefill(r).getOrThrow() }
        val preview = ActiveWorkoutUiPresenter.buildWorkoutModel(
            context, MainActivity.ActiveWorkout(routine = r, exerciseIndex = 0), false, 0, 0, 0,
            ExerciseHistoryStore(context).loadForCarry(), null, null, null,
        )
        assertEquals(listOf(15, 9, 7), preview.exercises.single().sets.map { it.reps })
        assertEquals(listOf("20×15", "60×9", "70×6"), preview.exercises.single().sets.map { it.previous })
    }

    @Test fun replacingOneSetWithADropDoesNotMoveTheRetryToAnotherSlot() {
        val r = routine()
        val rows = r.exercises.single().sets
        rows.add(1, PlannedSet(60.0, 10, setId = "lighter"))
        val store = ProgressionPlanStore(context)
        store.prefill(r).getOrThrow()
        val start = completed(r, "day")
        store.register("day", r, start.plannedSets.map { it.setId }).getOrThrow()
        val top = start.plannedSets.last().copy(setIndex = 1, performedReps = 6)
        val drop = top.copy(setId = "extra", setIndex = 2, weightKg = 40.0,
            targetReps = 12, performedReps = 12, setType = "DROP")
        val day = start.copy(plannedSets = listOf(start.plannedSets.first(), top, drop))
        val history = ExerciseHistoryStore(context)
        history.addAll(store.logs(day, 1))
        repeat(2) { store.prefill(r).getOrThrow() }
        val preview = ActiveWorkoutUiPresenter.buildWorkoutModel(
            context, MainActivity.ActiveWorkout(routine = r, exerciseIndex = 0), false, 0, 0, 0,
            history.loadForCarry(), null, null, null,
        )
        val sets = preview.exercises.single().sets
        assertEquals(listOf(20.0, 60.0, 70.0), rows.map { it.weightKg })
        assertEquals(listOf(15, 10, 7), sets.map { it.reps })
        assertEquals(listOf("20×15", null, "70×6"), sets.map { it.previous })
    }

    @Test fun repeatedExerciseUsesItsOwnPositionForTheRetryAndThePreviousSet() {
        val r = routine()
        r.exercises.add(routine().exercises.single().let { item ->
            item.copy(sets = item.sets.map { it.copy(setId = "second-${it.setId}") }.toMutableList())
        })
        val store = ProgressionPlanStore(context)
        store.prefill(r).getOrThrow()
        val session = completed(r, "day")
        val snapshot = session.copy(plannedSets = session.plannedSets.mapIndexed { i, row ->
            row.copy(performedReps = listOf(15, 6, 15, 4)[i])
        })
        store.register("day", r, snapshot.plannedSets.map { it.setId }).getOrThrow()
        val history = ExerciseHistoryStore(context)
        history.addAll(store.logs(snapshot, 1))
        repeat(2) { store.prefill(r).getOrThrow() }
        assertEquals(listOf(6, 4), r.exercises.indices.map { index ->
            history.loadForCarry().lastDone("bench", r.id, index, "바벨")!!.sets.last().reps
        })
        assertEquals(listOf(7, 5), r.exercises.map { it.sets.last().targetReps })
    }

    @Test fun resultGoalMatchesTheNextPlanAfterExceedingTheRepCeiling() {
        val r = routine()
        r.exercises[0].sets.removeAt(0)
        val store = ProgressionPlanStore(context)
        val history = ExerciseHistoryStore(context)
        var goal = ""
        for (day in 1L..2L) {
            store.prefill(r).getOrThrow()
            val start = completed(r, "s$day", day * 1000)
            store.register("s$day", r, start.plannedSets.map { it.setId }).getOrThrow()
            val snapshot = start.copy(plannedSets = start.plannedSets.map { it.copy(performedReps = 13) })
            val logs = store.logs(snapshot, day)
            goal = dev.kyungmin.watchcoach.phone.ui.resultNextGoals(context, snapshot, logs, history.load().all,
                ProgressionSettings(), emptyMap()).single().target
            history.addAll(logs)
        }
        store.prefill(r).getOrThrow()
        val next = r.exercises[0].sets.single()
        assertEquals(75.0 to 11, next.weightKg to next.targetReps)
        assertEquals(context.getString(R.string.result_weight_reps, "75kg", "11"), goal)
    }

    @Test fun skippingTheSecondEntryOfARepeatedExerciseDoesNotCopyTheFirstEntrysWeight() {
        val r = routine()
        r.exercises[0].sets.removeAt(0)
        r.exercises.add(r.exercises[0].copy(sets = mutableListOf(PlannedSet(50.0, 8, setId = "light"))))
        record(r, "both", 1)
        val store = ProgressionPlanStore(context)
        store.prefill(r).getOrThrow()
        val start = completed(r, "one", 2000)
        store.register("one", r, start.plannedSets.map { it.setId }).getOrThrow()
        val snapshot = start.copy(plannedSets = start.plannedSets.map {
            if (it.exerciseIndex == 1) it.copy(completed = false, performedReps = null) else it })
        val history = ExerciseHistoryStore(context)
        history.addAll(store.logs(snapshot, 2).filter { log -> log.sets.any { it.completed } })
        repeat(2) { store.prefill(r).getOrThrow() }
        assertEquals(listOf(70.0 to 10, 50.0 to 9), r.exercises.map { it.sets.single().let { set -> set.weightKg to set.targetReps } })
        val preview = ActiveWorkoutUiPresenter.buildWorkoutModel(
            context, MainActivity.ActiveWorkout(routine = r, exerciseIndex = 0), false, 0, 0, 0,
            history.loadForCarry(), null, null, null,
        )
        assertEquals(listOf("70×9", "50×8"), preview.exercises.map { it.sets.single().previous })
    }

    @Test fun platesAndKettlebellsRaiseByTheirOwnStep() {
        val units = WorkoutUnitStore(context)
        fun raise(id: String, weight: Double, pounds: Boolean): Double {
            clear()
            units.saveDefaultUnitIsPounds(pounds)
            val unit = if (pounds) WeightUnit.LB else WeightUnit.KG
            val r = routine()
            r.exercises[0] = RoutineExercise(WorkoutData.catalog.single { it.id == id }, mutableListOf(PlannedSet(unit.toKg(weight), 10, setId = "work")))
            record(r, "one", 1)
            record(r, "two", 2)
            ProgressionPlanStore(context).prefill(r).getOrThrow()
            return unit.fromKg(r.exercises[0].sets.single().weightKg!!)
        }
        try {
            for ((id, from, to) in listOf(Triple("weighted_pull_up", 10.0, 12.5), Triple("weighted_dip", 20.0, 22.5), Triple("goblet_squat", 28.0, 32.0),
                Triple("kettlebell_swing", 32.0, 36.0), Triple("trap_bar_deadlift", 100.0, 105.0))) assertEquals(id, to, raise(id, from, false), 1e-6)
            for ((id, from, to) in listOf(Triple("weighted_pull_up", 25.0, 30.0), Triple("weighted_dip", 45.0, 50.0), Triple("goblet_squat", 80.0, 90.0),
                Triple("trap_bar_deadlift", 225.0, 235.0))) assertEquals(id, to, raise(id, from, true), 1e-6)
        } finally {
            units.prefs.edit().clear().commit()
            ExerciseDefaults.poundSteps = false
        }
    }

    private fun machine(weight: Double, reps: Int) = routine().also { r ->
        r.exercises[0] = RoutineExercise(WorkoutData.catalog.single { it.id == "flat_machine_bench_press" }, mutableListOf(PlannedSet(weight, reps, setId = "work")))
    }

    @Test fun theTwentyRepCeilingEndsWithTheBigStepAndRepsNeverDropWithoutMoreWeight() {
        val r = machine(20.0, 10)
        val path = mutableListOf<Pair<Double, Int>>()
        for (day in 1L..40L) {
            record(r, "s$day", day)
            ProgressionPlanStore(context).prefill(r).getOrThrow()
            path += r.exercises[0].sets.single().let { it.weightKg!! to it.targetReps }
        }
        path.zipWithNext().forEach { (a, b) -> assertTrue("$a -> $b", b.first > a.first || (b.first == a.first && b.second >= a.second)) }
        assertTrue(path.filter { it.first >= 50.0 }.toString(), path.filter { it.first >= 50.0 }.let { rows -> rows.isNotEmpty() && rows.all { it.second <= 10 } })
        // 35 kg takes a 5 kg step within 15%: two sessions there are enough.
        assertEquals(listOf(35.0 to 17, 35.0 to 17, 40.0 to 14), path.dropWhile { it.first < 35.0 }.take(3))
    }

    @Test fun aSavedTwentyRepCeilingFromAnOlderRuleIsDropped() {
        val r = machine(40.0, 10)
        record(r, "one", 1)
        val row = r.exercises[0].sets.single()
        row.targetReps = 17
        record(r, "two", 2)
        val prefs = context.getSharedPreferences("progression-plans", 0)
        val saved = org.json.JSONObject(prefs.getString("plan:r:0:flat_machine_bench_press", null)!!)
        saved.put("source", "rules10/" + saved.getString("source").substringAfter('/'))
            .put("upper", org.json.JSONArray(listOf(20))).put("manual", org.json.JSONArray(listOf(false)))
        prefs.edit().putString("plan:r:0:flat_machine_bench_press", saved.toString()).commit()
        ProgressionPlanStore(context).prefill(r).getOrThrow()
        assertEquals(45.0 to 15, row.weightKg to row.targetReps)
    }

    @Test fun aOneOffSetCountGivesTheSameGoalOnTheResultAndInTheNextPlan() {
        fun check(day: (List<PlannedSetSnapshot>) -> List<PlannedSetSnapshot>) {
            clear()
            val r = routine()
            r.exercises[0].sets[0] = PlannedSet(70.0, 8, setId = "first")
            r.exercises[0].sets.add(PlannedSet(70.0, 8, setId = "third"))
            RoutineLibraryStore(context).also { it.load() }.save(RoutineLibrary(listOf(r), emptyList())).getOrThrow()
            val store = ProgressionPlanStore(context)
            store.prefill(r).getOrThrow()
            val start = completed(r, "day")
            store.register("day", r, start.plannedSets.map { it.setId }).getOrThrow()
            // Ended from the watch: the record is kept, the routine keeps its own sets.
            FinishedWorkoutStore(context).finish(start.copy(plannedSets = day(start.plannedSets)), "루틴", 1)
            store.prefill(r).getOrThrow()
            assertEquals(listOf(9, 8, 8), r.exercises[0].sets.map { it.targetReps })
            val goal = dev.kyungmin.watchcoach.phone.ui.loadResultPresentation(context, "day").nextGoals.single()
            assertEquals(context.getString(R.string.result_weight_reps, "70kg", "9"), goal.target)
        }
        check { it + it.last().copy(setIndex = 3, setId = "extra") }
        check { it.dropLast(1) }
        check { it }
    }

    @Test fun aResultLeftOutOfTheRoutineShowsNoNextGoal() {
        val r = routine()
        val snapshot = record(r)
        FinishedWorkoutStore(context).finish(snapshot, "루틴", 1)
        fun goals() = dev.kyungmin.watchcoach.phone.ui.loadResultPresentation(context, snapshot.sessionId).nextGoals
        assertEquals(1, goals().size)
        try {
            CarryOverStore(context).setCarry(snapshot.sessionId, false)
            assertTrue(goals().isEmpty())
        } finally { CarryOverStore(context).setCarry(snapshot.sessionId, true) }
    }
}
