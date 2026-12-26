package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import dev.kyungmin.watchcoach.core.WearSync
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.math.abs

/**
 * F11 guard: with a phone clock measurement, a count whose set ended before the phone's finish still carries
 * a time on the phone's clock, so the phone does not reject it as "after the finish".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CountedTimeOnPhoneClockTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
    private val service get() = controller.get()
    private var startId = 0
    private val ahead = 8_000L
    private fun phoneNow() = System.currentTimeMillis() - ahead
    private fun field(name: String) = WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
    private fun command(type: String) {
        service.onStartCommand(Intent().putExtra("command", type).putExtra("session", "s").putExtra("exerciseId", "external_rotation")
            .putExtra("setId", "set-s").putExtra("attemptId", "try").putExtra("targetReps", 10), 0, ++startId)
        idle()
    }

    @After fun close() { controller.destroy() }

    @Test fun aRetryUsesTheNewClockSampleWithoutChangingTheSavedCount() {
        val clock = PhoneClock(app)
        val payload = WearSync.liveState("s", "external_rotation", "x", 0, 5, 10, 20.0, 0,
            "SET_COMPLETE", false, completionId = "done", setId = "set-s", attemptId = "try")
        val saved = clock.liveToPhone(payload)
        val first = WearSync.parse(saved)
        assertNotNull(WearSync.completionAge(first))
        Thread.sleep(20)
        val retry = WearSync.parse(clock.completionForDelivery(saved))
        assertTrue(WearSync.completionAge(retry)!! > WearSync.completionAge(first)!!)
        clock.accept("1|${SystemClock.elapsedRealtime()}|${phoneNow()}")
        val measured = WearSync.parse(clock.completionForDelivery(saved))
        assertNull(WearSync.completionAge(measured))
        assertTrue(abs(first[11].toLong() - ahead - measured[11].toLong()) < 50L)
        assertEquals(first[16], measured[16])
    }

    @Test fun theCountSentAtFinishCarriesThePhonesClock() {
        PhoneClock(app).accept("1|${SystemClock.elapsedRealtime()}|${phoneNow()}")
        command("START")
        field("measurementReady").set(service, true)
        repeat(5) {
            WearWorkoutService::class.java.getDeclaredMethod("recordDetectedRep").apply { isAccessible = true }.invoke(service)
            idle()
        }
        val lastRepPhone = phoneNow()
        Thread.sleep(1_200)
        command("STOP")
        val sent = WearSync.parse(field("pendingCompletion").get(service) as String)
        assertNull(WearSync.completionAge(sent))
        assertEquals("the watch did not count the reps", "5", sent[5])
        val countedAt = sent[11].toLong()
        assertTrue("countedAt is ${countedAt - lastRepPhone}ms off the phone's clock at the last rep", abs(countedAt - lastRepPhone) < 500)
    }
}
