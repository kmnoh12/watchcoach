package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.content.Intent
import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.ui.WorkoutActions
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Deleting, undoing, pausing and starting while a set, a rest or the opening countdown runs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InterruptedSetTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val curl = "dumbbell_curl"; private val press = "leg_press"
    private fun stored() = SessionStore(app).loadActive().getOrThrow()!!
    private fun next() = WorkoutSessionReducer.nextPendingSet(stored())
    private fun command() = WearSync.parse(PhoneCommandOutbox(app).pending()!!)

    private fun seed(vararg exercises: Pair<String, Int>, done: Int = 0, change: (WorkoutSnapshot) -> WorkoutSnapshot = { it }): WorkoutSnapshot {
        val sets = exercises.flatMapIndexed { e, (id, count) -> List(count) { i ->
            val definition = WorkoutData.catalog.first { it.id == id }
            PlannedSetSnapshot(e, id, i, 10, 20.0, e == 0 && i < done, performedReps = if (e == 0 && i < done) 10 else null,
                repSource = if (e == 0 && i < done) SetRepSource.WATCH else null, exerciseName = definition.name, equipment = definition.equipment,
                restSeconds = 90, exerciseRestSeconds = 90, setId = "$id-$i", attemptId = "try-$id-$i", identityRequired = true)
        } }
        val snapshot = WorkoutSnapshot(sessionId = "phone-interrupted", routineId = "routine", exerciseIndex = 0, setIndex = done.coerceAtMost(exercises[0].second - 1),
            plannedSets = sets, performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false,
            startedAtMs = System.currentTimeMillis(), pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = sets.getOrNull(done - 1)?.let { SetIdentity.completionKey("phone-interrupted", it) }, captureStates = emptyMap())
        val store = SessionStore(app); store.loadActive()
        check(store.saveActive(change(snapshot)))
        return stored()
    }
    private fun resting(snapshot: WorkoutSnapshot) = snapshot.copy(phase = WorkoutPhase.RESTING, restEndAtMs = System.currentTimeMillis() + 60_000)

    private fun field(target: Any, name: String): Any? = target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target)
    private fun actions(activity: MainActivity) = field(activity, "workoutActions") as WorkoutActions
    private fun call(activity: MainActivity, name: String, vararg args: Any?): Any? =
        MainActivity::class.java.declaredMethods.first { it.name == name && it.parameterCount == args.size }.apply { isAccessible = true }.invoke(activity, *args)
    private fun onScreen(block: (MainActivity) -> Unit) {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try { block(controller.get()) } finally { controller.destroy() }
    }

    @Test fun undoingTheDeletionOfTheComingSetDuringRestMakesItTheComingSetAgain() {
        seed(curl to 3, done = 1, change = ::resting)
        onScreen { activity ->
            assertEquals("$curl-1", next()!!.setId)
            actions(activity).onRemoveSet(0, 1)
            assertEquals("$curl-2", next()!!.setId)
            actions(activity).onUndoRemoveSet()
            assertEquals("$curl-1", next()!!.setId)
            assertEquals("Its attempt never started", "try-$curl-1", next()!!.attemptId)
        }
    }

    @Test fun undoingTheDeletionOfTheSetBeingDoneGoesBackToItAsANewAttempt() {
        seed(curl to 3, done = 1)
        onScreen { activity ->
            actions(activity).onRemoveSet(0, 1)
            assertEquals("$curl-2", next()!!.setId)
            actions(activity).onUndoRemoveSet()
            assertEquals("$curl-1", next()!!.setId)
            assertNotEquals("The watch counts it from zero, so the first recording must not settle it", "try-$curl-1", next()!!.attemptId)
            assertNotEquals("try-$curl-2", stored().plannedSets[2].attemptId)
            assertEquals(listOf("SYNC", "$curl-1", next()!!.attemptId), command().let { listOf(it[1], it[13], it[14]) })
            actions(activity).onToggleSet(0, 1)
            assertTrue("The restored set can be checked off", stored().plannedSets[1].completed)
        }
    }

    @Test fun undoingTheDeletionOfARunningMachineSetKeepsItsClockAndResetsTheOneThatStartedMeanwhile() {
        val before = seed(press to 2)
        assertTrue(before.plannedSets[0].workingStartedAtMs > 0)
        onScreen { activity ->
            actions(activity).onRemoveSet(0, 0)
            assertTrue(next()!!.workingStartedAtMs > 0)
            actions(activity).onUndoRemoveSet()
            assertEquals(before.plannedSets[0].let { it.setId to it.workingStartedAtMs }, next()!!.let { it.setId to it.workingStartedAtMs })
            assertEquals("Its clock must not finish it later", 0L, stored().plannedSets[1].workingStartedAtMs)
        }
    }

    @Test fun undoingTheDeletionOfTheExercisesOnlyOpenSetComesBackFromTheNextExercise() {
        seed(curl to 2, press to 2, done = 1)
        onScreen { activity ->
            actions(activity).onRemoveSet(0, 1)
            assertEquals("$press-0", next()!!.setId)
            actions(activity).onUndoRemoveSet()
            assertEquals("$curl-1", next()!!.setId)
            assertEquals(0L, stored().plannedSets.single { it.setId == "$press-0" }.workingStartedAtMs)
        }
    }

    @Test fun anEmptiedPlanTellsTheWatchThatTheWorkoutMayStillGoOnButTheFinishDoesNot() {
        seed(curl to 2, done = 1)
        onScreen { activity ->
            actions(activity).onRemoveSet(0, 1)
            assertEquals("COMPLETE", command()[1])
            assertTrue(WearSync.mayGoOn(command()))
            assertEquals("The deleted set is not one of the done ones", setOf("try-$curl-0"), WearSync.doneAttempts(command()))
            actions(activity).onUndoRemoveSet()
            assertEquals(listOf("SYNC", "$curl-1"), command().let { listOf(it[1], it[13]) })
            call(activity, "finishWorkout")
            assertEquals("COMPLETE", command()[1])
            assertFalse(WearSync.mayGoOn(command()))
            assertEquals(setOf("try-$curl-0"), WearSync.doneAttempts(command()))
        }
    }

    @Test fun theWatchCanStillChangeTheRestAfterTheFinishedSetWasDeleted() {
        seed(curl to 3, done = 1, change = ::resting)
        onScreen { activity -> actions(activity).onRemoveSet(0, 0) }
        val end = stored().restEndAtMs + 10_000
        fun apply(command: WatchWorkoutControl) = SessionStore(app).applyWatchControl(command, System.currentTimeMillis()).getOrThrow().ack.status
        assertEquals(WatchWorkoutControlStatus.APPLIED, apply(WatchWorkoutControl("more", WatchWorkoutAction.REST_ADJUST, "phone-interrupted",
            "$curl-1", "try-$curl-1", deltaSeconds = 10, restSeconds = 90, restEndAtMs = end, seq = 1)))
        assertEquals(end, stored().restEndAtMs)
        val edit = WatchWorkoutControl("next", WatchWorkoutAction.EDIT_SET, "phone-interrupted", "$curl-1", "try-$curl-1", which = "NEXT", reps = 8)
        assertEquals(WatchWorkoutControlStatus.APPLIED, apply(edit))
        assertEquals(8, next()!!.targetReps)
        assertEquals(WatchWorkoutControlStatus.STALE, apply(edit.copy(commandId = "previous", which = "PREVIOUS")))
    }

    @Test fun aWatchPauseThatCrossesTheEndOfTheCountdownPausesTheFirstSet() {
        seed(curl to 2, change = { StartCountdown.begin(it, 0) })
        val store = SessionStore(app)
        assertEquals(WorkoutPhase.WORKING, store.advanceAfterRest(System.currentTimeMillis()).getOrThrow()!!.phase)
        val status = store.applyWatchControl(WatchWorkoutControl("pause", WatchWorkoutAction.REST_PAUSE, "phone-interrupted", "$curl-0", "try-$curl-0",
            deltaSeconds = 0, restSeconds = 10, restEndAtMs = 0, seq = 1, pausedRestRemainingMs = 1), System.currentTimeMillis()).getOrThrow().ack.status
        assertEquals(WatchWorkoutControlStatus.APPLIED, status)
        assertTrue(stored().paused)
        assertEquals("$curl-0", next()!!.setId)
    }

    @Test fun theFirstSetCanBeCheckedOffWhileTheCountdownIsPaused() {
        seed(curl to 2, change = { StartCountdown.begin(it, System.currentTimeMillis()) })
        SessionStore(app).setPaused("phone-interrupted", true, System.currentTimeMillis()).getOrThrow()
        assertTrue(StartCountdown.isRunning(stored()))
        onScreen { activity ->
            actions(activity).onToggleSet(0, 0)
            assertTrue(stored().plannedSets[0].completed)
            assertEquals(WorkoutPhase.RESTING, stored().phase)
            assertFalse(stored().paused)
        }
    }

    @Test fun choosingAnotherExerciseWhilePausedReachesTheWatch() {
        seed(curl to 2, press to 2) { it.copy(paused = true, phase = WorkoutPhase.PAUSED, pausedSinceMs = System.currentTimeMillis()) }
        onScreen { activity ->
            actions(activity).onPageSettled(1)
            assertEquals("$press-0", next()!!.setId)
            assertEquals(listOf("SYNC", "PAUSED", "$press-0"), command().let { listOf(it[1], it[11], it[13]) })
        }
    }

    @Test fun aPausedRestCanBeSkippedOnThePhone() {
        seed(curl to 2, done = 1, change = ::resting)
        SessionStore(app).setPaused("phone-interrupted", true, System.currentTimeMillis()).getOrThrow()
        onScreen { activity ->
            actions(activity).onSkipRest()
            assertEquals(WorkoutPhase.WORKING, stored().phase)
            assertFalse(stored().paused)
        }
    }

    @Test fun undoingTheDeletionOfTheOnlyLinkedSetLinksItsSupersetAgain() {
        // Linked after the first curl: only the second curl belongs to the group.
        val before = seed(curl to 2, press to 2, done = 1) { s -> s.copy(plannedSets = s.plannedSets.map {
            if (it.setId == "$curl-0") it else it.copy(superset = "s1") }) }
        val groups = before.plannedSets.map { it.superset }
        onScreen { activity ->
            actions(activity).onRemoveSet(0, 1)
            assertTrue(stored().plannedSets.all { it.superset == null })
            actions(activity).onUndoRemoveSet()
            assertEquals(groups, stored().plannedSets.map { it.superset })
            assertEquals("$curl-1", next()!!.setId)
        }
    }

    @Test fun aSetTakenBackDoesNotPassOverAnEarlierOneOpenedMeanwhile() {
        seed(curl to 3, done = 1, change = ::resting)
        onScreen { activity ->
            actions(activity).onRemoveSet(0, 1)
            actions(activity).onToggleSet(0, 0)
            assertEquals("$curl-0", next()!!.setId)
            val attempt = next()!!.attemptId
            actions(activity).onUndoRemoveSet()
            assertEquals("$curl-0" to attempt, next()!!.let { it.setId to it.attemptId })
            assertEquals(3, stored().plannedSets.size)
        }
    }

    @Test fun aSetTakenBackDuringASupersetsRestIsNotPassedOverAfterUnlinking() {
        seed(curl to 3, press to 2, done = 1) { resting(it).copy(setIndex = 1) }
        onScreen { activity ->
            fun chain() = call(activity, "toggleSupersetChain", (field(activity, "activeWorkout") as Any).let { field(it, "routine") }, 0, field(activity, "activeWorkout"))
            chain()
            assertEquals("$press-0", next()!!.setId)
            actions(activity).onRemoveSet(0, 1)
            actions(activity).onUndoRemoveSet()
            chain()
            assertEquals("$curl-1", next()!!.setId)
        }
    }

    @Test fun aSetTakenBackFollowsTheChainThatWasTappedSinceItsDeletion() {
        seed(curl to 3, press to 2)
        onScreen { activity ->
            fun chain() = call(activity, "toggleSupersetChain", (field(activity, "activeWorkout") as Any).let { field(it, "routine") }, 0, field(activity, "activeWorkout"))
            fun groups() = stored().plannedSets.map { it.superset }.distinct()
            actions(activity).onRemoveSet(0, 1)
            chain()
            actions(activity).onUndoRemoveSet()
            assertEquals("All sets alternate, or the round would leave it behind", 1, groups().size)
            assertNotNull(groups().single())
            actions(activity).onRemoveSet(0, 1)
            chain()
            actions(activity).onUndoRemoveSet()
            assertEquals(listOf<String?>(null), groups())
        }
    }

    @Test fun aBreakWithoutAFinishedSetOffersNoCountAndIsOnlyCalledPreparationBeforeTheFirstSet() {
        fun notification() = WorkoutControlState.from(stored(), emptySet(), null).notification(app)!!
        fun pause() = SessionStore(app).setPaused("phone-interrupted", true, System.currentTimeMillis()).getOrThrow()
        seed(curl to 2, change = { StartCountdown.begin(it, System.currentTimeMillis()) })
        assertTrue(notification().title.endsWith("준비"))
        pause()
        assertTrue(notification().text.startsWith("준비 일시정지"))
        assertEquals(listOf(WorkoutNotificationAction.RESUME), notification().actions)
        seed(curl to 3, done = 1, change = ::resting)
        onScreen { activity -> actions(activity).onRemoveSet(0, 0) }
        assertTrue(notification().title.endsWith("휴식"))
        pause()
        assertTrue(notification().text.startsWith("휴식 일시정지"))
        assertEquals(listOf(WorkoutNotificationAction.RESUME), notification().actions)
    }

    @Test fun openingTheWatchLaterDoesNotStartTheFirstSetAgain() {
        onScreen { activity ->
            @Suppress("UNCHECKED_CAST")
            val routine = (field(activity, "routines") as List<WorkoutRoutine>)[0]
            // The first set is checked off on the plan page while the watch app is closed.
            call(activity, "showExercisePreview", routine, 0)
            actions(activity).onToggleSet(0, 0)
            assertTrue(stored().plannedSets[0].completed)
            val receiver = field(activity, "wearReceiver") as android.content.BroadcastReceiver
            receiver.onReceive(activity, Intent(PhoneWearListenerService.ACTION_WATCH_UI_READY))
            assertNotEquals("START", command()[1])
            assertEquals(next()!!.setId, command()[13])
        }
    }

    @Test fun undoingTheDeletionOfTheFirstExerciseDuringTheCountdownStartsWithItAgain() {
        seed(curl to 2, press to 2, change = { StartCountdown.begin(it, System.currentTimeMillis()) })
        onScreen { activity ->
            val workout = field(activity, "activeWorkout")!!
            call(activity, "removeExerciseWithUndo", field(workout, "routine"), 0, workout, {})
            assertEquals("$press-0", next()!!.setId)
            requireNotNull((field(activity, "overlays") as dev.kyungmin.watchcoach.phone.ui.OverlayState).undo).onUndo()
            assertEquals("$curl-0", next()!!.setId)
        }
    }

    /** The third curl was next; last time there was only one. */
    @Test fun loadingFewerSetsThanLastTimeStaysOnTheExercise() {
        seed(curl to 3, press to 1) { it.copy(setIndex = 2) }
        onScreen { activity ->
            val workout = field(activity, "activeWorkout") as MainActivity.ActiveWorkout
            call(activity, "loadLastSets", workout.routine.exercises[0], ExerciseLog(curl, 1, listOf(LoggedSet(22.5, 8, 8, false, true, true)), "old", 1, "routine", 0, "덤벨"))
            call(activity, "saveWorkoutChanges", workout, true)
            assertEquals(curl, next()!!.exerciseId)
        }
    }

    /** The curls are finished and still on screen, so the watch is counting the press when another exercise is opened. */
    @Test fun aTypedCountFollowsTheOriginalSetAfterAnExerciseSwitch() {
        seed(press to 1, curl to 1)
        val original = next()!!
        val typed = ManualSetCommand("typed", "phone-interrupted", press, 0, original.setId,
            original.attemptId, 7, 0, ManualSetOperation.COMPLETE)
        onScreen { actions(it).onPageSettled(1) }
        val current = next()!!
        assertEquals(curl, current.exerciseId)
        fun receive(command: ManualSetCommand) = SessionStore(app)
            .applyManualSet(command, System.currentTimeMillis(), fromWatch = true).getOrThrow().ack.status
        assertEquals(ManualSetStatus.APPLIED, receive(typed))
        assertEquals(ManualSetStatus.DUPLICATE, receive(typed))
        assertEquals(7, stored().performedReps[press])
        assertEquals(1, stored().plannedSets.count { it.completed })
        assertEquals(current.attemptId, next()!!.attemptId)
        assertEquals(WorkoutPhase.WORKING, stored().phase)
    }

    @Test fun aTypedCountStillOnItsWayCannotOverwriteACompletedOrDeletedSet() {
        seed(press to 2, curl to 1)
        val original = next()!!
        val typed = ManualSetCommand("typed", "phone-interrupted", press, 0, original.setId,
            original.attemptId, 7, 0, ManualSetOperation.COMPLETE)
        val store = SessionStore(app)
        fun receive() = store.applyManualSet(typed, System.currentTimeMillis(), fromWatch = true).getOrThrow().ack.status
        store.completeWatchSet(SetCompletionEvent(typed.sessionId, press, 0, 9, 0, 1, SetRepSource.WATCH,
            original.setId, original.attemptId), System.currentTimeMillis()).getOrThrow()
        assertEquals(ManualSetStatus.CONFLICT, receive())
        assertEquals(9, stored().performedReps[press])
        onScreen { actions(it).onPageSettled(1) }
        check(store.saveActive(stored().copy(plannedSets = stored().plannedSets.drop(1))))
        assertEquals(ManualSetStatus.STALE, receive())
    }

    @Test fun aCountStillOnItsWayFindsItsSetWhenAFinishedExerciseWasOnScreen() {
        seed(curl to 1, press to 1, "lat_pull_down" to 1, done = 1)
        onScreen { activity ->
            assertEquals("$press-0", next()!!.setId)
            val measured = next()!!.attemptId
            actions(activity).onPageSettled(2)
            val now = System.currentTimeMillis()
            SessionStore(app).receiveWatchCompletion(SetCompletionEvent("phone-interrupted", press, 0, 9, 0, 1, SetRepSource.WATCH, "$press-0", measured), now, "late", now).getOrThrow()
            assertEquals(9, stored().plannedSets[1].performedReps)
            assertEquals("The opened exercise is still the one to do", "lat_pull_down-0", next()!!.setId)
        }
    }
}
