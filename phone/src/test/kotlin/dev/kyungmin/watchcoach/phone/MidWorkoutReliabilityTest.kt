package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What was done or typed during a workout stays, whatever arrives late or breaks in between. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MidWorkoutReliabilityTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val store get() = SessionStore(app)
    private val session = "reliable"

    private fun plan(exercise: String = "leg_press", sets: Int = 3) = WorkoutSnapshot(sessionId = session, routineId = "r", exerciseIndex = 0, setIndex = 0,
        plannedSets = List(sets) { PlannedSetSnapshot(0, exercise, it, 12, 30.0, false, restSeconds = 60, setId = "set-$it", attemptId = "try-$it", identityRequired = true) },
        performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = 1_000,
        pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())
    private fun begin(plan: WorkoutSnapshot = plan()) = assertTrue(store.saveActive(plan))
    private fun saved() = store.loadActive().getOrThrow()!!
    private fun record() = FinishedWorkoutStore(app).evidenceForSessions(setOf(session)).single().snapshot
    private fun controller(sent: MutableList<Pair<String, String>> = mutableListOf()) = PhoneSessionController(store) { path, payload -> sent += path to payload }
    private fun counted(set: Int, reps: Int, exercise: String = "leg_press", id: String = "done-$set") = WearSync.liveState(session, exercise, exercise, set, reps, 12, 30.0, 100,
        "SET_COMPLETE", false, completionId = id, setId = "set-$set", attemptId = "try-$set")
    private fun typed(set: Int, reps: Int, revision: Long, operation: ManualSetOperation = ManualSetOperation.EDIT, exercise: String = "leg_press", id: String = java.util.UUID.randomUUID().toString()) =
        ManualSetCommand(id, session, exercise, set, "set-$set", "try-$set", reps, revision, operation)
    private fun edit(which: String, next: Int?, reps: Int = -1, weight: Double? = null) = WatchWorkoutControl(java.util.UUID.randomUUID().toString(), WatchWorkoutAction.EDIT_SET,
        session, next?.let { "set-$it" }.orEmpty(), next?.let { "try-$it" }.orEmpty(), which = which, reps = reps, weightKg = weight)
    private fun apply(control: WatchWorkoutControl, at: Long) = store.applyWatchControl(control, at).getOrThrow().ack.status

    // --- Counts corrected by hand -----------------------------------------------------------------------------------------

    @Test fun deletingAnEarlierSetDoesNotLetAnOlderWatchCountReplaceThePhonesCorrection() {
        begin()
        controller().receiveCompletion(counted(0, 9), 2_000).getOrThrow()
        store.advanceAfterRest(3_000, skip = true).getOrThrow()
        store.applyManualSet(typed(1, 8, 0, ManualSetOperation.COMPLETE), 4_000).getOrThrow()   // revision 1, known to the watch
        assertEquals(ManualSetStatus.APPLIED, store.applyManualSet(typed(1, 10, 1), 5_000).getOrThrow().ack.status)
        controller().editPlan({ saved() }, PhonePlanEdit.RemoveSet(0, 0)).getOrThrow()
        val queued = WireCodec.encode(typed(1, 12, 1).toEnvelope(4_500, 4_500))
        val late = controller().receiveManual(queued, 6_000).getOrThrow()
        assertEquals(ManualSetStatus.CONFLICT, late.ack.status)
        assertEquals(10, saved().plannedSets.single { it.setId == "set-1" }.performedReps)
    }

    @Test fun aWristCompletionTypedBeforeAnEarlierSetWasRemovedStillCompletesTheSameSetOnce() {
        begin()
        controller().receiveCompletion(counted(0, 9), 2_000).getOrThrow()
        store.advanceAfterRest(3_000, skip = true).getOrThrow()
        val queued = WireCodec.encode(typed(1, 8, 0, ManualSetOperation.COMPLETE).toEnvelope(4_000, 4_000))
        controller().editPlan({ saved() }, PhonePlanEdit.RemoveSet(0, 0)).getOrThrow()
        assertEquals("set-1", saved().plannedSets[0].setId)

        assertEquals(ManualSetStatus.APPLIED, controller().receiveManual(queued, 5_000).getOrThrow().ack.status)
        val resting = saved()
        assertEquals(8, resting.plannedSets[0].performedReps)
        assertFalse(resting.plannedSets[1].completed)
        assertEquals(ManualSetStatus.DUPLICATE, controller().receiveManual(queued, 8_000).getOrThrow().ack.status)
        assertEquals(resting, saved())
    }

    @Test fun aCountCorrectedOnTheWristWhileTheRestRunsOutIsKept() {
        begin()
        controller().receiveCompletion(counted(0, 9), 2_000).getOrThrow()
        store.advanceAfterRest(62_000).getOrThrow()
        assertEquals(WorkoutPhase.WORKING, saved().phase)
        assertEquals(WatchWorkoutControlStatus.APPLIED, apply(edit("PREVIOUS", 1, reps = 11), 62_100))
        assertEquals(11, saved().plannedSets[0].performedReps)
        assertEquals(SetRepSource.MANUAL, saved().plannedSets[0].repSource)
        assertEquals(11, saved().performedReps["leg_press"])
        assertEquals(WorkoutPhase.WORKING, saved().phase); assertFalse(saved().plannedSets[1].completed)
    }

    @Test fun aCountCorrectedOnTheWristAsThePhonePausesTheRestIsKept() {
        begin()
        controller().receiveCompletion(counted(0, 9), 2_000).getOrThrow()
        store.setPaused(session, true, 10_000).getOrThrow()
        val before = saved()
        assertEquals(WatchWorkoutControlStatus.APPLIED, apply(edit("PREVIOUS", 1, reps = 11), 10_100))
        assertEquals(11, saved().plannedSets[0].performedReps)
        assertTrue(saved().paused); assertEquals(before.pausedRestRemainingMs, saved().pausedRestRemainingMs)
    }

    /** Offline, the finished count is delivered before the weight typed during that set. */
    @Test fun aWeightTypedOnTheWristDuringTheSetReachesItAlsoAfterItsCount() {
        begin()
        controller().receiveCompletion(counted(0, 9), 2_000).getOrThrow()
        val rest = saved().restEndAtMs
        assertEquals(WatchWorkoutControlStatus.APPLIED, apply(edit("CURRENT", 0, weight = 42.5), 2_100))
        assertEquals(42.5, saved().plannedSets[0].weightKg!!, 0.0)
        assertEquals(9, saved().plannedSets[0].performedReps); assertEquals(SetRepSource.WATCH, saved().plannedSets[0].repSource)
        assertEquals(30.0, saved().plannedSets[1].weightKg!!, 0.0)
        assertEquals(rest, saved().restEndAtMs)
    }

    /** Every tap on + is its own message; one that was lost is sent again after the later ones. */
    @Test fun aRetriedOlderWristEditDoesNotReplaceTheNewerOne() {
        begin()
        controller().receiveCompletion(counted(0, 9), 2_000).getOrThrow()
        fun tap(reps: Int, seq: Long) = edit("PREVIOUS", 1, reps = reps).copy(seq = seq)
        apply(tap(11, 2), 2_200)
        apply(edit("PREVIOUS", 1, weight = 35.0).copy(seq = 1), 2_300)   // another field: both stand
        apply(tap(10, 1), 5_200)
        assertEquals(11, saved().plannedSets[0].performedReps); assertEquals(35.0, saved().plannedSets[0].weightKg!!, 0.0)
        assertEquals(WatchWorkoutControlStatus.APPLIED, apply(tap(8, 3), 5_300)); assertEquals(8, saved().plannedSets[0].performedReps)
    }

    @Test fun anEditForASetThatWasUndoneOrDeletedStillChangesNothing() {
        begin()
        controller().receiveCompletion(counted(0, 9), 2_000).getOrThrow()
        controller().editPlan({ saved() }, PhonePlanEdit.RemoveSet(0, 0)).getOrThrow()
        val before = saved()
        assertEquals(WatchWorkoutControlStatus.STALE, apply(edit("CURRENT", 0, weight = 42.5), 2_100))
        assertEquals(WatchWorkoutControlStatus.STALE, apply(edit("PREVIOUS", 1, reps = 5), 2_200))
        assertEquals(before, saved())
    }

    @Test fun deletingTheOnlyLinkedSetOfAnExerciseLeavesNoOpenSetBehind() {
        fun set(e: Int, s: Int, done: Boolean, group: String?) = PlannedSetSnapshot(e, "leg_press", s, 12, 30.0, done, performedReps = if (done) 9 else null,
            repSource = if (done) SetRepSource.WATCH else null, setId = "e$e-$s", attemptId = "a$e-$s", identityRequired = true, superset = group)
        begin(plan().copy(exerciseIndex = 1, setIndex = 1, plannedSets = listOf(set(0, 0, true, "s1"), set(0, 1, false, "s1"),
            set(1, 0, true, null), set(1, 1, false, "s1"), set(2, 0, false, "s1"), set(2, 1, false, "s1"))))
        controller().editPlan({ saved() }, PhonePlanEdit.RemoveSet(1, 1)).getOrThrow()
        val offered = mutableListOf<String>()
        while (true) {
            val next = WorkoutSessionReducer.nextPendingSet(saved()) ?: break
            offered += next.setId
            store.completeSet(SetCompletionEvent(session, next.exerciseId, next.setIndex, 5, 9_000, 0, SetRepSource.WATCH, next.setId, next.attemptId)).getOrThrow()
            store.advanceAfterRest(9_000, skip = true).getOrThrow()
        }
        assertEquals(setOf("e0-1", "e2-0", "e2-1"), offered.toSet())
    }

    // --- Finishing --------------------------------------------------------------------------------------------------------

    private fun finish(minutes: Int = 10) {
        FinishedWorkoutStore(app).finish(saved(), "운동", minutes)
        assertTrue(store.clearActive(session))
    }

    @Test fun aSetTheWatchCountedBeforeTheFinishReachesTheRecordOnceWhenItArrivesLate() {
        begin()
        controller().receiveCompletion(counted(0, 9), 2_000).getOrThrow()
        store.advanceAfterRest(3_000, skip = true).getOrThrow()
        val late = counted(1, 7)   // the link is down: the phone finishes without it
        finish()
        assertFalse(record().plannedSets[1].completed)
        val sent = mutableListOf<Pair<String, String>>()
        repeat(2) { controller(sent).receiveCompletion(late, 9_000).getOrThrow() }
        assertEquals(listOf(WearSync.PATH_SET_ACK, WearSync.PATH_SET_ACK), sent.map { it.first })
        assertEquals(listOf(9, 7, null), record().plannedSets.map { it.performedReps })
        assertEquals(listOf(true, true, false), record().plannedSets.map { it.completed })
        assertEquals(SetRepSource.WATCH, record().plannedSets[1].repSource)
        val log = WorkoutLogStore(app).load().single()
        assertEquals(2, log.sets); assertEquals(30.0 * 16, log.volumeKg, 0.001)
        assertEquals(1, ExerciseHistoryStore(app).load().all.count { it.sessionId == session })
        assertNull(store.loadActive().getOrThrow())
    }

    @Test fun retryAfterInterruptedHistoryWriteRepairsTheSummaryBeforeAcknowledging() {
        begin()
        controller().receiveCompletion(counted(0, 9), 2_000).getOrThrow()
        finish()
        val prefs = app.getSharedPreferences("exercise-history", Context.MODE_PRIVATE)
        val interrupt = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            error("interrupted between exercise history and workout summary")
        }
        val sent = mutableListOf<Pair<String, String>>()
        val late = counted(1, 7)
        prefs.registerOnSharedPreferenceChangeListener(interrupt)
        try {
            assertTrue(controller(sent).receiveCompletion(late, 9_000).isFailure)
        } finally {
            prefs.unregisterOnSharedPreferenceChangeListener(interrupt)
        }
        assertTrue(sent.isEmpty())
        assertEquals(7, record().plannedSets[1].performedReps)
        assertEquals(1, WorkoutLogStore(app).load().single().sets)
        controller(sent).receiveCompletion(late, 10_000).getOrThrow()
        assertEquals(2, WorkoutLogStore(app).load().single().sets)
        assertEquals(1, ExerciseHistoryStore(app).load().all.count { it.sessionId == session })
        assertEquals(WearSync.PATH_SET_ACK, sent.single().first)
    }

    @Test fun aLateCountNeverChangesARecordedSetADeletedRecordOrADiscardedWorkout() {
        begin()
        store.applyManualSet(typed(0, 8, 0, ManualSetOperation.COMPLETE), 2_000).getOrThrow()
        finish()
        controller().receiveCompletion(counted(0, 12), 9_000).getOrThrow()
        assertEquals(8, record().plannedSets[0].performedReps); assertEquals(SetRepSource.MANUAL, record().plannedSets[0].repSource)
        FinishedWorkoutStore(app).delete(session)
        controller().receiveCompletion(counted(1, 12), 9_500).getOrThrow()
        assertTrue(FinishedWorkoutStore(app).allEvidence().isEmpty()); assertTrue(WorkoutLogStore(app).load().isEmpty())
    }

    @Test fun aLateEditCannotCompleteAnOpenSetOrOverwriteThePhonesManualCount() {
        begin()
        store.applyManualSet(typed(0, 8, 0, ManualSetOperation.COMPLETE), 2_000).getOrThrow()
        finish()
        fun deliver(command: ManualSetCommand) = controller().receiveManual(
            WireCodec.encode(command.toEnvelope(1, 1)), 9_000).getOrThrow().ack.status
        assertEquals(ManualSetStatus.NO_SESSION, deliver(typed(1, 6, 0)))
        assertFalse(record().plannedSets[1].completed)
        assertEquals(ManualSetStatus.NO_SESSION, deliver(typed(0, 12, 0)))
        assertEquals(8, record().plannedSets[0].performedReps)
        assertEquals(1, WorkoutLogStore(app).load().single().sets)
    }

    @Test fun aLateCompletionCannotReplaceAMeasuredSetAfterTheWorkoutEnds() {
        begin()
        controller().receiveCompletion(counted(0, 9), 2_000).getOrThrow()
        finish()
        val late = WireCodec.encode(typed(0, 7, 0, ManualSetOperation.COMPLETE).toEnvelope(1, 1))
        controller().receiveManual(late, 9_000).getOrThrow()
        assertEquals(9, record().plannedSets[0].performedReps)
        assertEquals(1, WorkoutLogStore(app).load().single().sets)
    }

    @Test fun aLateEditCanStillCorrectACompletedMeasuredSet() {
        begin()
        controller().receiveCompletion(counted(0, 9), 2_000).getOrThrow()
        finish()
        val edit = WireCodec.encode(typed(0, 8, 0).toEnvelope(1, 1))
        assertEquals(ManualSetStatus.APPLIED, controller().receiveManual(edit, 9_000).getOrThrow().ack.status)
        assertEquals(8, record().plannedSets[0].performedReps)
        assertEquals(SetRepSource.MANUAL, record().plannedSets[0].repSource)
    }

    @Test fun aCountTypedOnTheWatchBeforeTheFinishReachesTheRecordWhenItArrivesLate() {
        begin()
        controller().receiveCompletion(counted(0, 9), 2_000).getOrThrow()
        store.advanceAfterRest(3_000, skip = true).getOrThrow()
        val late = WireCodec.encode(typed(1, 6, 0, ManualSetOperation.COMPLETE).toEnvelope(1, 1))
        finish()
        val sent = mutableListOf<Pair<String, String>>()
        repeat(2) { controller(sent).receiveManual(late, 9_000).getOrThrow() }
        assertEquals(6, record().plannedSets[1].performedReps); assertEquals(SetRepSource.MANUAL, record().plannedSets[1].repSource)
        assertEquals(listOf(ManualSetStatus.APPLIED, ManualSetStatus.APPLIED), sent.map { ManualSetAck.decode(it.second).status })
        assertEquals(2, WorkoutLogStore(app).load().single().sets)
        controller().receiveCompletion(counted(1, 12), 9_500).getOrThrow()
        assertEquals(6, record().plannedSets[1].performedReps)
    }

    /** Ending the workout and a late analysis run on two threads and take the same two locks. */
    @Test fun endingTheWorkoutWhileAnAnalysisArrivesDoesNotHang() {
        begin()
        val held = java.util.concurrent.CountDownLatch(1)
        val analysis = kotlin.concurrent.thread(start = false, isDaemon = true) { FinishedWorkoutStore(app).reconcile(session) }
        val ending = kotlin.concurrent.thread(isDaemon = true) {
            synchronized(WorkoutRuntimeLock.monitor) {
                held.countDown()
                while (analysis.state != Thread.State.BLOCKED) Thread.sleep(5)
                FinishedWorkoutStore(app).has(session)
            }
        }
        held.await(); analysis.start()
        ending.join(10_000); analysis.join(10_000)
        assertFalse("ending hangs", ending.isAlive); assertFalse(analysis.isAlive)
    }

    @Test fun unmeasuredClockEightSecondsAhead() {
        begin()
        controller().receiveCompletion(counted(0, 9), 2_000).getOrThrow()
        store.advanceAfterRest(3_000, skip = true).getOrThrow()
        val fields = WearSync.parse(counted(1, 7)).toMutableList()
        val countedAt = System.currentTimeMillis() - 1_000
        finish()
        val receivedAt = System.currentTimeMillis() + 10_000
        fields[11] = (countedAt + 8_000).toString()
        WearSync.withCompletionAge(fields, receivedAt + 8_000)
        val sent = mutableListOf<Pair<String, String>>()
        controller(sent).receiveCompletion(fields.joinToString("|"), receivedAt).getOrThrow()
        assertEquals(WearSync.PATH_SET_ACK, sent.single().first)
        assertEquals(7, record().plannedSets[1].performedReps)
    }

    @Test fun unmeasuredClockBehindDoesNotAdmitASetDoneAfterFinish() {
        begin()
        controller().receiveCompletion(counted(0, 9), 2_000).getOrThrow()
        finish()
        val receivedAt = System.currentTimeMillis() + 12_000
        val fields = WearSync.parse(counted(1, 7)).toMutableList()
        fields[11] = (receivedAt - 9_000).toString()
        WearSync.withCompletionAge(fields, receivedAt - 8_000)
        controller().receiveCompletion(fields.joinToString("|"), receivedAt).getOrThrow()
        assertFalse(record().plannedSets[1].completed)
    }

    /** The watch can go on for a moment after a finish it has not heard of; that is not part of the workout. */
    @Test fun aCountMadeAfterTheFinishIsNotAddedToTheRecord() {
        begin()
        controller().receiveCompletion(counted(0, 9), 2_000).getOrThrow()
        finish()
        val fields = WearSync.parse(counted(1, 3)).toMutableList().also { it[11] = (System.currentTimeMillis() + 60_000).toString() }
        controller().receiveCompletion(fields.joinToString("|"), 9_000).getOrThrow()
        assertFalse(record().plannedSets[1].completed)
    }

    @Test fun aFinishedArmIsRecordedWhenTheWorkoutEndsBeforeTheOtherOne() {
        begin(plan("single_arm_dumbbell_curl"))
        controller().receiveCompletion(counted(0, 9, "single_arm_dumbbell_curl"), 2_000).getOrThrow()
        assertTrue(saved().plannedSets[0].unilateral!!.holdsRest)
        finish()
        val set = record().plannedSets[0]
        assertTrue(set.completed); assertEquals(9, set.performedReps); assertEquals(SetRepSource.WATCH, set.repSource)
        assertEquals(UnilateralStage.WATCH_SIDE_ONLY, set.unilateral!!.stage); assertNull(set.unilateral!!.otherReps)
        assertEquals(1, WorkoutLogStore(app).load().single().sets)
    }

    @Test fun aRecordEditCutShortNeverTakesTheWorkoutOffTheList() {
        begin()
        store.applyManualSet(typed(0, 8, 0, ManualSetOperation.COMPLETE), 2_000).getOrThrow()
        finish()
        // The process dies at the first write after the edited record itself is saved.
        val dying = object : android.content.ContextWrapper(app) {
            var writes = 0
            override fun getSharedPreferences(name: String?, mode: Int) = super.getSharedPreferences(name, mode).also {
                if (name == "exercise-history" && ++writes > 3) error("process died")
            }
        }
        runCatching { FinishedWorkoutStore(dying).editSets(session, mapOf((0 to 0) to RecordSetEdit(reps = 10))) }
        assertEquals(10, record().plannedSets[0].performedReps)
        assertEquals(listOf(session), WorkoutLogStore(app).load().map { it.sessionId })
        FinishedWorkoutStore(app).replay()
        assertEquals(300.0, WorkoutLogStore(app).load().single().volumeKg, 0.001)
        assertEquals(10, ExerciseHistoryStore(app).load().all.single().sets.first().reps)
    }

    // --- Clock ------------------------------------------------------------------------------------------------------------

    @org.junit.Before fun phoneCountsItsBoots() { android.provider.Settings.Global.putInt(app.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 7) }

    @Test fun phaseTimesFollowTheSameClockAsTheActiveWorkout() {
        val times = WorkoutTimeStore(app)
        for (jump in listOf(300_000L, -300_000L)) {
            val id = "phase-$jump"
            val start = System.currentTimeMillis()
            begin(plan().copy(sessionId = id, startedAtMs = start))
            val moved = jumped(jump).loadActive().getOrThrow()!!
            times.close(id, moved.startedAtMs + 60_000)
            assertEquals(60_000L, times.read(id)!!.getLong("working_ms"))
            assertTrue(store.clearActive(id))
        }
    }

    @Test fun aPartialPhaseLogStillStartsAtItsFirstObservationAfterAClockJump() {
        val start = 1_000_000L
        val times = WorkoutTimeStore(app)
        val workout = plan().copy(startedAtMs = start)
        times.record(workout, start + 10_000)
        val moved = workout.copy(startedAtMs = start + 300_000)
        times.record(moved, moved.startedAtMs + 40_000)
        times.close(session, moved.startedAtMs + 60_000)
        assertEquals(50_000L, times.read(session)!!.getLong("working_ms"))
        assertTrue(times.read(session)!!.getBoolean("partial"))
    }

    @Test fun rebootKeepsRestAndCardioOnTheWallClock() {
        val now = System.currentTimeMillis()
        val base = plan().copy(startedAtMs = now - 60_000)
        begin(base.copy(phase = WorkoutPhase.RESTING, restEndAtMs = now + 40_000))
        android.provider.Settings.Global.putInt(app.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 8)
        val after = SessionStore(app) { 0L }
        assertEquals(now + 40_000, after.loadActive().getOrThrow()!!.restEndAtMs)
        assertTrue(after.clearActive(session))
        val cardio = CardioRecord(java.util.UUID.randomUUID().toString(), now - 60_000, 60_000, CardioSettings(CardioMachine.TREADMILL), null, 0, null).asSnapshot()
        begin(cardio.copy(plannedSets = listOf(cardio.plannedSets.single().copy(completed = false, cardioRecord = null))))
        android.provider.Settings.Global.putInt(app.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 9)
        assertEquals(65_000L, SetClock.holdElapsedMs(SessionStore(app) { 0L }.loadActive().getOrThrow()!!, now + 5_000))
    }

    @Test fun aRestartOfThePhoneIsNotAClockChange() {
        begin(plan().copy(startedAtMs = System.currentTimeMillis() - 600_000))
        val before = saved()
        android.provider.Settings.Global.putInt(app.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 8)
        assertEquals(before, jumped(500_000).loadActive().getOrThrow())
    }

    /** The wall clock jumps by [ms] while the time since boot goes on. */
    private fun jumped(ms: Long) = SessionStore(app) { android.os.SystemClock.elapsedRealtime() - ms }

    @Test fun aClockSetForwardOrBackKeepsTheRestAndTheElapsedTime() {
        for (jump in listOf(3 * 3_600_000L, -3 * 3_600_000L)) {
            val now = System.currentTimeMillis()
            val base = plan().copy(sessionId = "clock$jump", startedAtMs = now - 600_000)
            begin(base.copy(phase = WorkoutPhase.RESTING, restEndAtMs = now + 40_000))
            val after = jumped(jump)
            val moved = after.loadActive().getOrThrow()!!
            assertEquals(now + 40_000 + jump, moved.restEndAtMs, 100.0); assertEquals(now - 600_000 + jump, moved.startedAtMs, 100.0)
            assertTrue(after.takeClockMoved()); assertFalse(after.takeClockMoved())
            assertNull(after.advanceAfterRest(now + jump + 39_000).getOrThrow())
            assertNotNull(after.advanceAfterRest(now + jump + 41_000).getOrThrow())
            assertTrue(after.clearActive(base.sessionId))
        }
    }

    @Test fun aClockSetForwardDoesNotCompleteTheOtherArmOrAHandCountedSet() {
        val now = System.currentTimeMillis()
        val arm = plan("single_arm_dumbbell_curl")
        begin(arm.copy(startedAtMs = now - 60_000, plannedSets = arm.plannedSets.mapIndexed { i, s -> if (i > 0) s else s.copy(unilateral =
            UnilateralProgress(UnilateralStage.OTHER_SIDE_WORKING, 9, SetRepSource.WATCH, firstSideDurationMs = 30_000, otherStartedAtMs = now)) }))
        val after = jumped(3_600_000)
        assertNull(after.advanceOtherSide(now + 3_600_000 + 5_000).getOrThrow())
        assertNotNull(after.advanceOtherSide(now + 3_600_000 + 46_000).getOrThrow())
    }

    @Test fun aScreenWithTimesFromBeforeTheClockChangeCannotPutThemBack() {
        val now = System.currentTimeMillis()
        begin(plan().copy(startedAtMs = now - 600_000))
        val screen = jumped(0); val old = screen.loadActive().getOrThrow()!!
        jumped(3_600_000).loadActive().getOrThrow()
        assertFalse(screen.saveActive(old))
    }

    private fun assertEquals(expected: Long, actual: Long, tolerance: Double) = assertEquals(expected.toDouble(), actual.toDouble(), tolerance)
}
