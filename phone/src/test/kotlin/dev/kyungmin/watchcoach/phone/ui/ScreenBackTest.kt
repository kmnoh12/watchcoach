package dev.kyungmin.watchcoach.phone.ui

import android.content.pm.ActivityInfo
import dev.kyungmin.watchcoach.core.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import dev.kyungmin.watchcoach.phone.*
import org.junit.Assert.*
import org.junit.Rule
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
    @get:Rule val compose = createEmptyComposeRule()

    private fun field(activity: MainActivity, name: String): Any? =
        MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)
    private fun call(activity: MainActivity, name: String, vararg args: Any?): Any? =
        MainActivity::class.java.declaredMethods.first { it.name == name && it.parameterCount == args.size }
            .apply { isAccessible = true }.invoke(activity, *args)
    private fun place(activity: MainActivity) = "${field(activity, "currentScreen")}/${field(activity, "currentTab")}"
    /** A sheet registers its back handler when Compose draws the next frame. */
    private fun settle() {
        shadowOf(android.os.Looper.getMainLooper()).idle()
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(500)
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }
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

    @Test fun anOpenSheetClosesBeforeItsScreen() = withActivity { activity ->
        call(activity, "showMenu")
        val overlays = field(activity, "overlays") as OverlayState
        call(activity, "showAddSheet")
        settle()
        assertNotNull(overlays.current)
        back(activity)
        assertNull(overlays.current)
        assertEquals("ROOT/MENU", place(activity))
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
            back(activity)
            assertNull((field(activity, "overlays") as OverlayState).current)
            assertFalse(activity.isFinishing)
            assertNotNull(field(activity, "activeWorkout"))
        }
    }

    /** The keypad and rest panel register after a stop and start too, so the screen's own back has to stay underneath. */
    @Test fun aSheetStillClosesFirstAfterTheAppWasInTheBackground() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            call(activity, "showMenu"); call(activity, "showAddSheet")
            settle()
            controller.pause().stop().start().resume()
            back(activity)
            assertNull((field(activity, "overlays") as OverlayState).current)
            assertEquals("ROOT/MENU", place(activity))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun theAppTargets36AndTheCameraKeepsItsPortraitLock() {
        val app = RuntimeEnvironment.getApplication()
        assertEquals(36, app.applicationInfo.targetSdkVersion)
        val camera = app.packageManager.getActivityInfo(android.content.ComponentName(app, CalibrationCameraActivity::class.java), 0)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, camera.screenOrientation)
    }
}
