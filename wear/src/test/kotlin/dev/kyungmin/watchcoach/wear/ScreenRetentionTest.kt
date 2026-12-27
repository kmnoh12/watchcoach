package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.view.WindowManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenRetentionTest {
    private fun state(activity: MainActivity, running: Boolean = false, paused: Boolean = false,
        resting: Boolean = false, restPaused: Boolean = false, session: String = "workout", maySleep: Boolean = false) {
        MainActivity::class.java.getDeclaredMethod("applyRuntimeState", Intent::class.java).apply { isAccessible = true }
            .invoke(activity, Intent().putExtra("running", running).putExtra("paused", paused)
                .putExtra("resting", resting).putExtra("restPaused", restPaused)
                .putExtra("session", session).putExtra("setId", "set").putExtra("restMaySleep", maySleep))
    }

    private fun isKeptOn(activity: MainActivity) = activity.window.attributes.flags and
        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0

    @Test fun homeAndCompletedWorkoutUseTheSystemTimeout() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()
        state(activity, running = true)
        assertTrue(isKeptOn(activity))
        state(activity, session = "")
        assertFalse(isKeptOn(activity))
        assertEquals(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE, activity.window.attributes.screenBrightness)
    }

    @Test fun anActiveSetKeepsTenPercentAndAPauseStaysAwakeAtSystemBrightness() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()
        state(activity, running = true)
        assertTrue(isKeptOn(activity))
        assertEquals(0.1f, activity.window.attributes.screenBrightness)
        state(activity, paused = true)
        assertTrue(isKeptOn(activity))
        assertEquals(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE, activity.window.attributes.screenBrightness)
        state(activity, running = true)
        assertTrue(isKeptOn(activity))
        assertEquals(0.1f, activity.window.attributes.screenBrightness)
    }

    @Test fun countingDownAndFrozenRestKeepTheDisplayOnAtSystemBrightness() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()
        state(activity, resting = true)
        assertTrue(isKeptOn(activity))
        assertEquals(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE, activity.window.attributes.screenBrightness)
        state(activity, paused = true, restPaused = true)
        assertTrue(isKeptOn(activity))
    }

    @Test fun theWaitingScreenStaysLitForTwoMinutesThenTimesOut() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        assertTrue(isKeptOn(controller.get()))
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(121))
        assertFalse(isKeptOn(controller.get()))
        controller.pause().stop().destroy()
    }
}
