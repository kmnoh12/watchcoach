package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.ui.loadResultPresentation
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId

/** Numbers about past workouts, with every expected value worked out by hand. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NumberAuditPhoneTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    private fun set(id: String, index: Int, kg: Double?, reps: Int, equipment: String, key: String, completed: Boolean = true) =
        PlannedSetSnapshot(0, id, index, reps, kg, completed, performedReps = reps.takeIf { completed }, equipment = equipment,
            exerciseName = id, setId = "$key-$index", attemptId = "a", repSource = SetRepSource.MANUAL.takeIf { completed })
    private fun snapshot(id: String, start: Long, sets: List<PlannedSetSnapshot>, routine: String = "r") = WorkoutSnapshot(
        sessionId = id, routineId = routine, exerciseIndex = 0, setIndex = 0, plannedSets = sets, performedReps = emptyMap(),
        phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = start,
        pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())
    private fun finish(snapshot: WorkoutSnapshot, store: FinishedWorkoutStore = FinishedWorkoutStore(app)) =
        store.finish(snapshot, "루틴", 30)
    private fun row(session: String) = loadResultPresentation(app, session).exercises.single()
    private fun bodyWeight(session: String, kg: Double, sets: Int) {
        val rows = (0 until sets).joinToString(",", "[", "]") { "{\"sessionSetId\":\"$session-$it\",\"bodyWeight\":$kg,\"position\":\"p$it:NORMAL:x\"}" }
        app.getSharedPreferences("progression-plans", Context.MODE_PRIVATE).edit().putString("session:$session", rows).commit()
    }

    @Test fun assistedSetsStayOutOfVolumeAfterSavingAndReloadingHistory() {
        val sets = listOf(
            set("bench", 0, 40.0, 8, "바벨", "one"),
            set("bench", 1, 40.0, 6, "바벨", "one").copy(setType = "ASSISTED"),
        )
        finish(snapshot("one", 1_000, sets))
        val history = ExerciseHistoryStore(app).load().last("bench")!!
        assertEquals(320.0, WorkoutVolume.of(sets).totalKg!!, 0.0)
        assertEquals(320.0, history.volumeKg, 0.0)
        assertEquals(320.0, history.volume.totalKg!!, 0.0)
        assertEquals(14, history.totalReps)
    }

    @Test fun moreAssistanceIsNotShownAsProgress() {
        finish(snapshot("one", 1_000, listOf(set("assisted_pull_up", 0, 30.0, 8, "머신", "one"))))
        finish(snapshot("two", 2_000, listOf(set("assisted_pull_up", 0, 35.0, 8, "머신", "two"))))
        val row = row("two")
        assertEquals("+5kg", row.delta)
        assertEquals(-1, row.direction)
        assertNull("assistance is not lifted weight", row.growth)
    }

    @Test fun lessAssistanceIsProgress() {
        finish(snapshot("one", 1_000, listOf(set("assisted_pull_up", 0, 35.0, 8, "머신", "one"))))
        finish(snapshot("two", 2_000, listOf(set("assisted_pull_up", 0, 30.0, 8, "머신", "two"))))
        assertEquals("−5kg", row("two").delta)
        assertEquals(1, row("two").direction)
    }

    @Test fun theBestAssistedSetIsTheOneWithTheLeastHelp() {
        finish(snapshot("one", 1_000, listOf(set("assisted_pull_up", 0, 35.0, 8, "머신", "one"),
            set("assisted_pull_up", 1, 30.0, 8, "머신", "one"))))
        assertEquals("30kg × 8회", row("one").best)
    }

    @Test fun weightedPullUpEstimateIncludesTheBodyAsTheRecordBannerDoes() {
        bodyWeight("one", 80.0, 1); bodyWeight("two", 80.0, 1)
        finish(snapshot("one", 1_000, listOf(set("weighted_pull_up", 0, 20.0, 5, "기타", "one"))))
        finish(snapshot("two", 2_000, listOf(set("weighted_pull_up", 0, 25.0, 5, "기타", "two"))))
        // 100 * (1 + 5/30) = 116.67, 105 * (1 + 5/30) = 122.5, +5%.
        assertEquals("추정 1RM 116.7 → 122.5kg", row("two").growth)
        assertEquals("+5.0%", row("two").delta)
    }

    @Test fun weightedPullUpWithoutABodyWeightHasNoEstimate() {
        finish(snapshot("one", 1_000, listOf(set("weighted_pull_up", 0, 20.0, 5, "기타", "one"))))
        finish(snapshot("two", 2_000, listOf(set("weighted_pull_up", 0, 25.0, 5, "기타", "two"))))
        assertNull(row("two").growth)
        assertEquals("+5kg", row("two").delta)
    }

    @Test fun aTypedWeightOnAnOldMachineRecordStaysAsTyped() {
        seedReleasedWorkout(app, snapshot("old", 500, listOf(set("chest_press", 0, 27.0, 10, "머신", "old"))), 1_000, 2_000)
        val old = FinishedWorkoutStore(app)
        assertEquals(25.0, old.evidenceForSessions(setOf("old")).single().snapshot.plannedSets[0].weightKg!!, 0.0)
        assertTrue(old.editSets("old", mapOf((0 to 0) to RecordSetEdit(weightKg = 27.0))))
        assertEquals(27.0, old.evidenceForSessions(setOf("old")).single().snapshot.plannedSets[0].weightKg!!, 0.0)
        assertEquals(270.0, WorkoutLogStore(app).load().single().volumeKg, 0.0)
    }

    private fun endSavedWorkout(completed: Boolean, how: String): Pair<Long?, Long> {
        val start = System.currentTimeMillis() - 60_000
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
            fun method(name: String) = MainActivity::class.java.declaredMethods.first { it.name == name }.apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val routines = field("routines").get(activity) as MutableList<WorkoutRoutine>
            val id = routines.first().id
            assertTrue(SessionStore(app).saveActive(snapshot("live", start,
                listOf(set("dumbbell_curl", 0, 10.0, 8, "덤벨", "live", completed)), id)))
            field("sessionStore").set(activity, SessionStore(app))
            field("activeWorkout").set(activity, method("restoreActiveWorkout").invoke(activity))
            if (how == "stop") method("endWorkout").invoke(activity, true) else method("finishWorkout").invoke(activity)
            val day = Instant.ofEpochMilli(start).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
            return routines.first { it.id == id }.lastPerformedEpochDay to day
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun savingFromTheStopDialogCountsAsTheRoutinesLastWorkout() {
        val (last, day) = endSavedWorkout(completed = true, how = "stop")
        assertEquals(day, last)
    }

    @Test fun finishingWithNothingDoneIsNotALastWorkout() {
        val (last, _) = endSavedWorkout(completed = false, how = "finish")
        assertNull(last)
    }
}
