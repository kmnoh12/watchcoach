package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.ui.RecordEditRow
import dev.kyungmin.watchcoach.phone.ui.recordEditWeightText
import dev.kyungmin.watchcoach.phone.ui.recordEdits
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordManagementTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    private fun finish(id: String) {
        val snapshot = WorkoutSnapshot(sessionId = id, routineId = "routine", exerciseIndex = 0, setIndex = 0,
            plannedSets = listOf(
                PlannedSetSnapshot(0, "dumbbell_curl", 0, 8, 10.0, true, exerciseName = "덤벨 컬", performedReps = 8, repSource = SetRepSource.MANUAL),
                PlannedSetSnapshot(0, "dumbbell_curl", 1, 8, 10.0, true, exerciseName = "덤벨 컬", performedReps = 8, repSource = SetRepSource.MANUAL)),
            performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
            paused = false, startedAtMs = 1000, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = null, captureStates = emptyMap())
        FinishedWorkoutStore(app).finish(snapshot, "팔 루틴", 30)
    }

    @Test fun targetedLookupMatchesFullHistoryOrderAndSkipsMissingSessions() {
        finish("b"); finish("a"); finish("c")
        val store = FinishedWorkoutStore(app)
        val ids = linkedSetOf("c", "missing", "a")
        val expected = store.allEvidence().filter { it.snapshot.sessionId in ids }
        assertEquals(listOf("a", "c"), expected.map { it.snapshot.sessionId })
        assertEquals(expected, store.evidenceForSessions(ids))
        assertTrue(store.evidenceForSessions(emptySet()).isEmpty())
    }

    @Test fun deleteRemovesTheRecordRowAndItsHistory() {
        finish("a"); finish("b")
        assertEquals(2, WorkoutLogStore(app).load().size)
        assertTrue(FinishedWorkoutStore(app).delete("a"))
        assertEquals(listOf("b"), WorkoutLogStore(app).load().map { it.sessionId })
        assertTrue(ExerciseHistoryStore(app).load().all.none { it.sessionId == "a" })
        assertTrue(ExerciseHistoryStore(app).load().all.any { it.sessionId == "b" })
        assertTrue(FinishedWorkoutStore(app).evidenceForSessions(setOf("a")).isEmpty())
    }

    @Test fun editedSetsAreProjectedAgainAndStayManual() {
        finish("a")
        val before = WorkoutLogStore(app).load().single()
        assertEquals(160.0, before.volumeKg, 0.0)
        assertTrue(FinishedWorkoutStore(app).editSets("a", mapOf((0 to 0) to RecordSetEdit(20.0, 10), (0 to 1) to RecordSetEdit(20.0, 5))))
        val after = WorkoutLogStore(app).load().single()
        assertEquals(300.0, after.volumeKg, 0.0)
        assertEquals(1, ExerciseHistoryStore(app).load().all.count { it.sessionId == "a" })
        val sets = FinishedWorkoutStore(app).evidenceForSessions(setOf("a")).single().snapshot.plannedSets
        assertEquals(listOf(10, 5), sets.map { it.performedReps })
        assertTrue(sets.all { it.repSource == SetRepSource.MANUAL })
    }

    private fun finishMeasured(id: String) {
        val sets = List(3) { PlannedSetSnapshot(0, "dumbbell_curl", it, 12, 10.0, true, exerciseName = "덤벨 컬", performedReps = 8,
            repSource = SetRepSource.WATCH, setId = "set-$it", attemptId = "attempt-$it", identityRequired = true) }
        FinishedWorkoutStore(app).finish(WorkoutSnapshot(sessionId = id, routineId = "routine", exerciseIndex = 0, setIndex = 2,
            plannedSets = sets, performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
            paused = false, startedAtMs = 1000, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = null, captureStates = emptyMap()), "팔 루틴", 30)
    }
    private fun sets(id: String) = FinishedWorkoutStore(app).evidenceForSessions(setOf(id)).single().snapshot.plannedSets
    /** The rows as the editor shows them when it opens. */
    private fun openEditor(id: String) = sets(id).map { RecordEditRow(it.exerciseIndex, it.setIndex, it.exerciseName, "${it.setIndex + 1}세트",
        showsWeight = true, weight = recordEditWeightText(it.weightKg!!, false), reps = it.performedReps?.toString().orEmpty()) }
    private fun analysisArrives(id: String, setIndex: Int, reps: Int) {
        val fields = MutableList(24) { "" }
        fields[0] = reps.toString(); fields[1] = reps.toString(); fields[2] = reps.toString()
        fields[11] = "0.9"; fields[12] = "test"; fields[13] = "WRIST_IMU_CAUTION"
        fields[14] = "generic-wrist"; fields[16] = "C_PERSONALIZED_AUTO_COUNT_BETA"
        val capture = "capture-$setIndex"
        val manifest = WireEnvelope(messageType = WireMessageType.CAPTURE_MANIFEST, sessionId = id, setId = "set-$setIndex",
            source = WireSource.WATCH, sentAtElapsedMs = 0, sentAtWallMs = 0, payload = mapOf(
                WirePayloadKeys.CAPTURE_ID to capture, WirePayloadKeys.EXERCISE_ID to "dumbbell_curl",
                WirePayloadKeys.EXERCISE_NAME to "덤벨 컬", WirePayloadKeys.SET_INDEX to setIndex.toString(),
                WirePayloadKeys.ATTEMPT_ID to "attempt-$setIndex"))
        app.getSharedPreferences("wear-sync", Context.MODE_PRIVATE).edit()
            .putString(CaptureInbox.manifestKey(capture), WireCodec.encode(manifest)).commit()
        SetAnalysisStore(app).persistAnalysis(manifest, fields.joinToString("|"))
        FinishedWorkoutStore(app).reconcile(id)
    }

    @Test fun editingOneSetLeavesTheOthersMeasured() {
        finishMeasured("a")
        val rows = openEditor("a")
        rows[1].reps = "10"
        assertTrue(FinishedWorkoutStore(app).editSets("a", recordEdits(rows)!!))
        assertEquals(listOf(8, 10, 8), sets("a").map { it.performedReps })
        assertEquals(listOf(SetRepSource.WATCH, SetRepSource.MANUAL, SetRepSource.WATCH), sets("a").map { it.repSource })
    }

    @Test fun aWeightOnlyEditKeepsWhoCountedTheReps() {
        finishMeasured("a")
        val rows = openEditor("a")
        rows[0].weight = "12.5"
        assertTrue(FinishedWorkoutStore(app).editSets("a", recordEdits(rows)!!))
        assertEquals(listOf(12.5, 10.0, 10.0), sets("a").map { it.weightKg })
        assertTrue(sets("a").all { it.repSource == SetRepSource.WATCH })
        assertEquals(260.0, WorkoutLogStore(app).load().single().volumeKg, 0.0)
        // The count is still open to a later analysis, and the typed weight stays.
        analysisArrives("a", 0, 9)
        assertEquals(9, sets("a")[0].performedReps)
        assertEquals(12.5, sets("a")[0].weightKg!!, 0.0)
    }

    @Test fun analysisThatArrivesWhileTheEditorIsOpenIsNotOverwritten() {
        finishMeasured("a")
        val rows = openEditor("a")
        rows[0].weight = "12.5"
        rows[1].reps = "10"
        analysisArrives("a", 0, 7)
        analysisArrives("a", 1, 6)
        analysisArrives("a", 2, 9)
        assertTrue(FinishedWorkoutStore(app).editSets("a", recordEdits(rows)!!))
        assertEquals(listOf(7, 10, 9), sets("a").map { it.performedReps })
        assertEquals(listOf(SetRepSource.PHONE_ANALYSIS, SetRepSource.MANUAL, SetRepSource.PHONE_ANALYSIS), sets("a").map { it.repSource })
        assertEquals(12.5, sets("a")[0].weightKg!!, 0.0)
        val history = ExerciseHistoryStore(app).load().all.single { it.sessionId == "a" }
        assertEquals(listOf(7, 10, 9), history.sets.map { it.reps })
    }

    @Test fun untouchedRowsAreNotEditsAndAnUnknownCountStaysUnknown() {
        val rows = listOf(RecordEditRow(0, 0, "컬", "1세트", true, "10", "8"), RecordEditRow(0, 1, "컬", "2세트", true, "10", ""))
        assertTrue(recordEdits(rows)!!.isEmpty())
        rows[1].weight = "12"
        assertEquals(mapOf((0 to 1) to RecordSetEdit(weightKg = 12.0)), recordEdits(rows))
        rows[0].reps = ""
        assertNull(recordEdits(rows))
    }
}
