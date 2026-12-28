package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Handler
import android.view.View
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchBatteryUiTest {
    private fun field(owner: Any, name: String) =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)

    private fun state(activity: MainActivity, intent: Intent) =
        MainActivity::class.java.getDeclaredMethod("applyRuntimeState", Intent::class.java).apply { isAccessible = true }
            .invoke(activity, intent)

    private fun rest(end: Long, frozen: Long = 0L) = Intent()
        .putExtra("session", "session").putExtra("setId", "set").putExtra("attemptId", "attempt")
        .putExtra("resting", frozen == 0L).putExtra("paused", frozen > 0L).putExtra("restPaused", frozen > 0L)
        .putExtra("restEndAtMs", end).putExtra("pausedRestRemainingMs", frozen).putExtra("restSeconds", 30)

    private fun physicalWatch() {
        org.robolectric.shadows.ShadowBuild.setFingerprint("samsung/watch8/physical")
        org.robolectric.shadows.ShadowBuild.setModel("Galaxy Watch8")
    }

    @Test fun physicalWatchNeverLeavesAnEmulatorConnectionRetryingAfterStop() {
        physicalWatch()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            controller.pause().stop()
            val activity = controller.get()
            val bridge = field(activity, "emulatorBridge")
            assertFalse(bridge != null && field(bridge, "running") == true)
            val handler = field(activity, "handler") as Handler
            assertFalse(handler.hasCallbacks(field(activity, "clockTicker") as Runnable))
        } finally { controller.destroy() }
    }

    @Test fun openingAndReturningEachRequestOneWorkoutSnapshot() {
        physicalWatch()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val app = org.robolectric.Shadows.shadowOf(controller.get().application)
            fun requests() = generateSequence { app.nextStartedService }
                .filter { it.component?.className == WearWorkoutService::class.java.name }
                .map { it.getStringExtra(WearWorkoutService.EXTRA_COMMAND) }.toList()
            assertEquals(listOf("QUERY"), requests())
            controller.pause().stop().restart().start().resume().visible()
            assertEquals(listOf("QUERY"), requests())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun theRepRingIsEmptyUntilTheNewSetIsBeingCounted() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val ring = field(activity, "restRing") as View
            val face = field(activity, "face") as WatchWorkoutFace
            fun set(running: Boolean, phase: String, reps: Int) = Intent().putExtra("session", "session")
                .putExtra("setId", "set").putExtra("attemptId", "attempt").putExtra("resting", false)
                .putExtra("running", running).putExtra("phase", phase).putExtra("reps", reps).putExtra("targetReps", 8)
            fun assertEmpty() {
                // The preparation flash guard holds the earlier screen briefly.
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                    .idleFor(java.time.Duration.ofMillis(PreparationFlashGuard.HOLD_MS + 50))
                assertEquals("준비", face.value.text.toString())
                assertEquals(0f, field(ring, "progress"))
                assertEquals(0f, field(ring, "sweep"))
                assertEquals(0f, field(ring, "lapShown"))
            }
            // The previous set went past its target; its count stays in memory until the next set starts.
            state(activity, set(true, "WORKING", 10))
            assertEquals(1.25f, field(ring, "progress"))
            state(activity, set(false, "READY", 10))
            assertEmpty()
            state(activity, set(true, "WORKING", 10))
            state(activity, rest(System.currentTimeMillis() + 20_000))
            state(activity, set(false, "READY", 10))
            assertEmpty()
            state(activity, set(true, "WORKING", 2))
            assertEquals(.25f, field(ring, "progress"))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun restClockShowsEverySecondWithoutFurtherServiceSnapshots() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val face = field(activity, "face") as WatchWorkoutFace
            val tick = field(activity, "restUiTicker") as Runnable
            val end = MainActivity::class.java.getDeclaredField("restEndAtMs").apply { isAccessible = true }
            state(activity, rest(System.currentTimeMillis() + 60_000L))
            assertEquals("1:00", face.value.text.toString())
            for (second in 59 downTo 1) {
                end.setLong(activity, System.currentTimeMillis() + second * 1_000L)
                tick.run()
                assertEquals("0:%02d".format(second), face.value.text.toString())
            }
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun restRingTracksSecondsAndImmediatelyReflectsAdjustPauseResumeAndSkip() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val now = System.currentTimeMillis()
            val ring = field(activity, "restRing") as View
            val face = field(activity, "face") as WatchWorkoutFace
            val handler = field(activity, "handler") as Handler
            val tick = field(activity, "restUiTicker") as Runnable
            state(activity, rest(now + 22_000))
            assertEquals("0:22", face.value.text.toString())
            assertEquals(22f / 30, field(ring, "timedProgress") as Float, 0.001f)
            val setCountdown = ring.javaClass.getDeclaredMethod("setCountdown", Long::class.java, Long::class.java)
            setCountdown.isAccessible = true
            setCountdown.invoke(ring, 21_500L, 30_000L)
            assertEquals(22f / 30, field(ring, "timedProgress") as Float, 0.001f)
            setCountdown.invoke(ring, 21_000L, 30_000L)
            assertEquals(21f / 30, field(ring, "timedProgress") as Float, 0.001f)
            state(activity, rest(System.currentTimeMillis() + 2_000L))
            assertEquals("0:02", face.value.text.toString())
            assertEquals(2f / 30, field(ring, "timedProgress") as Float, 0.001f)
            state(activity, rest(0, frozen = 2_000))
            assertFalse(handler.hasCallbacks(tick))
            assertEquals("0:02", face.value.text.toString())
            state(activity, rest(System.currentTimeMillis() + 2_000L))
            assertTrue(handler.hasCallbacks(tick))
            state(activity, Intent().putExtra("session", "session").putExtra("setId", "next")
                .putExtra("resting", false).putExtra("running", true).putExtra("phase", "WORKING"))
            assertFalse(handler.hasCallbacks(tick))
            assertEquals(0f, field(ring, "progress"))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun hiddenActivityStopsUiAndUpdateTimersAndRebuildsTheRingOnReturn() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        try {
            val handler = field(activity, "handler") as Handler
            val tick = field(activity, "restUiTicker") as Runnable
            val ota = field(activity, "otaCoordinator")!!
            val otaHandler = field(ota, "main") as Handler
            val otaPoll = field(ota, "poll") as Runnable
            val face = field(activity, "face") as WatchWorkoutFace
            state(activity, rest(System.currentTimeMillis() + 22_000))
            assertTrue(handler.hasCallbacks(tick))
            assertTrue(otaHandler.hasCallbacks(otaPoll))
            controller.pause().stop()
            assertFalse(handler.hasCallbacks(tick))
            assertFalse(otaHandler.hasCallbacks(otaPoll))
            state(activity, rest(System.currentTimeMillis() + 9_000))
            assertEquals("0:22", face.value.text.toString())
            activity.javaClass.getDeclaredField("restEndAtMs").apply { isAccessible = true }
                .setLong(activity, System.currentTimeMillis() + 7_000L)
            controller.restart().start().resume().visible()
            assertEquals("0:07", face.value.text.toString())
            assertTrue(handler.hasCallbacks(tick))
            assertTrue(otaHandler.hasCallbacks(otaPoll))
        } finally { controller.destroy() }
    }
}
