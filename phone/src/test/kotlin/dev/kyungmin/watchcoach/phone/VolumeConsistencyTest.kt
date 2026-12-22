package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.ui.loadResultPresentation
import dev.kyungmin.watchcoach.phone.ui.volumeText
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The result screen and the record list show one total for the same workout. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VolumeConsistencyTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private fun set(id: String, kg: Double?, reps: Int?, equipment: String = "바벨", index: Int = 0) =
        PlannedSetSnapshot(index, id, 0, 10, kg, true, performedReps = reps, equipment = equipment, exerciseName = id,
            setId = "$id-$index", attemptId = "a", repSource = SetRepSource.MANUAL)
    private fun finish(id: String, vararg sets: PlannedSetSnapshot) = FinishedWorkoutStore(app).finish(WorkoutSnapshot(
        sessionId = id, routineId = "r", exerciseIndex = 0, setIndex = 0, plannedSets = sets.toList(), performedReps = emptyMap(),
        phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = 1000,
        pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap()), "루틴", 30)
    private fun row(id: String) = WorkoutLogStore(app).load().single { it.sessionId == id }
    private fun assertBoth(id: String, expected: String) {
        assertEquals("result", expected, loadResultPresentation(app, id).volume)
        assertEquals("list", expected, row(id).let { volumeText(it.volumeKg, it.volumeKnown) })
    }

    @Test fun decimalsMissingValuesBodyweightAndHoldsReadTheSameOnBothScreens() {
        finish("decimal", set("bench", 62.5, 5)); assertBoth("decimal", "312.5")
        finish("weight", set("bench", 60.0, 10), set("row", null, 10, index = 1)); assertBoth("weight", "—")
        finish("reps", set("bench", 60.0, 10), set("row", 40.0, null, index = 1)); assertBoth("reps", "—")
        finish("mixed", set("bench", 60.0, 10), set("pull_up", null, 10, "맨몸", 1)); assertBoth("mixed", "600")
        finish("body", set("pull_up", null, 10, "맨몸")); assertBoth("body", "—")
        finish("pounds", set("bench", 45 / POUNDS_PER_KG, 10)); assertBoth("pounds", "204.1")
        finish("hold", set("bench", 60.0, 10), set("plate_pinch", 40.0, 0, index = 1).copy(exerciseKind = ExerciseKind.HOLD, durationSeconds = 30))
        assertBoth("hold", "600")
    }

    @Test fun anOldBodyweightRecordWithoutEquipmentStillKnowsItsExercise() {
        finish("old", set("bench", 60.0, 10), set("pull_up", null, 10, "", 1)); assertBoth("old", "600")
    }

    @Test fun rowsSavedByTheOldRuleAreRecalculatedOnceAndRowsWithoutASessionStay() {
        finish("a", set("bench", 62.5, 5)); finish("b", set("bench", 60.0, 10), set("row", null, 10, index = 1))
        val prefs = app.getSharedPreferences("workout-log", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("logs", "0\t루틴\t30\t1\t312\ta\n0\t루틴\t30\t2\t600\tb\n0\t옛 기록\t30\t2\t70").commit()
        assertBoth("a", "312.5"); assertBoth("b", "—")
        assertEquals(listOf("a", "b", null), WorkoutLogStore(app).load().map { it.sessionId })
        assertEquals(70.0, WorkoutLogStore(app).load().last().volumeKg, 0.0)
        assertTrue(prefs.getString("logs", "")!!.contains("312.5"))
    }
}
