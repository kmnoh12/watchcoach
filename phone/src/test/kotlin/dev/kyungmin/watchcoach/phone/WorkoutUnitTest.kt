package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.ui.HistoryUi
import dev.kyungmin.watchcoach.phone.ui.WorkoutActions
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** QA4-01/02: the per-exercise kg/lb display choice of a running workout. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkoutUnitTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    private fun seed() {
        fun set(exerciseIndex: Int, id: String, name: String, weight: Double) = PlannedSetSnapshot(exerciseIndex, id, 0, 10, weight, completed = false,
            exerciseName = name, bodyCategory = "기타", equipment = "머신", setId = "set-$id", attemptId = "attempt-$id", identityRequired = true)
        val snapshot = WorkoutSnapshot(sessionId = "unit-session", routineId = "unit-routine",
            exerciseIndex = 0, setIndex = 0, startedAtMs = 1,
            phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
            paused = false, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = null, captureStates = emptyMap(),
            plannedSets = listOf(set(0, "lat_pulldown", "랫풀다운", 50.0), set(1, "seated_row", "시티드 로우", 40.0)),
            performedReps = mapOf("lat_pulldown" to 0, "seated_row" to 0))
        val store = SessionStore(app)
        store.loadActive().getOrThrow()
        check(store.saveActive(snapshot))
    }

    private fun field(target: Any, name: String): Any? = target.javaClass.getDeclaredField(name)
        .apply { isAccessible = true }.get(target)
    private fun workout(activity: MainActivity): Any = field(activity, "activeWorkout")!!
    @Suppress("UNCHECKED_CAST")
    private fun pounds(activity: MainActivity) = field(workout(activity), "poundExercises") as Set<String>
    private fun actions(activity: MainActivity) = field(activity, "workoutActions") as WorkoutActions

    // QA4-01: the lb choice lived only in memory, so a theme or font-size change (screen recreated) or the
    // system reclaiming the app showed the same workout in kg again, and the finished result was saved as kg.
    @Test fun poundChoiceSurvivesRecreationAndARestartedProcess() {
        seed()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            actions(controller.get()).onToggleUnit(0)
            assertEquals(setOf("lat_pulldown"), pounds(controller.get()))
            controller.recreate()
            assertEquals(setOf("lat_pulldown"), pounds(controller.get()))
        } finally { controller.pause().stop().destroy() }
        // A new process starts with no saved screen state.
        val fresh = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            assertEquals(setOf("lat_pulldown"), pounds(fresh.get()))
            // Switching back to kg is remembered too.
            actions(fresh.get()).onToggleUnit(0)
            assertEquals(emptySet<String>(), pounds(fresh.get()))
        } finally { fresh.pause().stop().destroy() }
        val again = Robolectric.buildActivity(MainActivity::class.java).setup()
        try { assertEquals(emptySet<String>(), pounds(again.get())) } finally { again.pause().stop().destroy() }
    }

    @Test fun customExerciseMadeDuringAPoundWorkoutStartsInPounds() {
        WorkoutUnitStore(app).saveDefaultUnitIsPounds(true)
        seed()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val create = MainActivity::class.java.declaredMethods.single { it.name == "createCustomExercise" }.apply { isAccessible = true }
            var made: ExerciseDefinition? = null
            create.invoke(activity, ExerciseKind.RESISTANCE, "내 운동", { it: ExerciseDefinition -> made = it; true }, {})
            assertTrue(made!!.id, made!!.id in pounds(activity))
            WorkoutData.catalog.remove(made)
        } finally {
            controller.pause().stop().destroy()
            WorkoutUnitStore(app).saveDefaultUnitIsPounds(false)
        }
    }

    @Test fun anotherSessionDoesNotInheritThePoundChoice() {
        WorkoutUnitStore(app).save("old-session", setOf("lat_pulldown"))
        seed()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try { assertEquals(emptySet<String>(), pounds(controller.get())) } finally { controller.pause().stop().destroy() }
    }

    // QA4-02: "지난번" on a kg exercise used the workout-wide flag, so once any other exercise was switched to lb
    // the kg exercise's last weights were multiplied by 2.2 (40kg showed as 88.2). A weighted hold also said "kg"
    // after an lb number.
    @Test fun lastTimeLineUsesTheExercisesOwnUnit() {
        seed()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            actions(activity).onToggleUnit(0) // lat pulldown -> lb; seated row stays kg
            val routine = field(workout(activity), "routine") as WorkoutRoutine
            val method = MainActivity::class.java.declaredMethods.single { it.name == "historyUi" }.apply { isAccessible = true }
            fun line(index: Int, log: ExerciseLog) = (method.invoke(activity, routine.exercises[index], workout(activity), log) as HistoryUi).lastLine
            val row = ExerciseLog("seated_row", 1, listOf(LoggedSet(40.0, 10)))
            assertEquals("지난번 40×10", line(1, row))
            val pulldown = ExerciseLog("lat_pulldown", 1, listOf(LoggedSet(50.0 / 2.20462, 10)))
            assertEquals("지난번 50×10", line(0, pulldown))
            val hold = ExerciseLog("lat_pulldown", 1, listOf(LoggedSet(50.0 / 2.20462, 0, durationSeconds = 30)))
            assertTrue(line(0, hold), line(0, hold).startsWith("지난번 50lb × "))
        } finally { controller.pause().stop().destroy() }
    }

    // Night review 2026-12-02: a record broken on a kg exercise was worded in lb once any other exercise was in lb.
    @Test fun recordOfAKgExerciseStaysInKgWhileAnotherExerciseIsInPounds() {
        ExerciseHistoryStore(app).add(ExerciseLog("seated_row", 0, listOf(LoggedSet(30.0, 10)), "older", 0))
        seed()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            actions(activity).onToggleUnit(0) // lat pulldown -> lb; seated row stays kg
            val routine = field(workout(activity), "routine") as WorkoutRoutine
            routine.exercises[1].sets[0].apply { completed = true; performedReps = 10 }
            // The result screen right after finishing words it per exercise.
            MainActivity::class.java.declaredMethods.single { it.name == "finishWorkout" }.apply { isAccessible = true }
                .invoke(activity)
            @Suppress("UNCHECKED_CAST")
            val records = field(activity, "lastWorkoutRecords") as List<dev.kyungmin.watchcoach.phone.ui.RecordUi>
            val row = records.first { it.name == "시티드 로우" }
            assertTrue(row.toString(), row.headline.endsWith("kg"))
        } finally { controller.pause().stop().destroy() }
    }
}
