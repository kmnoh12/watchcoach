package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Looper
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

/** The set-done screen's short buzz must not replace the service's longer set-complete pattern. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ko-rKR-w216dp-h216dp-round-xhdpi")
class WatchSetDoneBuzzTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val vibrator get() = shadowOf(app.getSystemService(android.os.Vibrator::class.java))
    private fun state(running: Boolean, phase: String, extras: Intent.() -> Unit = {}) {
        app.sendBroadcast(Intent(WearWorkoutService.ACTION_STATE).setPackage(app.packageName)
            .putExtra("session", "buzz").putExtra("setId", "set-1").putExtra("attemptId", "a-1")
            .putExtra("exerciseId", "bench").putExtra("exerciseName", "벤치 프레스").putExtra("paired", true)
            .putExtra("running", running).putExtra("resting", false).putExtra("paused", false)
            .putExtra("reps", 10).putExtra("targetReps", 10).putExtra("weightKg", 40.0).putExtra("phase", phase).apply(extras))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Before fun clean() = ShadowVibrator.reset()

    @Test fun aSetTheWatchEndedItselfKeepsTheServicePattern() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            state(running = true, phase = "WORKING")
            ShadowVibrator.reset()
            state(running = false, phase = "READY") { putExtra("setEndCued", true) }
            assertEquals(0L, vibrator.milliseconds)
            assertNull(vibrator.pattern)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun aSetEndedElsewhereStillGetsTheShortBuzz() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            state(running = true, phase = "WORKING")
            ShadowVibrator.reset()
            state(running = false, phase = "READY")
            assertEquals(60L, vibrator.milliseconds)
        } finally { controller.pause().stop().destroy() }
    }
}
