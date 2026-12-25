package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Looper
import dev.kyungmin.watchcoach.core.WearSync
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** A watch that lost the phone mid-workout asks for it now and then, so a workout ended there can be ended here. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LostPhoneAskTest {
    private val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
    private val service get() = controller.get()
    private fun field(name: String) = WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }
    private val sent = java.util.Collections.synchronizedList(mutableListOf<String>())
    private fun record() = field("outboundExecutor").set(service, object : java.util.concurrent.ThreadPoolExecutor(1, 1, 0,
        java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue<Runnable>()) {
        override fun execute(command: Runnable) { sent.add(command.javaClass.getDeclaredField("path").apply { isAccessible = true }.get(command) as String) }
    })
    private fun minutes(count: Int) = repeat(count * 20) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
    }
    private fun asks() = sent.count { it == WearSync.PATH_RECONNECT }

    @After fun close() { controller.destroy() }

    @Test fun aPausedWorkoutWithoutThePhoneAsksAboutTwiceAMinute() {
        service.onStartCommand(Intent().putExtra("command", "START").putExtra("session", "lost").putExtra("exerciseId", "leg_press")
            .putExtra("setId", "set").putExtra("attemptId", "try"), 0, 1)
        service.onStartCommand(Intent().putExtra("command", "PAUSE").putExtra("session", "lost"), 0, 2)
        record()
        // The phone has been silent for longer than the watch waits.
        field("lastPhoneHeartbeatAtMs").set(service, System.currentTimeMillis() - 60_000)
        minutes(2)
        assertTrue("$sent", asks() in 2..5)
    }

    @Test fun nothingIsAskedWithoutAWorkout() {
        record()
        minutes(2)
        assertEquals(0, asks())
    }

    @Test fun aWaitingOrUnilateralWorkoutWithoutThePhoneStillAsks() {
        service.onStartCommand(Intent().putExtra("command", "START").putExtra("session", "lost-wait")
            .putExtra("exerciseId", "one_arm_dumbbell_row").putExtra("setId", "set").putExtra("attemptId", "try"), 0, 1)
        // Simulate READY / OTHER_SIDE_WORKING where running=false, resting=false, paused=false.
        field("running").set(service, false)
        field("resting").set(service, false)
        field("paused").set(service, false)
        record()
        field("lastPhoneHeartbeatAtMs").set(service, System.currentTimeMillis() - 60_000)
        minutes(2)
        assertTrue("$sent", asks() in 2..5)
    }
}
