package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.WorkoutPhase
import dev.kyungmin.watchcoach.phone.ui.LiveLine
import dev.kyungmin.watchcoach.phone.ui.RestClock
import dev.kyungmin.watchcoach.phone.ui.SetField
import dev.kyungmin.watchcoach.phone.ui.WorkoutActions
import dev.kyungmin.watchcoach.phone.ui.WorkoutUiModel
import dev.kyungmin.watchcoach.phone.ui.loadResultPresentation
import java.time.Duration
import java.time.YearMonth
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainTabRestorationTest {
    @Test fun otherRootTabsSurviveActivityRecreation() {
        for ((method, expected) in listOf("showHome" to "HOME", "showRecords" to "RECORDS",
            "showStats" to "STATS")) {
            val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
            try {
                MainActivity::class.java.getDeclaredMethod(method)
                    .apply { isAccessible = true }.invoke(controller.get())
                controller.recreate()
                val tab = MainActivity::class.java.getDeclaredField("currentTab").apply { isAccessible = true }
                assertEquals("Activity recreation must preserve $expected", expected, tab.get(controller.get()).toString())
            } finally {
                controller.pause().stop().destroy()
            }
        }
    }

    @Test fun aStateSavedOnTheRemovedMenuTabOpensHome() {
        val state = android.os.Bundle().apply { putString("visibleRootTab", "MENU") }
        val controller = Robolectric.buildActivity(MainActivity::class.java).create(state).start().resume().visible()
        try { assertEquals("HOME", field(controller.get(), "currentTab").toString()) }
        finally { controller.pause().stop().destroy() }
    }

    @Test fun theRecordsMonthSurvivesActivityRecreation() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
        try {
            val lastMonth = YearMonth.now().minusMonths(1)
            call(controller.get(), "showRecords")
            MainActivity::class.java.getDeclaredField("recordMonth").apply { isAccessible = true }
                .set(controller.get(), lastMonth)

            controller.recreate()

            assertEquals("RECORDS", field(controller.get(), "currentTab").toString())
            assertEquals(lastMonth, field(controller.get(), "recordMonth"))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun anExtendedRestRingKeepsItsTotalWhenTheActivityIsRecreated() {
        checkExtendedRestRing(coldStart = false)
    }

    @Test fun anExtendedRestRingKeepsItsTotalOnColdStart() {
        checkExtendedRestRing(coldStart = true)
    }

    private fun checkExtendedRestRing(coldStart: Boolean) {
        var controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
        fun restClock(): RestClock {
            val activity = controller.get()
            val model = call(activity, "buildWorkoutModel", field(activity, "activeWorkout")) as WorkoutUiModel
            return RestClock.of(model, System.currentTimeMillis())
        }
        try {
            val activity = controller.get()
            val exercise = WorkoutData.catalog.first { it.id == "dumbbell_curl" }
            val item = call(activity, "newRoutineExercise", exercise) as RoutineExercise
            val routine = call(activity, "freeRoutine") as WorkoutRoutine
            routine.exercises.add(item.copy(sets = item.sets.take(2).toMutableList(), restSeconds = 60))
            call(activity, "startWorkout", routine, 0, 0, null)
            val actions = field(activity, "workoutActions") as WorkoutActions
            actions.onToggleSet(0, 0)
            actions.onAdjustRest(30)
            val extended = restClock()
            assertTrue(extended.totalMs > 60_000L)
            val deadline = SessionStore(activity).loadActive().getOrThrow()!!.restEndAtMs

            ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
            if (coldStart) {
                controller.pause().stop().destroy()
                controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
            } else controller.recreate()

            val restored = restClock()
            assertEquals(extended.totalMs, restored.totalMs)
            assertEquals(deadline, SessionStore(controller.get()).loadActive().getOrThrow()!!.restEndAtMs)
            assertTrue(restored.leftMs in 60_001L until extended.leftMs)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun settingsOpensFromATabAndTheTabIsDrawnAgainOnReturn() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
        try {
            val activity = controller.get()
            call(activity, "showStats")
            val before = (field(activity, "root") as android.view.ViewGroup).getChildAt(0)
            call(activity, "openSettings")
            assertEquals(SettingsActivity::class.java.name,
                org.robolectric.Shadows.shadowOf(activity).nextStartedActivity.component!!.className)
            controller.pause().stop().start().resume()
            assertEquals("STATS", field(activity, "currentTab").toString())
            assertNotEquals(before, (field(activity, "root") as android.view.ViewGroup).getChildAt(0))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun hiddenCalibrationTabIsNotRestored() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
        try {
            val exercise = MainActivity::class.java.getDeclaredField("selectedCalibrationExerciseId")
                .apply { isAccessible = true }
            assertNull("Calibration must not preselect external rotation", exercise.get(controller.get()))
            MainActivity::class.java.getDeclaredMethod("showCalibration")
                .apply { isAccessible = true }.invoke(controller.get())
            assertNull("Opening the tab must not pick the first exercise", exercise.get(controller.get()))
            exercise.set(controller.get(), "smith_squat")
            MainActivity::class.java.getDeclaredMethod("showCalibration")
                .apply { isAccessible = true }.invoke(controller.get())
            val tab = MainActivity::class.java.getDeclaredField("currentTab").apply { isAccessible = true }
            assertEquals("CALIBRATION", tab.get(controller.get()).toString())
            controller.recreate()
            assertNotEquals("A removed tab must not come back", "CALIBRATION", tab.get(controller.get()).toString())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun field(activity: MainActivity, name: String): Any? =
        MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)
    private fun call(activity: MainActivity, name: String, vararg args: Any?) =
        MainActivity::class.java.declaredMethods.first { it.name == name && it.parameterCount == args.size }
            .apply { isAccessible = true }.invoke(activity, *args)

    @Test fun aDamagedProfileDoesNotPreventAPhoneOnlyWorkoutOrEraseTheFile() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val file = java.io.File(app.filesDir, "device-profile/workout-profile.json").apply {
            parentFile!!.mkdirs()
            writeText("{")
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
        try {
            val activity = controller.get()
            val exercise = WorkoutData.catalog.first { it.id == "dumbbell_curl" }
            val item = call(activity, "newRoutineExercise", exercise) as RoutineExercise
            val routine = call(activity, "freeRoutine") as WorkoutRoutine
            routine.exercises.add(item)
            call(activity, "startWorkout", routine, 0, 0, null)
            val session = SessionStore(app).loadActive().getOrThrow()!!
            val actions = field(activity, "workoutActions") as dev.kyungmin.watchcoach.phone.ui.WorkoutActions
            actions.onToggleSet(0, 0)
            controller.recreate()
            assertTrue(SessionStore(app).loadActive().getOrThrow()!!.plannedSets.first().completed)
            call(controller.get(), "endWorkout", true)
            assertNull(SessionStore(app).loadActive().getOrThrow())
            assertEquals(session.sessionId, WorkoutLogStore(app).load().single().sessionId)
            assertEquals(item.sets.first().targetReps, FinishedWorkoutStore(app).allEvidence().single().snapshot.plannedSets.first().performedReps)
            assertEquals("{", file.readText())
        } finally { controller.pause().stop().destroy() }
    }

    @Test
    @Config(qualifiers = "ko-rKR")
    fun firstPhoneOnlyWorkoutKeepsManualSetsThroughRestAndResult() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
        try {
            val activity = controller.get()
            val routine = call(activity, "freeRoutine") as WorkoutRoutine
            for (id in listOf("dumbbell_curl", "lat_pull_down")) {
                val exercise = WorkoutData.catalog.first { it.id == id }
                val item = call(activity, "newRoutineExercise", exercise) as RoutineExercise
                routine.exercises.add(item.copy(sets = mutableListOf(item.sets.first()), restSeconds = 60))
            }
            call(activity, "showFreeWorkout")
            call(activity, "startWorkout", routine, 0, 0, null)
            val store = SessionStore(app)
            val sessionId = store.loadActive().getOrThrow()!!.sessionId
            val actions = field(activity, "workoutActions") as WorkoutActions
            val watchLine = field(activity, "wearLiveStatus") as LiveLine
            val watchDetail = field(activity, "activeLiveStatus") as LiveLine
            assertEquals("", watchLine.text)
            assertEquals("", watchDetail.text)

            actions.onEditValue(0, 0, SetField.WEIGHT, "20")
            actions.onEditValue(0, 0, SetField.REPS, "9")
            actions.onToggleSet(0, 0)
            assertEquals(WorkoutPhase.RESTING, store.loadActive().getOrThrow()!!.phase)
            actions.onSkipRest()
            assertEquals(1, store.loadActive().getOrThrow()!!.exerciseIndex)
            actions.onEditValue(1, 0, SetField.REPS, "8")
            actions.onToggleSet(1, 0)
            call(activity, "finishWorkout")

            assertNull(store.loadActive().getOrThrow())
            assertEquals(sessionId, field(activity, "visibleWorkoutResultSessionId"))
            val sets = FinishedWorkoutStore(app).allEvidence().single().snapshot.plannedSets
            assertEquals(listOf(9, 8), sets.map { it.performedReps })
            assertEquals(20.0, sets[0].weightKg!!, 0.001)
            call(activity, "showRecords")
            val record = (call(activity, "workoutRecords", false) as List<*>).single() as WorkoutRecord
            assertEquals(sessionId, record.sessionId)
            call(activity, "openRecordResult", record)
            assertEquals(sessionId, field(activity, "visibleWorkoutResultSessionId"))
            val result = loadResultPresentation(app, sessionId)
            assertFalse(result.hasHeart)
            assertEquals("", result.vitals)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun linksMadeInAFreeWorkoutSurviveRecreationAndProcessDeath() {
        val ids = listOf("dumbbell_curl", "cable_pushdown", "lat_pull_down")
        @Suppress("UNCHECKED_CAST")
        fun free(activity: MainActivity) = field(activity, "freeExercises") as MutableList<RoutineExercise>
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
        val saved = android.os.Bundle()
        try {
            ids.forEach { id -> free(controller.get()) += call(controller.get(), "newRoutineExercise", WorkoutData.catalog.first { it.id == id }) as RoutineExercise }
            free(controller.get()).toggleSuperset(1)
            call(controller.get(), "showFreeWorkout")
            controller.recreate()
            assertEquals(ids, free(controller.get()).map { it.exercise.id })
            assertEquals(listOf(false, true), free(controller.get()).chainStates())
            controller.saveInstanceState(saved)
        } finally { controller.pause().stop().destroy() }
        val reborn = Robolectric.buildActivity(MainActivity::class.java).create(saved).start().resume().visible()
        try { assertEquals(listOf(false, true), free(reborn.get()).chainStates()) } finally { reborn.pause().stop().destroy() }
    }

    // QA2-08: a theme or font-size change rebuilds the Activity; routine, free-workout and exercise-list screens came back as home.
    @Test fun routineFreeAndLibraryScreensSurviveRecreationAndProcessDeath() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
        try {
            @Suppress("UNCHECKED_CAST")
            val routine = (field(controller.get(), "routines") as List<WorkoutRoutine>)[1]
            call(controller.get(), "showRoutine", routine, false, null, null, false, false)
            controller.recreate()
            assertEquals("ROUTINE", field(controller.get(), "currentScreen").toString())
            assertEquals(routine.id, (field(controller.get(), "selectedRoutine") as WorkoutRoutine).id)

            call(controller.get(), "openRoutineLibrary", field(controller.get(), "selectedRoutine"), null)
            controller.recreate()
            assertEquals("LIBRARY", field(controller.get(), "currentScreen").toString())
            // Backing out of the restored list returns to the same routine.
            (field(controller.get(), "returnFromLibrary") as () -> Unit).invoke()
            assertEquals("ROUTINE", field(controller.get(), "currentScreen").toString())
            assertEquals(routine.id, (field(controller.get(), "selectedRoutine") as WorkoutRoutine).id)

            @Suppress("UNCHECKED_CAST")
            val free = field(controller.get(), "freeExercises") as MutableList<RoutineExercise>
            free += call(controller.get(), "newRoutineExercise", WorkoutData.catalog.first { it.id == "dumbbell_curl" }) as RoutineExercise
            call(controller.get(), "showFreeWorkout")
            // Process death: a new Activity gets only the saved bundle.
            val saved = android.os.Bundle()
            controller.saveInstanceState(saved)
            controller.pause().stop().destroy()
            val reborn = Robolectric.buildActivity(MainActivity::class.java).create(saved).start().resume().visible()
            try {
                assertEquals("FREE", field(reborn.get(), "currentScreen").toString())
                @Suppress("UNCHECKED_CAST")
                assertEquals(listOf("dumbbell_curl"), (field(reborn.get(), "freeExercises") as List<RoutineExercise>).map { it.exercise.id })
            } finally { reborn.pause().stop().destroy() }
        } finally {
            if (!controller.get().isDestroyed) controller.pause().stop().destroy()
        }
    }
}
