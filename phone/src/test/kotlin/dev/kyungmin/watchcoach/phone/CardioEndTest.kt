package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Ending a workout with save keeps the cardio that is running: that one stretch is the whole exercise. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardioEndTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val attempt = java.util.UUID.randomUUID().toString()
    private val start = System.currentTimeMillis() - 1_900_000
    private val settings = CardioSettings(CardioMachine.INCLINE)
    private fun cardio(index: Int = 0) = PlannedSetSnapshot(index, settings.machine.exerciseId, 0, 0, null, false,
        exerciseName = "인클라인", exerciseKind = settings.machine.kind, cardioSettings = settings, setId = "cardio",
        attemptId = attempt, identityRequired = true, workingStartedAtMs = start + 10_000)
    private fun strength(index: Int, done: Boolean) = PlannedSetSnapshot(index, "leg_press", 0, 12, 30.0, done,
        exerciseName = "레그 프레스", exerciseKind = ExerciseKind.RESISTANCE, setId = "leg-$index", attemptId = "leg-try-$index", identityRequired = true,
        performedReps = 12.takeIf { done }, repSource = SetRepSource.WATCH.takeIf { done }, completedActiveMs = if (done) 5_000 else -1)
    private fun workout(vararg sets: PlannedSetSnapshot, cursor: Int = 0) = WorkoutSnapshot(sessionId = "cardio-end", routineId = "free",
        routineName = "유산소", exerciseIndex = cursor, setIndex = 0, plannedSets = sets.toList(), performedReps = emptyMap(),
        phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = start,
        pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())
    private fun saved() = FinishedWorkoutStore(app).allEvidence().singleOrNull()?.snapshot
    private fun command() = PhoneCommandOutbox(app).pending()?.let(WearSync::parse)

    @Test fun savedStopKeepsTheRunningCardioAndTheWatchMeasurementJoinsIt() {
        check(SessionStore(app).saveActive(workout(cardio())))
        WorkoutTermination(app).stop(nowMs = start + 1_810_000).getOrThrow()
        val set = requireNotNull(saved()) { "the running cardio was dropped" }.plannedSets.single()
        assertEquals(1_800_000L, set.cardioRecord!!.elapsedMs)
        assertEquals(30, WorkoutLogStore(app).load().single().minutes)
        assertEquals("COMPLETE", command()!![1])
        assertEquals(setOf(attempt), WearSync.doneAttempts(command()!!))
        val measured = CardioMeasurement("cardio-end", "cardio", attempt, set.cardioRecord!!.copy(steps = 3100, averageBpm = 141))
        assertTrue(SessionStore(app).receiveCardio(measured))
        assertEquals(measured.record, saved()!!.plannedSets.single().cardioRecord)
    }

    @Test fun pausedCardioEndsAtThePauseAndTheOpenStrengthSetStaysOpen() {
        val paused = workout(strength(0, true), cardio(1), strength(2, false), cursor = 1)
            .copy(phase = WorkoutPhase.PAUSED, paused = true, pausedSinceMs = start + 610_000)
        check(SessionStore(app).saveActive(paused))
        WorkoutTermination(app).stop(nowMs = start + 1_810_000).getOrThrow()
        assertEquals(listOf(true, true, false), saved()!!.plannedSets.map { it.completed })
        assertEquals(600_000L, saved()!!.plannedSets[1].cardioRecord!!.elapsedMs)
        assertEquals(10, WorkoutLogStore(app).load().single().minutes)
    }

    @Test fun savedStopKeepsSwitchedAwayCardioAtItsFrozenTimeAndDiscardDropsIt() {
        val running = workout(cardio(), strength(1, false))
        val switchedAt = start + 1_210_125
        val switched = SetClock.prepare(running.copy(exerciseIndex = 1), running, switchedAt, enabled = false)
        check(SessionStore(app).saveActive(switched))

        WorkoutTermination(app).stop(nowMs = switchedAt + 300_000).getOrThrow()

        val sets = requireNotNull(saved()) { "the switched-away cardio was dropped" }.plannedSets
        assertEquals(listOf(true, false), sets.map { it.completed })
        assertEquals(1_200_125L, sets[0].cardioRecord!!.elapsedMs)
        assertEquals(20, WorkoutLogStore(app).load().single().minutes)
        assertEquals(setOf(attempt), WearSync.doneAttempts(command()!!))

        check(SessionStore(app).saveActive(switched.copy(sessionId = "discarded")))
        WorkoutTermination(app).stop(saveCompleted = false).getOrThrow()
        assertEquals(1, FinishedWorkoutStore(app).allEvidence().size)
        assertEquals("STOP", command()!![1])
    }

    @Test fun cardioWaitingBehindARestAndADiscardedOneAreNotSaved() {
        val resting = workout(strength(0, true), cardio(1).copy(workingStartedAtMs = 0), cursor = 0)
            .copy(phase = WorkoutPhase.RESTING, restEndAtMs = System.currentTimeMillis() + 60_000)
        check(SessionStore(app).saveActive(resting))
        WorkoutTermination(app).stop().getOrThrow()
        assertEquals(listOf(true, false), saved()!!.plannedSets.map { it.completed })
        check(SessionStore(app).saveActive(workout(cardio()).copy(sessionId = "discarded")))
        WorkoutTermination(app).stop(saveCompleted = false).getOrThrow()
        assertEquals(1, FinishedWorkoutStore(app).allEvidence().size)
        assertEquals("STOP", command()!![1])
    }

    @Test fun aRetriedStopKeepsTheTimeOfTheFirst() {
        check(SessionStore(app).saveActive(workout(cardio())))
        val finished = app.getSharedPreferences("finished-workouts", 0)
        finished.edit().putString("session:cardio-end", "broken").commit()
        assertTrue(WorkoutTermination(app).stop(nowMs = start + 610_000).isFailure)
        finished.edit().remove("session:cardio-end").commit()
        WorkoutTermination(app).recover(nowMs = start + 1_810_000).getOrThrow()
        assertEquals(600_000L, saved()!!.plannedSets.single().cardioRecord!!.elapsedMs)
    }

    @Test fun aRefusedLastSaveStillEndsTheClockTheStoreKnows() {
        check(SessionStore(app).saveActive(workout(cardio())))
        val screen = workout(cardio().copy(workingStartedAtMs = 0, cardioSettings = settings.adjust(false, 5)))
        WorkoutTermination(app).stop(nowMs = start + 610_000, finalSnapshot = screen).getOrThrow()
        val record = saved()!!.plannedSets.single().cardioRecord!!
        assertEquals(600_000L, record.elapsedMs)
        assertEquals(settings.adjust(false, 5), record.settings)
    }

    @Test fun changingSpeedKeepsTheRunningClockInTheCommandForTheWatch() {
        val running = workout(cardio())
        check(SessionStore(app).saveActive(running))
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val actions = MainActivity::class.java.getDeclaredField("workoutActions").apply { isAccessible = true }
            .get(activity) as dev.kyungmin.watchcoach.phone.ui.WorkoutActions
        val changed = settings.adjust(false, 5)
        actions.onCardioChange(0, changed)
        val sent = requireNotNull(command())
        assertEquals("SET", sent[1])
        assertEquals(changed, CardioSettings.decode(sent[40]))
        assertEquals(running.plannedSets.single().workingStartedAtMs.toString(), sent[30])
    }

    @Test fun switchingFromCardioToTimedStrengthAndEditingWeightKeepWatchSetClock() {
        check(SessionStore(app).saveActive(workout(cardio(), strength(1, false))))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        try {
            val actions = MainActivity::class.java.getDeclaredField("workoutActions").apply { isAccessible = true }
                .get(activity) as dev.kyungmin.watchcoach.phone.ui.WorkoutActions
            actions.onPageSettled(1)
            val switched = requireNotNull(command())
            assertEquals("SET", switched[1])
            assertEquals("leg_press", switched[3])
            assertTrue("switched strength SET must carry committed set clock", switched.getOrNull(25)?.toLongOrNull() != null)

            actions.onEditValue(1, 0, dev.kyungmin.watchcoach.phone.ui.SetField.WEIGHT, "40")
            assertTrue(actions.onEditFinished())
            val edited = requireNotNull(command())
            assertEquals("SET", edited[1])
            assertEquals("leg_press", edited[3])
            assertTrue("weight edit SET must keep committed set clock", edited.getOrNull(25)?.toLongOrNull() != null)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun theFinishButtonShowsAndSavesTheRunningCardio() {
        check(SessionStore(app).saveActive(workout(cardio(), strength(1, false))))
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        MainActivity::class.java.getDeclaredMethod("finishWorkout").apply { isAccessible = true }.invoke(activity)
        val sets = requireNotNull(saved()) { "the running cardio was dropped" }.plannedSets
        assertEquals(listOf(true, false), sets.map { it.completed })
        assertTrue(sets[0].cardioRecord!!.elapsedMs in 1_885_000..1_950_000)
        assertEquals("COMPLETE", command()!![1])
        assertEquals(setOf(attempt), WearSync.doneAttempts(command()!!))
        assertNull(SessionStore(app).loadActive().getOrThrow())
        val result = MainActivity::class.java.getDeclaredField("lastWorkoutResult").apply { isAccessible = true }.get(activity) as MainActivity.WorkoutResultUi
        assertEquals(31, result.durationMinutes)
    }

    @Test fun theStopSheetOffersToSaveARunningCardio() {
        check(SessionStore(app).saveActive(workout(cardio())))
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertEquals(1, MainActivity::class.java.getDeclaredMethod("savableSets").apply { isAccessible = true }.invoke(activity))
    }

    @Test fun reapplyingConcurrentCardioEditsPreservesSnapshotInvariants() {
        val base = workout(cardio())
        val doneRecord = CardioRecord(attempt, start + 10_000, 600_000, settings, 900, 99, 130)
        val storedCompleted = workout(
            cardio().copy(completed = true, durationSeconds = 600, completedDurationMs = 600_000, cardioRecord = doneRecord),
        )
        // 1) User adjusted speed on phone right as watch completed cardio in the store.
        val editedSpeed = workout(cardio().copy(cardioSettings = settings.adjust(false, 5)))
        val mergedSpeed = reapplyUnsavedSetEdits(storedCompleted, base, editedSpeed)
        assertEquals(doneRecord, mergedSpeed.plannedSets.single().cardioRecord)
        assertEquals(settings, mergedSpeed.plannedSets.single().cardioSettings)
        assertTrue(mergedSpeed.performedReps.isEmpty())

        // 2) User unchecked a completed cardio set while a concurrent background save still holds cardioRecord.
        val editedUnchecked = workout(cardio().copy(completed = false, durationSeconds = null))
        val mergedUnchecked = reapplyUnsavedSetEdits(storedCompleted, storedCompleted, editedUnchecked)
        assertFalse(mergedUnchecked.plannedSets.single().completed)
        assertNull(mergedUnchecked.plannedSets.single().cardioRecord)
    }

    @Test fun openCardioKeypadValueIsSavedWhenWatchCompletesFirst() {
        val store = SessionStore(app)
        check(store.saveActive(workout(cardio())))
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val actions = MainActivity::class.java.getDeclaredField("workoutActions").apply { isAccessible = true }.get(activity) as dev.kyungmin.watchcoach.phone.ui.WorkoutActions
        val typed = settings.typed(false, "5.5")
        // User typed 5.5 on the open phone keypad without closing it: store still has the initial 4.0 speed.
        actions.onCardioDraft(0, typed)
        assertEquals(settings, store.loadActive().getOrThrow()!!.plannedSets.single().cardioSettings)

        // Watch completes the cardio while the phone keypad is still open.
        val complete = WatchWorkoutControl(
            "watch-done", WatchWorkoutAction.COMPLETE_MANUAL_SET, "cardio-end", "cardio", attempt, seq = 2,
        )
        assertEquals(
            WatchWorkoutControlStatus.APPLIED,
            store.applyWatchControl(complete, start + 610_000L).getOrThrow().ack.status,
        )
        MainActivity::class.java.getDeclaredMethod("refreshActiveSession").apply { isAccessible = true }.invoke(activity)

        val activeRecord = store.loadActive().getOrThrow()!!.plannedSets.single().cardioRecord!!
        assertEquals(typed, activeRecord.settings)
        assertEquals(typed.calories(activeRecord.elapsedMs, null, null, null), activeRecord.kcal)

        MainActivity::class.java.getDeclaredMethod("finishWorkout").apply { isAccessible = true }.invoke(activity)
        val record = requireNotNull(saved()) { "finished record missing" }.plannedSets.single().cardioRecord!!
        assertEquals(typed, record.settings)
        assertEquals(typed.calories(record.elapsedMs, null, null, null), record.kcal)
    }
}
