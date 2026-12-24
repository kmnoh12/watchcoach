package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Looper
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowVibrator
import java.time.Duration

/** The count the wrist shows, corrections included, decides the target buzz and how long quiet ends the set. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CorrectedTargetTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
    private val service get() = controller.get()
    private fun field(name: String) = WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }
    private val running get() = field("running").getBoolean(service)
    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun begin() {
        service.onStartCommand(Intent().putExtra("command", "START").putExtra("session", "corrected").putExtra("exerciseId", "external_rotation")
            .putExtra("setId", "set").putExtra("attemptId", "try").putExtra("targetReps", 10), 0, 1)
        field("measurementReady").set(service, true)
    }
    /** One counted rep, and whether it buzzed the long target pattern. */
    private fun rep(): Boolean {
        ShadowVibrator.reset()
        WearWorkoutService::class.java.getDeclaredMethod("recordDetectedRep").apply { isAccessible = true }.invoke(service)
        idle(300)
        val vibrator = shadowOf(app.getSystemService(android.os.Vibrator::class.java))
        return vibrator.pattern?.contentEquals(longArrayOf(0L, 300L, 100L, 300L)) == true
    }

    @After fun close() { controller.destroy() }

    @Test fun theTargetBuzzComesAtTheShownTenthRepAndOnlyThen() {
        begin()
        field("repAdjustment").set(service, 2) // two the watch missed, added on the phone
        val buzzed = (1..10).filter { rep() }
        assertEquals("detected rep 8 shows 10", listOf(8), buzzed)
    }

    @Test fun aWristCorrectionMovesTheTargetBuzzToo() {
        begin()
        repeat(5) { rep() }
        WristCount(app).set("corrected", "set", "try", 7, 5)
        assertEquals(listOf(8), (6..10).filter { rep() })
    }

    @Test fun aCorrectionThatJumpsPastTheTargetNeverBuzzesLate() {
        begin()
        repeat(8) { rep() }
        WristCount(app).set("corrected", "set", "try", 12, 8)
        assertTrue((9..14).none { rep() })
    }

    @Test fun aSetShownAtItsTargetEndsAfterTheShortQuiet() {
        begin()
        field("repAdjustment").set(service, 2)
        repeat(8) { rep() }
        idle(1_500)
        assertFalse(running)
    }

    @Test fun aSetShownShortOfItsTargetKeepsTheLongQuiet() {
        begin()
        repeat(10) { if (it < 9) rep() }
        WristCount(app).set("corrected", "set", "try", 8, 9)
        idle(5_000)
        assertTrue(running)
    }
}
