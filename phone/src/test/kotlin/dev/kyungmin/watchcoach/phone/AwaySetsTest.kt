package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What the watch did out of reach is stored once, and the phone goes to where the watch is unless somebody chose otherwise. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AwaySetsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store by lazy { SessionStore(app) }
    private val sent = mutableListOf<Pair<String, String>>()
    private val controller by lazy { PhoneSessionController(store) { path, payload -> sent += path to payload } }
    private val now = System.currentTimeMillis()

    private fun set(exercise: Int, id: String, index: Int) = PlannedSetSnapshot(exercise, id, index, 8, 20.0, false, exerciseName = id, restSeconds = 60,
        setId = "s$exercise$index", attemptId = "a$exercise$index", identityRequired = true)
    private fun begin(sets: List<PlannedSetSnapshot> = listOf(set(0, "dumbbell_curl", 0), set(0, "dumbbell_curl", 1), set(0, "dumbbell_curl", 2), set(1, "cable_pushdown", 0)),
                      change: (WorkoutSnapshot) -> WorkoutSnapshot = { it }) = assertTrue(store.saveActive(change(WorkoutSnapshot(sessionId = "w", routineId = "r",
        exerciseIndex = 0, setIndex = 0, plannedSets = sets, performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
        paused = false, startedAtMs = now - 600_000, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap()))))
    private fun done(set: String, reps: Int, attempt: String = "a" + set.drop(1), id: String = "done-$set", exercise: String = "dumbbell_curl", at: Long = now - 10_000) =
        AwayEntry.Done(id, set, attempt, at, exercise, set.last().digitToInt(), reps, SetRepSource.WATCH, null, null, null)
    private fun away(at: String, phase: AwayPhase, vararg entries: AwayEntry, seq: Long = 10, reps: Int = 0, restEnd: Long = 0) =
        controller.receiveAway(AwayReport("w", seq, at, if (at.isEmpty()) "" else "a" + at.drop(1), phase, restEnd, reps = reps, entries = entries.toList()).encode(), now).getOrThrow()
    private fun saved() = store.loadActive().getOrThrow()!!
    private fun reps() = saved().plannedSets.filter { it.completed }.associate { it.setId to it.performedReps }
    private fun answer() = AwayAck.decode(sent.last { it.first == WearSync.PATH_AWAY_ACK }.second)
    private fun next() = WorkoutSessionReducer.nextPendingSet(saved())?.setId

    @Test fun twoSetsLaterThePhoneIsWhereTheWatchIs() {
        begin()
        away("s02", AwayPhase.RESTING, done("s00", 8), done("s01", 7), restEnd = now + 30_000)
        assertEquals(mapOf("s00" to 8, "s01" to 7), reps())
        assertEquals("s02", next()); assertEquals(WorkoutPhase.RESTING, saved().phase); assertEquals(now + 30_000, saved().restEndAtMs)
        assertEquals("w:s01:a01", saved().lastCompletedSetKey); assertTrue(answer().here)
        val sync = WearSync.parse(sent.last { it.first == WearSync.PATH_COMMAND }.second)
        assertEquals("s02", sync[13]); assertEquals("RESTING", sync[11])
    }

    @Test fun aSetDoneAwayMovesTheEndOfTheWorkout() {
        begin()
        away("s02", AwayPhase.RESTING, done("s00", 8, at = now - 300_000), done("s01", 7, at = now - 120_000), restEnd = now + 30_000)
        assertEquals(480_000L, WorkoutElapsed.lastCompletedActiveMs(saved()))
    }

    @Test fun aRepeatedReportChangesNothingAndDoesNotGoBack() {
        begin()
        away("s01", AwayPhase.RESTING, done("s00", 8), restEnd = now + 1)
        assertNotNull(controller.advanceRest(now + 5).getOrThrow()); assertEquals(WorkoutPhase.WORKING, saved().phase)
        away("s01", AwayPhase.RESTING, done("s00", 8), restEnd = now + 1)
        assertEquals(WorkoutPhase.WORKING, saved().phase); assertEquals(mapOf("s00" to 8), reps()); assertTrue(answer().here)
    }

    @Test fun aCountDeliveredBeforeTheAnswerWasLostIsNotTakenAgainAfterAnUndo() {
        begin()
        controller.receiveCompletion(WearSync.liveState("w", "dumbbell_curl", "x", 0, 8, 8, 20.0, 0, "SET_COMPLETE", false, completionId = "done-s00", setId = "s00", attemptId = "a00"), now).getOrThrow()
        val undone = saved(); assertTrue(store.saveActive(undone.copy(setIndex = 0, phase = WorkoutPhase.WORKING, restEndAtMs = 0, lastCompletedSetKey = null,
            plannedSets = undone.plannedSets.map { if (it.setId == "s00") it.copy(completed = false, performedReps = null, repSource = null, attemptId = "again") else it })))
        away("s01", AwayPhase.WORKING, done("s00", 8))
        assertTrue(reps().isEmpty()); assertFalse(answer().here)
    }

    @Test fun theSetTickedOnThePhoneKeepsItsCount() {
        begin()
        store.applyManualSet(ManualSetCommand("c", "w", "dumbbell_curl", 0, "s00", "a00", 10, 0, ManualSetOperation.COMPLETE), now).getOrThrow()
        away("s02", AwayPhase.WORKING, done("s00", 8), done("s01", 7), reps = 2)
        assertEquals(mapOf("s00" to 10, "s01" to 7), reps()); assertEquals("s02", next()); assertEquals(WorkoutPhase.WORKING, saved().phase); assertTrue(answer().here)
    }

    @Test fun anotherExerciseChosenOnThePhoneStaysChosenAndNoCountIsLost() {
        // Leaving s00 on the phone gave it a new attempt.
        begin { it.copy(exerciseIndex = 1, plannedSets = it.plannedSets.map { set -> if (set.setId == "s00") set.copy(attemptId = "left") else set }) }
        away("s02", AwayPhase.WORKING, done("s00", 8), done("s01", 7), reps = 3)
        assertEquals(mapOf("s00" to 8, "s01" to 7), reps()); assertEquals("s10", next()); assertFalse(answer().here)
    }

    @Test fun aSetAddedOnThePhoneComesNextAndARemovedOneStaysRemoved() {
        begin(listOf(set(0, "dumbbell_curl", 0), set(0, "dumbbell_curl", 1).copy(setId = "new", attemptId = "new"), set(1, "cable_pushdown", 0)))
        away("s10", AwayPhase.RESTING, done("s00", 8), done("s01", 7), restEnd = now + 30_000)
        assertEquals(mapOf("s00" to 8), reps()); assertEquals("new", next()); assertFalse(answer().here)
    }

    @Test fun reorderedReconnectReportsKeepTheSupersetAtTheSameRoundAfterPlanEdits() {
        val edits = listOf(null, PhonePlanEdit.AddSet(0), PhonePlanEdit.RemoveSet(1, 1))
        val deliveries = listOf(listOf(0, 1), listOf(1, 0), listOf(1), listOf(0, 1, 1, 0))
        for ((editIndex, edit) in edits.withIndex()) for ((order, delivery) in deliveries.withIndex()) {
            for (recreate in listOf(false, true)) {
                val session = "superset-$editIndex-$order-$recreate"
                begin(listOf(
                    set(0, "dumbbell_curl", 0), set(0, "dumbbell_curl", 1),
                    set(1, "cable_pushdown", 0), set(1, "cable_pushdown", 1),
                ).map { it.copy(superset = "pair") }) { it.copy(sessionId = session) }

                // These are cumulative reports from the watch. The last report also contains the wrist correction.
                val round = listOf(done("s00", 8), done("s10", 7, exercise = "cable_pushdown"))
                val reports = listOf(
                    AwayReport(session, 10, "s01", "a01", AwayPhase.RESTING, now - 1, entries = round),
                    AwayReport(session, 11, "s01", "a01", AwayPhase.WORKING, reps = 1,
                        entries = round + AwayEntry.Edit("edit-$session", "s10", "a10", now - 500, true, 9, 25.0)),
                )
                if (edit != null) controller.editPlan(::saved, edit).getOrThrow()
                sent.clear()
                var receiver = controller
                delivery.forEach { index ->
                    if (recreate) receiver = PhoneSessionController(SessionStore(app)) { path, body -> sent += path to body }
                    receiver.receiveAway(reports[index].encode(), now).getOrThrow()
                }

                val after = saved()
                assertEquals(session, mapOf("s00" to 8, "s10" to 9), reps())
                assertEquals(session, 25.0, after.plannedSets.single { it.setId == "s10" }.weightKg!!, 0.0)
                assertEquals(session, WorkoutPhase.WORKING, after.phase)
                assertEquals(session, 0L, after.restEndAtMs)
                assertEquals(session, if (editIndex == 1) 5 else if (editIndex == 2) 3 else 4, after.plannedSets.size)
                assertEquals(session, "s01", next())
                val sync = WearSync.parse(sent.last { it.first == WearSync.PATH_COMMAND }.second)
                assertEquals(session, "s01", sync[13])
                assertEquals(session, "WORKING", sync[11])
                assertTrue(store.clearActive(session))
            }
        }
    }

    @Test fun aLateCorrectionIsSavedOnceEvenIfTheAcknowledgementIsLost() {
        begin()
        val finished = FinishedWorkoutStore(app)
        val snapshot = saved()
        finished.finish(snapshot.copy(plannedSets = snapshot.plannedSets.map {
            if (it.setId == "s00") it.copy(completed = true, performedReps = 8, repSource = SetRepSource.WATCH) else it
        }), "운동", 10)
        assertTrue(store.clearActive("w"))
        val edit = AwayEntry.Edit("edit-1", "s00", "a00", now - 1000, true, 9, 25.0)
        away("", AwayPhase.WAITING, edit)
        fun first() = finished.evidenceForSessions(setOf("w")).single().snapshot.plannedSets.first()
        assertEquals(9, first().performedReps)
        assertEquals(25.0, first().weightKg!!, 0.0)
        assertEquals(SetRepSource.MANUAL, first().repSource)
        assertTrue(answer().here)
        assertTrue(finished.editSets("w", mapOf((0 to 0) to RecordSetEdit(reps = 11, weightKg = 30.0))))
        away("", AwayPhase.WAITING, edit)
        assertEquals(11, first().performedReps)
        assertEquals(30.0, first().weightKg!!, 0.0)
    }

    @Test fun lateSetsKeepTheirTimingAndBothArmsAndRespectPhoneEdits() {
        begin(listOf(set(0, "single_arm_dumbbell_curl", 0), set(0, "single_arm_dumbbell_curl", 1)))
        val finished = FinishedWorkoutStore(app)
        val snapshot = saved()
        finished.finish(snapshot.copy(plannedSets = snapshot.plannedSets.map {
            if (it.setId == "s00") it.copy(completed = true, performedReps = 8, repSource = SetRepSource.WATCH,
                unilateral = UnilateralProgress(UnilateralStage.BOTH_COMPLETE, 8, SetRepSource.WATCH, 8, SetRepSource.WATCH)) else it
        }), "운동", 10)
        assertTrue(store.clearActive("w"))
        assertTrue(finished.editSets("w", mapOf((0 to 0) to RecordSetEdit(weightKg = 30.0, reps = 11))))
        val arm = UnilateralProgress(UnilateralStage.BOTH_COMPLETE, 8, SetRepSource.WATCH, 7, SetRepSource.MANUAL)
        away("", AwayPhase.WAITING,
            AwayEntry.Edit("edit-1", "s00", "a00", now - 1000, true, 9, 25.0),
            AwayEntry.Edit("edit-2", "s01", "a01", now - 1000, false, null, 15.0),
            done("s01", 8, exercise = "single_arm_dumbbell_curl").copy(unilateral = arm, completedDurationMs = 20_000),
            AwayEntry.Edit("edit-3", "s01", "a01", now - 500, true, 9, null))
        val sets = finished.evidenceForSessions(setOf("w")).single().snapshot.plannedSets
        assertEquals(11, sets[0].performedReps)
        assertEquals(30.0, sets[0].weightKg!!, 0.0)
        assertEquals(15.0, sets[1].weightKg!!, 0.0)
        assertEquals(9, sets[1].performedReps)
        assertEquals(7, sets[1].unilateral?.otherReps)
        assertEquals(20_000L, sets[1].completedDurationMs)
    }

    @Test fun aFinishedWorkoutGetsTheSetsOnce() {
        begin()
        val snapshot = saved()
        FinishedWorkoutStore(app).finish(snapshot.copy(plannedSets = snapshot.plannedSets.map { if (it.setId == "s02") it.copy(completed = true, performedReps = 5, repSource = SetRepSource.MANUAL) else it }), "운동", 10)
        assertTrue(store.clearActive("w"))
        repeat(2) { away("", AwayPhase.WAITING, done("s00", 8), done("s01", 7)) }
        val record = FinishedWorkoutStore(app).evidenceForSessions(setOf("w")).single().snapshot
        assertEquals(mapOf("s00" to 8, "s01" to 7, "s02" to 5), record.plannedSets.filter { it.completed }.associate { it.setId to it.performedReps })
        assertTrue(answer().here)
    }

    @Test fun aCorrectionTypedAloneCountsAndASecondArmIsKept() {
        begin(listOf(set(0, "single_arm_dumbbell_curl", 0), set(0, "single_arm_dumbbell_curl", 1)))
        val arm = UnilateralProgress(UnilateralStage.BOTH_COMPLETE, 8, SetRepSource.WATCH, 8, SetRepSource.MANUAL)
        away("s01", AwayPhase.RESTING, done("s00", 8, exercise = "single_arm_dumbbell_curl").copy(unilateral = arm),
            AwayEntry.Edit("e", "s00", "a00", now - 5_000, true, 9, 25.0), restEnd = now + 5_000)
        val set = saved().plannedSets[0]
        assertEquals(9, set.performedReps); assertEquals(25.0, set.weightKg!!, 0.0); assertEquals(UnilateralStage.BOTH_COMPLETE, set.unilateral?.stage); assertEquals("s01", next())
    }

    @Test fun theFirstArmDoneAloneGoesOnHere() {
        begin(listOf(set(0, "single_arm_dumbbell_curl", 0), set(0, "single_arm_dumbbell_curl", 1)))
        val arm = UnilateralProgress(UnilateralStage.OTHER_SIDE_WORKING, 8, SetRepSource.WATCH, firstSideDurationMs = 20_000, otherStartedAtMs = now - 3_000)
        controller.receiveAway(AwayReport("w", 10, "s00", "a00", AwayPhase.WORKING, reps = 8, unilateral = arm).encode(), now).getOrThrow()
        assertEquals(UnilateralStage.OTHER_SIDE_WORKING, saved().plannedSets[0].unilateral?.stage); assertEquals(8, saved().plannedSets[0].unilateral?.watchReps); assertTrue(answer().here)
    }

    @Test fun aPauseOnThePhoneStandsWhileTheWatchOnlyWaitsInTheSet() {
        begin { it.copy(paused = true, phase = WorkoutPhase.PAUSED, pausedSinceMs = now - 5_000) }
        away("s00", AwayPhase.WORKING); assertTrue(saved().paused)
        away("s00", AwayPhase.WORKING, seq = 11, reps = 3); assertFalse(saved().paused)
    }

    @Test fun thePlanGoesOutOnlyWhenASetChangedAndAnOldWatchIsNotFlooded() {
        begin(); val sender = WatchPlanSender(app)
        val first = WatchPlan.decode(sender.due()!!)
        WatchPlanSender.held(app, first.fingerprint); assertNull(sender.due())
        store.applyManualSet(ManualSetCommand("c", "w", "dumbbell_curl", 0, "s00", "a00", 10, 0, ManualSetOperation.COMPLETE), now).getOrThrow()
        assertTrue(WatchPlan.decode(sender.due()!!).snapshot.plannedSets[0].completed)
        assertEquals(4, (1..20).count { sender.due() != null })
    }
}
