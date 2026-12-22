package dev.kyungmin.watchcoach.phone

import android.content.pm.ActivityInfo
import androidx.activity.OnBackPressedCallback
import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.ui.OverlayState
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Where the system back goes from each screen. From target 36 the system only calls the dispatcher, never onBackPressed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenBackTest {
    private fun field(activity: MainActivity, name: String): Any? =
        MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)
    private fun call(activity: MainActivity, name: String, vararg args: Any?): Any? =
        MainActivity::class.java.declaredMethods.first { it.name == name && it.parameterCount == args.size }
            .apply { isAccessible = true }.invoke(activity, *args)
    private fun place(activity: MainActivity) = "${field(activity, "currentScreen")}/${field(activity, "currentTab")}"
    private fun settle() = shadowOf(android.os.Looper.getMainLooper()).idle()
    private fun back(activity: MainActivity) {
        settle()
        activity.onBackPressedDispatcher.onBackPressed()
        settle()
    }
    private fun withActivity(block: (MainActivity) -> Unit) {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        try { block(controller.get()) } finally { controller.pause().stop().destroy() }
    }
    private fun startWorkout() {
        val now = System.currentTimeMillis()
        SessionStore(RuntimeEnvironment.getApplication()).saveActive(WorkoutSnapshot(
            sessionId = "back", routineId = "back-routine", exerciseIndex = 0, setIndex = 0,
            plannedSets = listOf(PlannedSetSnapshot(0, "dumbbell_curl", 0, 10, 12.5, false, exerciseName = "덤벨 컬")),
            performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
            paused = false, startedAtMs = now, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = null, captureStates = emptyMap()))
    }

    @Test fun everyTabGoesHomeFirstAndHomeLeavesTheApp() = withActivity { activity ->
        for (tab in listOf("showRecords", "showStats", "showMenu", "showCalibration")) {
            call(activity, tab)
            back(activity)
            assertEquals(tab, "ROOT/HOME", place(activity))
            assertFalse(activity.isFinishing)
        }
        // Home hands back to the system once, and the screens still answer when the app is opened again.
        back(activity)
        assertEquals("ROOT/HOME", place(activity))
        call(activity, "showMenu"); back(activity)
        assertEquals("ROOT/HOME", place(activity))
    }

    @Test fun aRoutineGoesHomeAndADetailGoesBackToWhereItWasOpened() = withActivity { activity ->
        @Suppress("UNCHECKED_CAST") val routine = (field(activity, "routines") as List<WorkoutRoutine>)[0]
        call(activity, "showRoutine", routine, false, null, null, false, false)
        val exercise = routine.exercises[0].exercise
        val toRoutine: () -> Unit = { call(activity, "showRoutine", routine, false, null, null, false, false) }
        call(activity, "showExerciseInfo", exercise, toRoutine)
        assertEquals("EXERCISE_INFO/HOME", place(activity))
        back(activity)
        assertEquals("ROUTINE/HOME", place(activity))
        back(activity)
        assertEquals("ROOT/HOME", place(activity))
    }

    @Test fun backNeverEndsARunningWorkout() {
        startWorkout()
        withActivity { activity ->
            assertEquals("ACTIVE", field(activity, "currentScreen").toString())
            back(activity)
            assertEquals("ROUTINE", field(activity, "currentScreen").toString())
            back(activity)
            assertEquals("ROOT/HOME", place(activity))
            back(activity)
            assertNotNull("Home asks before stopping", (field(activity, "overlays") as OverlayState).current)
            assertFalse(activity.isFinishing)
            assertNotNull(field(activity, "activeWorkout"))
        }
    }

    /** A sheet, keypad or rest panel re-registers whenever the app comes back, so the screen's own back has to stay underneath. */
    @Test fun whateverIsOpenOnTheScreenAnswersFirstEvenAfterTheBackground() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            call(activity, "showMenu")
            var closed = 0
            val open = object : OnBackPressedCallback(true) { override fun handleOnBackPressed() { closed++; isEnabled = false } }
            activity.onBackPressedDispatcher.addCallback(activity, open)
            controller.pause().stop().start().resume()
            back(activity)
            assertEquals(1, closed)
            assertEquals("ROOT/MENU", place(activity))
            back(activity)
            assertEquals("ROOT/HOME", place(activity))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun theAppTargets36AndTheCameraKeepsItsPortraitLock() {
        val app = RuntimeEnvironment.getApplication()
        assertEquals(36, app.applicationInfo.targetSdkVersion)
        val camera = app.packageManager.getActivityInfo(android.content.ComponentName(app, CalibrationCameraActivity::class.java), 0)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, camera.screenOrientation)
    }
}
