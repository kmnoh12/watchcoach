package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowVibrator
import java.time.Duration

/**
 * A newer vibrate() call from the same app replaces the one still playing. These tests pin that nothing
 * fires after the set-complete pattern (or after a pause) and cuts it short.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SetEndHapticsTest {
    private val vibrator get() = shadowOf(RuntimeEnvironment.getApplication().getSystemService(android.os.Vibrator::class.java))
    private fun field(name: String) = WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun command(type: String, revision: Long) = Intent().putExtra("command", type).putExtra("session", "haptics")
        .putExtra("exerciseId", "external_rotation").putExtra("setId", "set").putExtra("attemptId", "attempt")
        .putExtra("targetReps", 3).putExtra("commandRevision", revision)
    private fun delayedRep(service: WearWorkoutService, cueDelayMs: Long) =
        WearWorkoutService::class.java.getDeclaredMethod("recordDetectedRepAt", Long::class.javaPrimitiveType,
            java.lang.Long::class.java, Long::class.javaPrimitiveType).apply { isAccessible = true }
            .invoke(service, SystemClock.elapsedRealtimeNanos(), null, cueDelayMs)
    private fun nothingVibratedSinceReset() = vibrator.milliseconds == 0L && vibrator.pattern == null

    @Before fun clean() = ShadowVibrator.reset()

    @Test fun aHeldBackTargetCueDoesNotCutTheSetCompletePatternShort() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(command("START", 1), 0, 1)
            field("measurementReady").set(service, true)
            field("reps").set(service, 2)
            delayedRep(service, 500L) // the third (target) rep holds its cue back toward the bottom of the motion
            service.onStartCommand(command("SET_COMPLETE", 2), 0, 2)
            assertFalse(field("running").getBoolean(service))
            assertArrayEquals(longArrayOf(0L, 300L, 100L, 300L, 100L, 300L), vibrator.pattern)
            ShadowVibrator.reset()
            idle(1_000)
            assertTrue("the delayed target cue replaced the set-complete pattern", nothingVibratedSinceReset())
        } finally { controller.destroy() }
    }

    @Test fun aHeldBackRepCueStaysSilentOnceThePhonePausesTheSet() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(command("START", 1), 0, 1)
            field("measurementReady").set(service, true)
            delayedRep(service, 400L)
            service.onStartCommand(command("PAUSE", 2), 0, 2)
            assertTrue(field("paused").getBoolean(service))
            ShadowVibrator.reset()
            idle(1_000)
            assertTrue("a paused set buzzed for a rep", nothingVibratedSinceReset())
        } finally { controller.destroy() }
    }

    @Test fun theServiceMarksTheSetItEndedWithItsOwnCompletionPattern() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            val states = mutableListOf<Intent>()
            RuntimeEnvironment.getApplication().registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context, intent: Intent) { states += intent }
            }, android.content.IntentFilter(WearWorkoutService.ACTION_STATE), android.content.Context.RECEIVER_NOT_EXPORTED)
            service.onStartCommand(command("START", 1), 0, 1)
            idle(0)
            assertFalse(states.last().getBooleanExtra("setEndCued", true))
            service.onStartCommand(command("SET_COMPLETE", 2), 0, 2)
            idle(0)
            assertTrue(states.last().getBooleanExtra("setEndCued", false))
            service.onStartCommand(command("REST", 3).putExtra("setId", "next").putExtra("attemptId", "next-attempt")
                .putExtra("restEndAtMs", System.currentTimeMillis() + 60_000), 0, 3)
            idle(0)
            assertFalse("another set must not inherit the cue", states.last().getBooleanExtra("setEndCued", true))
        } finally { controller.destroy() }
    }
}
