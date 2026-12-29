package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.SystemClock
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The watch's wall clock runs ahead of the phone's: times from the phone are read on the watch's clock, and back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneClockOffsetTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val ahead = 800L
    private fun watchNow() = System.currentTimeMillis()
    private fun phoneNow() = watchNow() - ahead
    private fun deliver(path: String, payload: String): Intent? {
        val listener = Robolectric.buildService(WearCommandService::class.java).get()
        while (shadowOf(app).nextStartedService != null) Unit
        WearCommandService::class.java.getDeclaredMethod("handlePayload", String::class.java, String::class.java)
            .apply { isAccessible = true }.invoke(listener, path, payload)
        return generateSequence { shadowOf(app).nextStartedService }.lastOrNull { it.component?.className == WearWorkoutService::class.java.name }
    }
    private fun measure() { deliver("/watchcoach/time-reply", "1|${SystemClock.elapsedRealtime()}|${phoneNow()}") }
    private fun rest(end: Long) = requireNotNull(deliver(WearSync.PATH_COMMAND,
        WearSync.richCommand("REST", "s", "leg_press", "leg", 0, 10, 30.0, 60, end, "set", "try"))).getLongExtra("restEndAtMs", 0L)
    private fun sync(paused: Boolean, clock: Long, hold: Long): Intent {
        val fields = WearSync.parse(WearSync.richCommand("SYNC", "s", "plank", "plank", 0, 10, null, 60, 0, "set", "try")).toMutableList()
        while (fields.size < 31) fields.add("")
        fields[25] = clock.toString(); fields[27] = paused.toString(); fields[30] = hold.toString()
        return requireNotNull(deliver(WearSync.PATH_COMMAND, fields.joinToString("|")))
    }

    /** The test's own clock runs on while it works: far less than the difference being corrected. */
    private fun assertNear(expected: Long, actual: Long) = assertTrue("expected about $expected, was $actual", kotlin.math.abs(expected - actual) < 200)

    @Test fun clocksFiveMinutesApartStillAgreeOnTheRestAndCardioTimes() {
        for (difference in listOf(300_000L, -300_000L)) {
            val phone = watchNow() - difference
            deliver("/watchcoach/time-reply", "1|${SystemClock.elapsedRealtime()}|$phone")
            assertNear(phone + difference + 30_000, rest(phone + 30_000))
            val intent = sync(false, phone + 60_000, phone - 20_000)
            assertNear(phone + difference - 20_000, intent.getLongExtra("holdClockValue", -1))
        }
    }

    @Test fun bothSidesShowTheSameRestSecondAtEveryMoment() {
        measure()
        val phone = phoneNow()
        val phoneEnd = phone + 30_000
        val watchEnd = rest(phoneEnd)
        // Half a second from each boundary.
        for (later in listOf(500L, 1_500L, 27_500L, 28_500L, 29_500L, 30_500L)) assertEquals("after $later ms",
            RestCountdownCalculator.calculate(phone + later, phoneEnd, 60).remainingSeconds,
            RestCountdownCalculator.calculate(phone + ahead + later, watchEnd, 60).remainingSeconds)
    }

    @Test fun setAndHoldClocksAreReadOnTheWatchsClock() {
        measure()
        val phone = phoneNow()
        val intent = sync(paused = false, clock = phone + 90_000, hold = phone - 5_000)
        assertNear(phone + ahead + 90_000, intent.getLongExtra("setClockValue", -1))
        assertNear(phone + ahead - 5_000, intent.getLongExtra("holdClockValue", -1))
    }

    @Test fun pausedClocksAreDurationsAndStayAsSent() {
        measure()
        val intent = sync(paused = true, clock = 90_000, hold = 5_000)
        assertEquals(90_000L, intent.getLongExtra("setClockValue", -1))
        assertEquals(5_000L, intent.getLongExtra("holdClockValue", -1))
    }

    @Test fun theWristsRestChangeReachesThePhoneOnThePhonesClock() {
        measure()
        val command = WatchWorkoutControl("add", WatchWorkoutAction.REST_ADJUST, "s", "set", "try", seq = 1,
            deltaSeconds = 10, restSeconds = 70, restEndAtMs = watchNow() + 40_000)
        val phoneEnd = phoneNow() + 40_000
        val outbox = WatchWorkoutOutbox(app)
        assertTrue(outbox.enqueue(command))
        val sent = WatchWorkoutControl.decode(outbox.payload(command)).restEndAtMs!!
        assertNear(phoneEnd, sent)
        assertEquals("sent again, it is the same message", sent, WatchWorkoutControl.decode(outbox.payload(command)).restEndAtMs)
        assertEquals("the phone's echo is the wrist's own end", command.restEndAtMs!!, rest(sent))
    }

    @Test fun aLateFirstReplyAlignsTheRunningRestAndItsEchoOnlyOnce() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val phoneEnd = phoneNow() + 30_000
            val command = sync(paused = false, clock = 0, hold = 0)
                .putExtra("syncPhase", "RESTING")
                .putExtra("restEndAtMs", rest(phoneEnd))
            val service = controller.get()
            service.onStartCommand(command, 0, 1)
            measure()
            val tick = WearWorkoutService::class.java.getDeclaredField("restTicker").apply { isAccessible = true }
            (tick.get(service) as Runnable).run()
            val state = shadowOf(app).broadcastIntents.last { it.action == WearWorkoutService.ACTION_STATE }
            val watchEnd = state.getLongExtra("restEndAtMs", 0L)
            assertNear(phoneEnd + ahead, watchEnd)
            assertEquals(watchEnd, rest(phoneEnd))
            assertEquals(phoneEnd, PhoneClock(app).toPhone(watchEnd))
            deliver("/watchcoach/time-reply", "1|${SystemClock.elapsedRealtime()}|${phoneNow() - 500}")
            assertEquals(watchEnd, rest(phoneEnd))
        } finally { controller.destroy() }
    }

    @Test fun aFirstReplyDuringTheFinalCuesKeepsTheDeadline() {
        val end = phoneNow() + 2_000
        assertEquals(end, rest(end))
        measure()
        assertEquals(end, PhoneClock(app).alignRest(end, watchNow()))
        assertEquals(end, rest(end))
    }

    @Test fun aMeasurementAloneDoesNotMoveAnExistingPair() {
        val phoneEnd = phoneNow() + 30_000
        val first = rest(phoneEnd)
        assertEquals("unmeasured: as before", phoneEnd, first)
        measure()
        assertEquals(first, rest(phoneEnd))
        assertNear(phoneEnd + 60_000 + ahead, rest(phoneEnd + 60_000))
    }

    @Test fun aLostFirstProbeCanBeRetriedDuringTheStartCountdown() {
        val clock = PhoneClock(app)
        assertTrue(clock.shouldAsk())
        assertFalse(clock.shouldAsk())
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(3))
        assertTrue(clock.shouldAsk())
        measure()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(3))
        assertFalse(clock.shouldAsk())
    }

    @Test fun aSlowReplyIsNotBelieved() {
        deliver("/watchcoach/time-reply", "1|${SystemClock.elapsedRealtime() - 30_000}|${phoneNow()}")
        val phoneEnd = phoneNow() + 30_000
        assertEquals(phoneEnd, rest(phoneEnd))
    }

    @Test fun liveAndCompletionTimesLeaveOnThePhonesClock() {
        measure()
        val sentAt = phoneNow()
        val live = WearSync.liveState("s", "leg_press", "leg", 0, 8, 10, 30.0, 100, "SET_COMPLETE", false, watchNow() + 60_000,
            setId = "set", attemptId = "try", completionId = "done")
        val fields = WearSync.parse(PhoneClock(app).liveToPhone(live))
        assertNear(sentAt, fields[11].toLong())
        assertNear(sentAt + 60_000, fields[12].toLong())
    }
}
