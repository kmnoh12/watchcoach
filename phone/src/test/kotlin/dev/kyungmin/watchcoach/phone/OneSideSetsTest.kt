package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.ui.RecordEditRow
import dev.kyungmin.watchcoach.phone.ui.recordEdits
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Editing a finished one-side set and "남은 세트 완료" keep each side's own count and never give one to a side not done. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OneSideSetsTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val leg = "standing_leg_curl"

    private fun open(index: Int, side: UnilateralProgress? = UnilateralProgress(), id: String = leg) =
        PlannedSetSnapshot(0, id, index, 10, 20.0, false, restSeconds = 60, setId = "s$index", attemptId = "a$index",
            identityRequired = true, unilateral = side)
    private fun done(index: Int, reps: Int?, side: UnilateralProgress?, source: SetRepSource? = SetRepSource.WATCH) =
        open(index, side).copy(completed = true, performedReps = reps, repSource = source)
    private fun snapshot(vararg sets: PlannedSetSnapshot, id: String = "w") = WorkoutSnapshot(sessionId = id, routineId = "r",
        exerciseIndex = 0, setIndex = 0, plannedSets = sets.toList(), performedReps = emptyMap(), phase = WorkoutPhase.WORKING,
        restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = 1_000, pausedSinceMs = 0, totalPausedMs = 0,
        lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())
    private fun ids(s: WorkoutSnapshot) = s.plannedSets.filter { !it.completed }.map { it.setId to it.attemptId }

    // --- "남은 세트 완료"

    @Test fun eachSideIsAskedAndAZeroMeansThatSideWasNotDone() {
        val s = snapshot(open(0), open(1))
        val asked = bulkCounts(s, ids(s), askOther = true)
        assertEquals(listOf(null, "반대쪽 다리", null, "반대쪽 다리"), asked.map { it.side })
        assertEquals(listOf(1, 1, 2, 2), asked.map { it.setNumber })
        val sets = bulkCompleted(s, asked, listOf(12, 11, 9, 0)).plannedSets
        assertTrue(sets.all { it.completed && it.repSource == SetRepSource.MANUAL })
        assertEquals(listOf(12, 9), sets.map { it.performedReps })
        assertEquals(UnilateralStage.BOTH_COMPLETE, sets[0].unilateral!!.stage); assertEquals(11, sets[0].unilateral!!.otherReps)
        assertEquals(UnilateralStage.WATCH_SIDE_ONLY, sets[1].unilateral!!.stage); assertNull(sets[1].unilateral!!.otherReps)
    }

    @Test fun oneArmOnlySettingAsksOneSideAndRecordsOnlyThat() {
        val s = snapshot(open(0))
        val asked = bulkCounts(s, ids(s), askOther = false)
        assertEquals(1, asked.size)
        assertEquals(UnilateralStage.WATCH_SIDE_ONLY, bulkCompleted(s, asked, listOf(10)).plannedSets.single().unilateral!!.stage)
    }

    @Test fun aSideTheWatchCountedIsKeptAndOnlyTheOtherIsAsked() {
        val half = UnilateralProgress(UnilateralStage.OTHER_SIDE_WORKING, 13, SetRepSource.WATCH, firstSideDurationMs = 20_000, otherStartedAtMs = 5)
        val s = snapshot(open(0, half), open(1))
        val asked = bulkCounts(s, ids(s), askOther = false)
        assertEquals(listOf("반대쪽 다리", null), asked.map { it.side })
        assertEquals(13, asked[0].target)
        val first = bulkCompleted(s, asked, listOf(8, 10)).plannedSets[0]
        assertEquals(13, first.performedReps); assertEquals(SetRepSource.WATCH, first.repSource)
        assertEquals(8, first.unilateral!!.otherReps); assertNull(first.unilateral!!.otherStartedAtMs)
        val uncounted = snapshot(open(0, UnilateralProgress(UnilateralStage.OTHER_SIDE_WORKING, 10, SetRepSource.ESTIMATED)))
        assertEquals(listOf(null, "반대쪽 다리"), bulkCounts(uncounted, ids(uncounted), true).map { it.side })
    }

    @Test fun ordinarySetsAndSetsStartedBeforeTheFlagStayWholeSets() {
        val s = snapshot(open(0, null, "leg_press"), open(1, null))
        val asked = bulkCounts(s, ids(s), askOther = true)
        assertTrue(asked.all { it.side == null })
        val result = bulkCompleted(s, asked, listOf(7, 0))
        assertEquals(listOf(7, 0), result.plannedSets.map { it.performedReps })
        assertTrue(result.plannedSets.all { it.completed && it.unilateral == null })
        assertEquals(7, result.performedReps["leg_press"])
    }

    @Test fun aSideFinishedWhileTheSheetIsOpenRejectsTheOldAnswers() {
        val shown = snapshot(open(0))
        val moved = snapshot(open(0, UnilateralProgress(UnilateralStage.OTHER_SIDE_WORKING, 12, SetRepSource.WATCH)))
        assertTrue(bulkTargetsStillOpen(shown, shown, ids(shown)))
        assertFalse(bulkTargetsStillOpen(moved, shown, ids(shown)))
    }

    @Test fun bulkResultIsStoredAndTheWatchIsSentToTheNextExerciseInsteadOfTheHeldSide() {
        val half = UnilateralProgress(UnilateralStage.OTHER_SIDE_WORKING, 13, SetRepSource.WATCH, otherStartedAtMs = 5)
        val next = PlannedSetSnapshot(1, "leg_press", 0, 10, 60.0, false, setId = "n", attemptId = "na", identityRequired = true)
        val s = snapshot(open(0, half), open(1), next)
        val store = SessionStore(app); assertTrue(store.saveActive(s))
        val before = store.loadActive().getOrThrow()!!
        val asked = bulkCounts(before, ids(before).take(2), askOther = true)
        val updated = bulkCompleted(before, asked, listOf(8, 10, 10))
        assertTrue(store.saveActive(updated))
        val saved = store.loadActive().getOrThrow()!!
        assertEquals(updated.plannedSets.map { it.unilateral }, saved.plannedSets.map { it.unilateral })
        val sent = mutableListOf<String>()
        PhoneSessionController(store) { path, payload -> if (path == WearSync.PATH_COMMAND) sent += payload }.resync().getOrThrow()
        val fields = WearSync.parse(sent.last())
        assertEquals("leg_press", fields[3]); assertEquals("", fields[24])
    }

    // --- record editing

    private fun finish(set: PlannedSetSnapshot) = FinishedWorkoutStore(app).finish(snapshot(set), "하체", 20)
    private fun stored() = FinishedWorkoutStore(app).evidenceForSessions(setOf("w")).single().snapshot.plannedSets.single()
    private fun rows(set: PlannedSetSnapshot) = listOfNotNull(RecordEditRow(0, 0, "레그컬", "1세트", true, "20",
        set.performedReps?.toString().orEmpty()), otherSideEditRow(set))
    private fun save(rows: List<RecordEditRow>) = assertTrue(FinishedWorkoutStore(app).editSets("w", recordEdits(rows)!!))

    @Test fun eachSideOfAFinishedSetIsEditedAlone() {
        finish(done(0, 12, UnilateralProgress(UnilateralStage.BOTH_COMPLETE, 12, SetRepSource.WATCH, 12, SetRepSource.MANUAL)))
        var rows = rows(stored())
        assertEquals(listOf("12", "12"), rows.map { it.reps })
        assertTrue(recordEdits(rows)!!.isEmpty())
        rows[1].reps = "9"; save(rows)
        assertEquals(12, stored().performedReps); assertEquals(SetRepSource.WATCH, stored().repSource)
        assertEquals(9, stored().unilateral!!.otherReps); assertEquals(SetRepSource.WATCH, stored().unilateral!!.watchRepSource)
        rows = rows(stored()); rows[0].reps = "11"; rows[0].weight = "25"; save(rows)
        assertEquals(11, stored().performedReps); assertEquals(11, stored().unilateral!!.watchReps)
        assertEquals(9, stored().unilateral!!.otherReps); assertEquals(25.0, stored().weightKg!!, 0.0)
        assertEquals(25.0 * 11, WorkoutLogStore(app).load().single().volumeKg, 0.0)
    }

    @Test fun loweringTheFirstSideOfAMatchedSetDoesNotTouchTheOther() {
        finish(done(0, 12, UnilateralProgress(UnilateralStage.BOTH_COMPLETE, 12, SetRepSource.WATCH, 12, SetRepSource.MANUAL)))
        val rows = rows(stored()); rows[0].reps = "10"; save(rows)
        assertEquals(10, stored().performedReps); assertEquals(12, stored().unilateral!!.otherReps)
    }

    @Test fun aSideThatWasNotDoneHasNoRowAndGetsNoCount() {
        val only = done(0, 12, UnilateralProgress(UnilateralStage.WATCH_SIDE_ONLY, 12, SetRepSource.WATCH))
        assertNull(otherSideEditRow(only))
        finish(only)
        assertTrue(FinishedWorkoutStore(app).editSets("w", mapOf((0 to 0) to RecordSetEdit(reps = 10, otherReps = 10))))
        assertEquals(10, stored().unilateral!!.watchReps); assertNull(stored().unilateral!!.otherReps)
    }

    @Test fun anUncountedSetShowsNoTargetAsIfItHadBeenCounted() {
        val guess = done(0, null, UnilateralProgress(UnilateralStage.BOTH_COMPLETE, 10, SetRepSource.ESTIMATED, 10, SetRepSource.MANUAL), null)
        assertEquals("", otherSideEditRow(guess)!!.reps)
    }
}
