package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.ui.WorkoutActions
import dev.kyungmin.watchcoach.phone.ui.WorkoutUiModel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** A grouped workout through the real store, watch commands and screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SupersetSessionTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val a = "dumbbell_curl"; private val b = "cable_pushdown"; private val c = "lat_pull_down"
    private var now = 1_000_000L
    private val sent = mutableListOf<List<String>>()
    private fun controller() = PhoneSessionController(SessionStore(app)) { path, payload -> if (path == WearSync.PATH_COMMAND) sent += WearSync.parse(payload) }
    private fun stored() = SessionStore(app).loadActive().getOrThrow()!!

    private fun set(exercise: Int, id: String, index: Int, group: String?) = PlannedSetSnapshot(exercise, id, index, 10, 20.0, false,
        exerciseName = WorkoutData.catalog.first { it.id == id }.name, equipment = WorkoutData.catalog.first { it.id == id }.equipment,
        restSeconds = 90, exerciseRestSeconds = 90, setId = "$id-$index", attemptId = "try-$id-$index", identityRequired = true,
        superset = group, unilateral = UnilateralExercises.initial(id))

    private fun seed(vararg exercises: Pair<String, String?>, sets: Int = 2, startedAt: Long = 1): WorkoutSnapshot {
        val snapshot = WorkoutSnapshot(sessionId = "phone-superset", routineId = "routine", exerciseIndex = 0, setIndex = 0,
            plannedSets = exercises.flatMapIndexed { e, (id, group) -> List(sets) { set(e, id, it, group) } }, performedReps = emptyMap(),
            phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = startedAt, pausedSinceMs = 0,
            totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())
        val store = SessionStore(app); store.loadActive()
        check(store.saveActive(snapshot))
        return snapshot
    }

    private fun watchCompletes(id: String, index: Int, reps: Int = 10) = controller().receiveCompletion(WearSync.liveState("phone-superset", id, id, index,
        reps, 10, 20.0, 100, "SET_COMPLETE", false, completionId = "done-$id-$index", setId = "$id-$index", attemptId = "try-$id-$index"), now).getOrThrow()

    /** Last command as "type set rest". */
    private fun last() = sent.last().let { "${it[1]} ${it.getOrNull(13)} ${it.getOrNull(8)}" }

    @Test fun watchSetsAlternateWithAShortMoveAndARoundRest() {
        seed(a to "s1", b to "s1", c to null)
        val expected = listOf(Triple(a, 0, "REST $b-0 10"), Triple(b, 0, "REST $a-1 90"), Triple(a, 1, "REST $b-1 10"), Triple(b, 1, "REST $c-0 90"))
        for ((id, index, rest) in expected) {
            watchCompletes(id, index)
            assertEquals(rest, last())
            val seconds = rest.substringAfterLast(' ').toLong()
            assertEquals(now + seconds * 1000, stored().restEndAtMs)
            assertNull("The rest is not over yet", controller().advanceRest(now + seconds * 1000 - 1).getOrThrow())
            // The app is killed and reopened during every rest: the store alone must know what comes next.
            now += seconds * 1000
            assertNotNull(controller().advanceRest(now).getOrThrow())
            assertEquals("SET ${rest.split(' ')[1]}", last().substringBeforeLast(' '))
            assertEquals(rest.split(' ')[1], WorkoutSessionReducer.nextPendingSet(stored())!!.setId)
        }
        // The command for a set already carries the rest that will follow it, so the watch's own estimate is right too.
        assertEquals("90", sent.last()[8])
    }

    @Test fun aLateWatchResultForTheSetThePhoneCheckedDoesNotDisturbTheNextExercise() {
        seed(a to "s1", b to "s1")
        val store = SessionStore(app)
        store.completeChecked(ManualSetCommand("check", "phone-superset", a, 0, "$a-0", "try-$a-0", 10, 0, ManualSetOperation.COMPLETE), now).getOrThrow()
        assertEquals(now + 10_000, stored().restEndAtMs)
        controller().advanceRest(now + 10_000).getOrThrow()
        watchCompletes(a, 0, reps = 9)
        val after = stored()
        assertEquals("The checked count stays", 10, after.plannedSets[0].performedReps)
        assertEquals("$b-0", WorkoutSessionReducer.nextPendingSet(after)!!.setId)
        assertEquals(WorkoutPhase.WORKING, after.phase)
    }

    @Test fun setEditsDuringTheMoveKeepTheOrderAndTellTheWatchWhenTheNextSetChanges() {
        seed(a to "s1", b to "s1")
        watchCompletes(a, 0)
        val added = controller().editPlan(::stored, PhonePlanEdit.AddSet(0)).getOrThrow().snapshot
        assertTrue(added.plannedSets.all { it.superset == "s1" })
        assertEquals("$b-0", WorkoutSessionReducer.nextPendingSet(added)!!.setId)
        val removed = controller().editPlan(::stored, PhonePlanEdit.RemoveSet(1, 0)).getOrThrow().snapshot
        assertEquals("$b-1", WorkoutSessionReducer.nextPendingSet(removed)!!.setId)
        assertTrue(removed.restRev > added.restRev)
        assertEquals("SYNC $b-1 10", last())
        val undone = controller().editPlan(::stored, PhonePlanEdit.RestoreSet(added.plannedSets.single { it.setId == "$b-0" })).getOrThrow().snapshot
        assertEquals("$b-0", WorkoutSessionReducer.nextPendingSet(undone)!!.setId)
    }

    @Test fun aOneArmExerciseMovesOnOnlyAfterTheOtherArm() {
        val arm = "one_arm_dumbbell_row"
        seed(arm to "s1", b to "s1")
        watchCompletes(arm, 0)
        assertEquals("$arm-0", WorkoutSessionReducer.nextPendingSet(stored())!!.setId)
        val session = controller()
        if (stored().plannedSets[0].unilateral!!.stage == UnilateralStage.AWAITING_OTHER_SIDE)
            session.unilateralAction("phone-superset", "$arm-0", "try-$arm-0", UnilateralAction.START_OTHER_SIDE, now).getOrThrow()
        now += 20_000
        session.unilateralAction("phone-superset", "$arm-0", "try-$arm-0", UnilateralAction.COMPLETE_OTHER_SIDE, now, 10).getOrThrow()
        assertEquals("$b-0", WorkoutSessionReducer.nextPendingSet(stored())!!.setId)
        assertEquals(now + 10_000, stored().restEndAtMs)
    }

    @Test fun aPausedMoveKeepsItsLengthAndResumes() {
        seed(a to "s1", b to "s1")
        watchCompletes(a, 0)
        controller().setPaused("phone-superset", true, now + 4_000).getOrThrow()
        assertEquals(6_000L, stored().pausedRestRemainingMs)
        controller().setPaused("phone-superset", false, now + 60_000).getOrThrow()
        assertEquals(now + 66_000, stored().restEndAtMs)
        assertEquals("$b-0", WorkoutSessionReducer.nextPendingSet(stored())!!.setId)
    }

    // --- The screen ---------------------------------------------------------------------------------------------------

    private fun field(target: Any, name: String): Any? = target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target)
    private fun workout(activity: MainActivity) = field(activity, "activeWorkout")!!
    private fun routine(activity: MainActivity) = field(workout(activity), "routine") as WorkoutRoutine
    private fun actions(activity: MainActivity) = field(activity, "workoutActions") as WorkoutActions
    private fun model(activity: MainActivity) = MainActivity::class.java.getDeclaredMethod("buildWorkoutModel", workout(activity).javaClass)
        .apply { isAccessible = true }.invoke(activity, workout(activity)) as WorkoutUiModel
    private fun call(activity: MainActivity, name: String, vararg args: Any?): Any? =
        MainActivity::class.java.declaredMethods.first { it.name == name && it.parameterCount == args.size }.apply { isAccessible = true }.invoke(activity, *args)
    private fun tapChain(activity: MainActivity, index: Int) = call(activity, "toggleSupersetChain", routine(activity), index, workout(activity))
    private fun next() = WorkoutSessionReducer.nextPendingSet(stored())?.setId
    private fun groups() = stored().plannedSets.groupBy { it.exerciseIndex }.values.map { sets -> sets.map { it.superset } }

    private fun onScreen(block: (MainActivity) -> Unit) {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try { block(controller.get()) } finally { controller.destroy() }
    }

    /** One pass of the workout screen's own clock. */
    private fun tick(activity: MainActivity) = call(activity, "showNextExerciseMidRest", workout(activity))
    private fun endRest(activity: MainActivity) {
        PhoneSessionController(SessionStore(app)) { _, _ -> }.advanceRest(System.currentTimeMillis(), skip = true).getOrThrow()
        call(activity, "refreshActiveSession")
    }

    @Test fun checkingSetsMovesThePageThroughA1B1RestA2B2() {
        seed(a to "s1", b to "s1", startedAt = System.currentTimeMillis())
        onScreen { activity ->
            val pages = mutableListOf<String>()
            for ((exercise, index) in listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1)) {
                assertEquals(exercise, model(activity).exerciseIndex)
                assertEquals(if (exercise == 0) 10 else 90, model(activity).supersetRestSeconds)
                actions(activity).onToggleSet(exercise, index)
                assertEquals(exercise to index, model(activity).restingSet)
                tick(activity)
                val shown = model(activity)
                pages += "${shown.exerciseIndex}:${(shown.restEndAtMs - shown.restStartAtMs) / 1000}"
                endRest(activity)
            }
            assertEquals(listOf("1:10", "0:90", "1:10", "1:90"), pages)
        }
    }

    @Test fun anOrdinaryWorkoutStillWaitsHalfTheRestAndHasNoChainMark() {
        seed(a to null, b to null, sets = 1, startedAt = System.currentTimeMillis())
        onScreen { activity ->
            assertNull(model(activity).supersetRestSeconds)
            assertFalse(model(activity).exercises.any { it.superset })
            actions(activity).onToggleSet(0, 0)
            tick(activity)
            assertEquals(0, model(activity).exerciseIndex)
            assertEquals(90_000L, model(activity).run { restEndAtMs - restStartAtMs })
        }
    }

    @Test fun theUserCanStillGoToAnotherPageAndTheRoundCatchesUp() {
        seed(a to "s1", b to "s1", startedAt = System.currentTimeMillis())
        onScreen { activity ->
            actions(activity).onToggleSet(0, 0); endRest(activity)
            assertEquals("$b-0", next())
            actions(activity).onPageSettled(0)       // B's machine is taken
            assertEquals("$a-1", next())
            assertEquals(1, model(activity).exercises[0].currentSetIndex)
            actions(activity).onToggleSet(0, 1); endRest(activity)
            assertEquals("$b-0", next())
        }
    }

    @Test fun uncheckingASetGoesBackToItAndThenResumesTheRound() {
        seed(a to "s1", b to "s1", startedAt = System.currentTimeMillis())
        onScreen { activity ->
            actions(activity).onToggleSet(0, 0); tick(activity)
            actions(activity).onToggleSet(0, 0)      // taken back during the move
            assertEquals("$a-0", next()); assertEquals(WorkoutPhase.WORKING, stored().phase); assertEquals(0L, stored().restEndAtMs)
            actions(activity).onToggleSet(0, 0)
            assertEquals("$b-0", next())
        }
    }

    @Test fun theChainWorksDuringAWorkoutAndSurvivesARestart() {
        seed(a to null, b to null, c to null, startedAt = System.currentTimeMillis())
        onScreen { activity ->
            assertNotNull(tapChain(activity, 0))
            assertEquals(listOf(List(2) { "s1" }, List(2) { "s1" }, List(2) { null }), groups())
            actions(activity).onToggleSet(0, 0)
            assertEquals("$b-0", next())
        }
        onScreen { activity ->                       // the app was killed during the move
            tick(activity)
            assertEquals(1, model(activity).exerciseIndex)
            assertEquals(10_000L, model(activity).run { restEndAtMs - restStartAtMs })
            // Unlinking while B is being done: B goes on first so A's open set is not left behind.
            endRest(activity)
            assertNotNull(tapChain(activity, 0))
            assertEquals(listOf(b, a, c), routine(activity).exercises.map { it.exercise.id })
            assertEquals("$b-0", next())
            assertTrue(groups().flatten().all { it == null })
        }
    }

    @Test fun deletingReplacingOrMovingAGroupedExerciseKeepsOnlyNeighboursLinked() {
        seed(a to "s1", b to "s1", c to null, startedAt = System.currentTimeMillis())
        onScreen { activity ->
            assertTrue(call(activity, "commitRunningRoutineEdit", routine(activity).also { it.exercises.add(1, it.exercises.removeAt(2)) }) as Boolean)
            assertTrue("C now sits between them", groups().flatten().all { it == null })
        }
        seed(a to "s1", b to "s1", c to "s1", startedAt = System.currentTimeMillis())
        onScreen { activity ->
            val row = WorkoutData.catalog.first { it.id == "cable_seated_row" }
            assertTrue(activity.substituteRoutineExercise(routine(activity), 1, row))
            assertEquals(listOf(a, row.id, c), routine(activity).exercises.map { it.exercise.id })
            assertTrue(groups().flatten().all { it == "s1" })
            actions(activity).onToggleSet(0, 0)
            routine(activity).exercises.removeAt(1)  // the coming exercise is deleted during the move
            assertTrue(call(activity, "commitRunningRoutineEdit", routine(activity)) as Boolean)
            assertEquals("$c-0", next())
        }
    }

    @Test fun deletingTheExerciseBeingDoneGoesBackToItsPartnerInsteadOfPastIt() {
        seed(a to "s1", b to "s1", c to null, startedAt = System.currentTimeMillis())
        onScreen { activity ->
            actions(activity).onToggleSet(0, 0); endRest(activity)
            assertEquals("$b-0", next())
            call(activity, "removeExerciseWithUndo", routine(activity), 1, workout(activity), {})
            assertEquals(listOf(a, c), routine(activity).exercises.map { it.exercise.id })
            assertEquals("$a-1", next())
            assertTrue(groups().flatten().all { it == null })
        }
    }

    @Test fun undoingADeletionBringsTheChainBack() {
        val exercises = mutableListOf(a, b).map { id -> RoutineExercise(WorkoutData.catalog.first { it.id == id },
            mutableListOf(PlannedSet(10.0, 10, superset = "s1"))) }.toMutableList()
        val removed = exercises.removeAt(1)
        exercises.repairSupersets()
        assertNull(exercises[0].sets[0].superset)
        exercises.add(removed)
        exercises.relink((exercises.flatMap { it.sets }).map { it.setId }.toSet(), "s1")
        exercises.repairSupersets()
        assertEquals(listOf(true), exercises.chainStates())
    }

    private fun offered(): WorkoutSnapshot = SessionStore(app).let { store ->
        val offer = store.preparedForWatch(System.currentTimeMillis()).getOrThrow()!!
        store.applyWatchControl(WatchWorkoutControl("start", WatchWorkoutAction.START_PREPARED, offer.sessionId, offer.setId, offer.attemptId,
            planHash = offer.planHash), System.currentTimeMillis()).getOrThrow()
        stored()
    }

    private fun openedRoutine(activity: MainActivity): WorkoutRoutine {
        @Suppress("UNCHECKED_CAST")
        val saved = (field(activity, "routines") as List<WorkoutRoutine>)[1]
        saved.exercises.clear(); saved.exercises += listOf(item(a), item(b), item(c))
        call(activity, "showRoutine", saved, false, null, null, false, false)
        return saved
    }

    @Test fun startingOnThePhoneCountsDownTenSecondsThenOpensTheFirstSet() {
        onScreen { activity ->
            val saved = openedRoutine(activity)
            assertNotNull(call(activity, "toggleSupersetChain", saved, 0, null))
            val before = System.currentTimeMillis()
            call(activity, "startWorkout", saved, 0, 0, null)
            val started = stored()
            assertTrue(StartCountdown.isRunning(started))
            assertTrue(started.restEndAtMs - before in 10_000L..12_000L)
            val model = model(activity)
            assertTrue(model.preparing)
            assertEquals(10_000L, model.restEndAtMs - model.restStartAtMs)
            tick(activity)
            assertEquals("The page stays on the first exercise", 0,
                model(activity).exerciseIndex)
            PhoneSessionController(SessionStore(app)) { _, _ -> }.advanceRest(started.restEndAtMs).getOrThrow()
            call(activity, "refreshActiveSession")
            assertEquals(WorkoutPhase.WORKING, stored().phase)
            assertEquals(started.plannedSets[0].setId, WorkoutSessionReducer.nextPendingSet(stored())!!.setId)
            assertFalse(model(activity).preparing)
        }
    }

    @Test fun theFirstSetCanBeCheckedOffDuringTheCountdown() {
        onScreen { activity ->
            call(activity, "startWorkout", openedRoutine(activity), 0, 0, null)
            assertTrue(StartCountdown.isRunning(stored()))
            actions(activity).onToggleSet(0, 0)
            assertTrue(stored().plannedSets[0].completed)
            assertEquals(WorkoutPhase.RESTING, stored().phase)
            assertFalse(StartCountdown.isRunning(stored()))
        }
    }

    @Test fun aChainTappedBeforeTheWorkoutIsInThePlanTheWatchStarts() {
        onScreen { activity ->
            val saved = openedRoutine(activity)
            assertNotNull(call(activity, "toggleSupersetChain", saved, 0, null))
            val started = offered()
            assertEquals(listOf(true, false), started.plannedSets.groupBy { it.exerciseIndex }.values
                .map { sets -> sets.map { it.superset }.distinct().single() }.zipWithNext { x, y -> x != null && x == y })
        }
    }

    @Test fun anOrderChangedBeforeTheWorkoutIsThePlanTheWatchStarts() {
        onScreen { activity ->
            val saved = openedRoutine(activity)
            saved.exercises.add(0, saved.exercises.removeAt(2))
            call(activity, "finishRoutineMove", saved)
            assertEquals(listOf(c, a, b), offered().plannedSets.map { it.exerciseId }.distinct())
        }
    }

    @Test fun openingAnEarlierSetAgainWhileAnotherIsBeingDoneReachesTheWatch() {
        seed(a to "s1", b to "s1", startedAt = System.currentTimeMillis())
        onScreen { activity ->
            actions(activity).onToggleSet(0, 0); endRest(activity)
            val working = stored()
            assertEquals("$b-0", next()); assertEquals(WorkoutPhase.WORKING, working.phase)
            actions(activity).onToggleSet(0, 0)
            assertEquals("$a-0", next())
            assertTrue("The watch drops a SYNC without a newer revision", stored().restRev > working.restRev)
        }
    }

    @Test fun completingTheRemainingSetsMidSetReachesTheWatchAndAnUnchangedSetDoesNotLookNew() {
        val before = seed(a to null, b to null)
        val store = SessionStore(app).also { it.loadActive() }
        // An edit that leaves the current set alone.
        assertTrue(store.saveActive(before.copy(plannedSets = before.plannedSets.map { it.copy(weightKg = 30.0) })))
        assertEquals(before.restRev, stored().restRev)
        assertTrue(store.saveActive(stored().let { it.copy(plannedSets = it.plannedSets.map { set ->
            if (set.exerciseId == a) set.copy(completed = true, performedReps = 10, repSource = SetRepSource.MANUAL) else set }) }))
        assertEquals("$b-0", next())
        assertTrue(stored().restRev > before.restRev)
    }

    @Test fun movingAnExerciseIntoTheRunningGroupKeepsThePartnersOpenSetsAhead() {
        seed(a to "s1", b to "s1", c to null, startedAt = System.currentTimeMillis())
        onScreen { activity ->
            actions(activity).onToggleSet(0, 0); endRest(activity)
            assertEquals("$b-0", next())
            call(activity, "moveRoutineExercise", routine(activity), 2, 1, workout(activity), false)
            call(activity, "finishRoutineMove", routine(activity))
            assertTrue(groups().flatten().all { it == null })
            assertEquals(listOf(b, a, c), routine(activity).exercises.map { it.exercise.id })
            assertEquals("The set being done does not change", "$b-0", next())
            val done = mutableListOf<String?>()
            while (next() != null) {
                done += next()
                val set = WorkoutSessionReducer.nextPendingSet(stored())!!
                actions(activity).onToggleSet(set.exerciseIndex, set.setIndex)
                if (next() != null) endRest(activity)
            }
            assertEquals(listOf("$b-0", "$b-1", "$a-1", "$c-0", "$c-1"), done)
        }
    }

    @Test fun aMoveThatKeepsTheRunningGroupOrLeavesNothingOpenBehindKeepsTheChosenOrder() {
        fun order(vararg ids: String) = ids.mapIndexed { i, id -> item(id, "s1".takeIf { id != c }, 1).also { if (id == a) it.sets[0].completed = true } }.toMutableList()
        val linked = order(c, a, b)
        assertNull(linked.repairAfterMove(2)); assertEquals(listOf(c, a, b), linked.map { it.exercise.id })
        val finished = order(a, c, b)
        assertNull(finished.repairAfterMove(2)); assertEquals(listOf(a, c, b), finished.map { it.exercise.id })
        val ahead = mutableListOf(item(a, "s1"), item(c), item(b, "s1"))
        assertNull(ahead.repairAfterMove(0)); assertEquals(listOf(a, c, b), ahead.map { it.exercise.id })
    }

    @Test fun goingBackToAnEarlierSetStartsTheInterruptedTimedSetAfresh() {
        val manual = "leg_press"
        seed(a to "s1", manual to "s1", startedAt = System.currentTimeMillis())
        onScreen { activity ->
            actions(activity).onToggleSet(0, 0); endRest(activity)
            val running = WorkoutSessionReducer.nextPendingSet(stored())!!
            assertEquals("$manual-0", running.setId); assertTrue(running.workingStartedAtMs > 0)
            actions(activity).onToggleSet(0, 0)      // the first set is opened again while the machine set's clock runs
            assertEquals("$a-0", next())
            val interrupted = stored().plannedSets.single { it.setId == "$manual-0" }
            assertNotEquals(running.attemptId, interrupted.attemptId)
            assertEquals("Its old start time must not finish it later", 0L, interrupted.workingStartedAtMs)
            assertEquals("Other sets keep their attempt", "try-$manual-1", stored().plannedSets.single { it.setId == "$manual-1" }.attemptId)
        }
    }

    // --- Saved routines and records -------------------------------------------------------------------------------------

    private fun item(id: String, group: String? = null, sets: Int = 2) = RoutineExercise(WorkoutData.catalog.first { it.id == id },
        MutableList(sets) { PlannedSet(10.0, 10, superset = group) })

    @Test fun routineFilesKeepLinksAndReadOldOrDamagedOnes() {
        val file = File(app.filesDir, "superset-routines.json")
        val store = RoutineLibraryStore(file).also { it.load() }
        fun library(group: String?) = RoutineLibrary(listOf(WorkoutRoutine("r", "루틴", "팔", "오늘", mutableListOf(item(a, group), item(b, group)))), emptyList())
        store.save(library(null)).getOrThrow()
        assertFalse("A routine without groups is stored as before", file.readText().contains("superset"))
        assertTrue(RoutineLibraryStore(file).load().getOrThrow()!!.routines[0].exercises.flatMap { it.sets }.all { it.superset == null })
        store.save(library("s1")).getOrThrow()
        assertEquals(listOf(true), RoutineLibraryStore(file).load().getOrThrow()!!.routines[0].exercises.chainStates())
        file.writeText(file.readText().replace("\"s1\"", "5"))
        assertEquals(listOf(false), RoutineLibraryStore(file).load().getOrThrow()!!.routines[0].exercises.chainStates())
    }

    @Test fun aChainChangedDuringTheDayReachesTheSavedRoutine() {
        val saved = listOf(item(a), item(b))
        val day = listOf(item(a), item(b)).also { it[0].sets[1].superset = "s1"; it[1].sets.forEach { set -> set.superset = "s1" } }
        val carried = RoutineDayStructure.carried(saved, day)!!
        assertTrue(carried.flatMap { it.sets }.all { it.superset == "s1" })
        assertEquals(saved.flatMap { it.sets }.map { it.setId }, carried.flatMap { it.sets }.map { it.setId })
        assertTrue("The routine itself is untouched until it is saved", saved.flatMap { it.sets }.all { it.superset == null })
        assertNull(RoutineDayStructure.carried(carried, listOf(item(a, "s9"), item(b, "s9"))))
    }

    @Test fun aRoutineMadeFromARecordIsLinkedAgain() {
        val record = seed(a to "s1", b to "s1", c to null).let { it.copy(plannedSets = it.plannedSets.map { set -> set.copy(completed = true, performedReps = 10) }) }
        val exercises = routineExercisesFromSnapshot(WorkoutSnapshotCodec.decode(WorkoutSnapshotCodec.encode(record)), ::item)
        assertEquals(listOf(true, false), exercises.chainStates())
    }

    private fun item(definition: ExerciseDefinition) = item(definition.id)
}
