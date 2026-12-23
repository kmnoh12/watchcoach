package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The editor page pauses counting. A recreated screen (or a restarted app) opens on the main page and never saw that
 * pause, while the service restores it: the set must not stay uncounted with no way back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ko-rKR-w216dp-h216dp-round-xhdpi")
class OrphanedCountingPauseTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun state(countingPaused: Boolean, running: Boolean = true, resting: Boolean = false) {
        app.sendBroadcast(Intent(WearWorkoutService.ACTION_STATE).setPackage(app.packageName)
            .putExtra("session", "orphan").putExtra("setId", "set-1").putExtra("attemptId", "a-1")
            .putExtra("exerciseId", "bench").putExtra("exerciseName", "벤치 프레스").putExtra("paired", true)
            .putExtra("running", running).putExtra("resting", resting).putExtra("paused", false)
            .putExtra("countingPaused", countingPaused)
            .putExtra("reps", 3).putExtra("targetReps", 10).putExtra("weightKg", 40.0).putExtra("phase", "WORKING"))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun sentCommands(): List<String> {
        val shadow = shadowOf(app)
        val commands = mutableListOf<String>()
        while (true) {
            val next = shadow.nextStartedService ?: break
            next.getStringExtra(WearWorkoutService.EXTRA_COMMAND)?.let(commands::add)
        }
        return commands
    }

    @Test fun aFreshScreenReleasesAPauseItDoesNotHold() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            sentCommands()
            state(countingPaused = true)
            assertTrue(sentCommands().contains("COUNTING_RESUME"))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun leavingWhileTheEditorIsOpenResumesCountingAndReturnsToTheCounter() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            val activity = controller.get()
            state(countingPaused = false)
            val pager = MainActivity::class.java.getDeclaredField("pager").apply { isAccessible = true }.get(activity) as WatchPager
            pager.show(-1)
            assertEquals(true, MainActivity::class.java.getDeclaredField("countingPausedForEdit").apply { isAccessible = true }.get(activity))
            sentCommands()
            controller.resume().pause()
            assertTrue(sentCommands().contains("COUNTING_RESUME"))
            assertEquals(0, pager.page)
        } finally { controller.stop().destroy() }
    }

    @Test fun nothingIsSentWhileCountingRunsOrDuringRest() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            sentCommands()
            state(countingPaused = false)
            state(countingPaused = true, running = false, resting = true)
            assertFalse(sentCommands().contains("COUNTING_RESUME"))
        } finally { controller.pause().stop().destroy() }
    }
}
