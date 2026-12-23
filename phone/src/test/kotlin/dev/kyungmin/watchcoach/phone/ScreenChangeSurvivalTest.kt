package dev.kyungmin.watchcoach.phone

import android.content.res.Configuration
import android.view.ViewGroup
import dev.kyungmin.watchcoach.phone.ui.OverlayState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Folding, unfolding, turning the phone or connecting a keyboard must not rebuild the screen: whatever is open
 * (a sheet, the keypad, the rest panel) lives in the screen and would be gone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenChangeSurvivalTest {
    private fun field(activity: MainActivity, name: String): Any? =
        MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)
    private fun call(activity: MainActivity, name: String, vararg args: Any?) =
        MainActivity::class.java.declaredMethods.first { it.name == name && it.parameterCount == args.size }
            .apply { isAccessible = true }.invoke(activity, *args)

    @Test fun runningWorkoutAndOpenDialogSurviveFoldRotationAndKeyboard() {
        RuntimeEnvironment.setQualifiers("ko-rKR-w360dp-h780dp-port-nokeys-nonav")
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
        try {
            val activity = controller.get()
            @Suppress("UNCHECKED_CAST")
            val routine = (field(activity, "routines") as List<WorkoutRoutine>)[1]
            call(activity, "startWorkout", routine, 0, 0, null)
            call(activity, "showNewRoutineDialog")
            val root = field(activity, "root") as ViewGroup
            val screen = root.getChildAt(root.childCount - 1)
            val workout = field(activity, "activeWorkout")
            val dialog = (field(activity, "overlays") as OverlayState).current
            val shown = field(activity, "currentScreen").toString()
            assertNotNull(workout)
            assertNotNull(dialog)
            fun change(edit: Configuration.() -> Unit) {
                controller.configurationChange(Configuration(controller.get().resources.configuration).apply(edit))
            }
            fun window(width: Int, height: Int, size: Int): Configuration.() -> Unit = {
                screenWidthDp = width
                screenHeightDp = height
                smallestScreenWidthDp = minOf(width, height)
                orientation = if (width > height) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
                screenLayout = (screenLayout and Configuration.SCREENLAYOUT_SIZE_MASK.inv()) or size
            }
            val keyboardConnected: Configuration.() -> Unit = {
                keyboard = Configuration.KEYBOARD_QWERTY
                keyboardHidden = Configuration.KEYBOARDHIDDEN_NO
                navigation = Configuration.NAVIGATION_DPAD
            }
            val longScreen: Configuration.() -> Unit = { screenLayout = screenLayout xor Configuration.SCREENLAYOUT_LONG_YES }
            listOf(
                "unfolded" to window(830, 900, Configuration.SCREENLAYOUT_SIZE_LARGE),
                "folded" to window(360, 780, Configuration.SCREENLAYOUT_SIZE_NORMAL),
                "turned" to window(780, 360, Configuration.SCREENLAYOUT_SIZE_NORMAL),
                "cover screen" to window(360, 374, Configuration.SCREENLAYOUT_SIZE_SMALL),
                "keyboard connected" to keyboardConnected,
                "only the screen shape flag changed" to longScreen,
            ).forEach { (name, edit) ->
                change(edit)
                assertSame(name, activity, controller.get())
                assertSame(name, screen, root.getChildAt(root.childCount - 1))
                assertSame(name, workout, field(activity, "activeWorkout"))
                assertSame(name, dialog, (field(activity, "overlays") as OverlayState).current)
                assertEquals(name, shown, field(activity, "currentScreen").toString())
            }
            // The check can fail: a change the app does not declare does rebuild the Activity.
            change { fontScale = 1.5f }
            assertNotSame(activity, controller.get())
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
