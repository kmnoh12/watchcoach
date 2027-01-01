package dev.kyungmin.watchcoach.wear

import android.content.Intent
import dev.kyungmin.watchcoach.core.DetectorCompatibility
import dev.kyungmin.watchcoach.core.WearSync
import android.os.Handler
import android.os.Looper
import android.os.Vibrator
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchBatteryServiceTest {
    private fun setTime(service: WearWorkoutService, field: String, time: Long) {
        service.javaClass.getDeclaredField(field).apply { isAccessible = true }.setLong(service, time)
    }

    private fun field(service: WearWorkoutService, name: String) =
        service.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(service)

    private fun cmd(type: String, revision: Long = 0, exercise: String = "barbell_biceps_curl") = Intent()
        .putExtra("command", type).putExtra("commandRevision", revision).putExtra("session", "battery-session")
        .putExtra("exerciseId", exercise).putExtra("setId", "set").putExtra("attemptId", "attempt")
        .putExtra("targetReps", 8).putExtra("restSeconds", 60)

    private fun state() = shadowOf(RuntimeEnvironment.getApplication()).broadcastIntents
        .last { it.action == WearWorkoutService.ACTION_STATE }

    private fun invoke(service: WearWorkoutService, name: String) {
        service.javaClass.getDeclaredMethod(name).apply { isAccessible = true }.invoke(service)
    }

    @Test fun editingAnArmedSetStopsIdleEndChecksUntilCountingResumes() {
        val owner = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val service = owner.get()
            service.onStartCommand(cmd("START", 1), 0, 1)
            invoke(service, "beginMeasurementCounting")
            invoke(service, "recordDetectedRep")
            val handler = field(service, "handler") as Handler
            val tick = field(service, "setEndTicker") as Runnable
            assertTrue(handler.hasCallbacks(tick))
            service.onStartCommand(cmd("COUNTING_PAUSE"), 0, 2)
            assertTrue(field(service, "countingPaused") as Boolean)
            assertFalse(handler.hasCallbacks(tick))
            tick.run()
            assertFalse(handler.hasCallbacks(tick))
            service.onStartCommand(cmd("COUNTING_RESUME"), 0, 3)
            assertTrue(handler.hasCallbacks(tick))
        } finally { owner.destroy() }
    }
    @Test fun noRecurringEndChecksUntilFirstRep() {
        val owner = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val service = owner.get()
            service.onStartCommand(cmd("START", 1), 0, 1)
            invoke(service, "beginMeasurementCounting")
            val handler = field(service, "handler") as Handler
            val tick = field(service, "setEndTicker") as Runnable
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(handler.hasCallbacks(tick))
            invoke(service, "recordDetectedRep")
            assertTrue(handler.hasCallbacks(tick))
        } finally { owner.destroy() }
    }

    @Test fun restoredRepNeedsFreshContinuousQuietButNoFurtherRep() =
        checkRestoredQuiet("barbell_biceps_curl")

    @Test fun restoredPullUpEndsWithFreshQuietEvenWithoutASecondRep() =
        checkRestoredQuiet("pull_up")

    private fun checkRestoredQuiet(exercise: String) {
        val first = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            PhoneDetectorSupport.onHeartbeat(first.get(), WearSync.heartbeat("phone", detectors = DetectorCompatibility.announced))
            first.get().onStartCommand(cmd("START", 1, exercise), 0, 1)
            if (exercise == "pull_up") {
                assertEquals(false, field(first.get(), "measurementReady"))
                val event = first.get().javaClass.getDeclaredMethod("processSensorEvent", Integer.TYPE, java.lang.Long.TYPE,
                    Integer.TYPE, FloatArray::class.java).apply { isAccessible = true }
                repeat(65) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
                    val ns = android.os.SystemClock.elapsedRealtimeNanos()
                    event.invoke(first.get(), android.hardware.Sensor.TYPE_ACCELEROMETER, ns, 3, floatArrayOf(0f, 0f, 9.81f))
                    event.invoke(first.get(), android.hardware.Sensor.TYPE_GYROSCOPE, ns, 3, FloatArray(3))
                }
                assertEquals(true, field(first.get(), "measurementReady"))
            } else invoke(first.get(), "beginMeasurementCounting")
            invoke(first.get(), "recordDetectedRep")
        } finally { first.destroy() }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
        val second = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val service = second.get()
            assertEquals(1, field(service, "reps"))
            if (exercise == "pull_up") {
                assertEquals(true, field(service, "measurementReady"))
                org.junit.Assert.assertNotNull(field(service, "hangReference"))
            }
            val event = service.javaClass.getDeclaredMethod("processSensorEvent", Integer.TYPE, java.lang.Long.TYPE,
                Integer.TYPE, FloatArray::class.java).apply { isAccessible = true }
            fun sample() {
                val ns = android.os.SystemClock.elapsedRealtimeNanos()
                event.invoke(service, android.hardware.Sensor.TYPE_ACCELEROMETER, ns, 3, floatArrayOf(0f, 0f, 9.81f))
                event.invoke(service, android.hardware.Sensor.TYPE_GYROSCOPE, ns, 3, FloatArray(3))
            }
            repeat(80) {
                sample()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            }
            assertEquals(true, field(service, "measurementReady"))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
            assertEquals(true, field(service, "running"))
            repeat(350) {
                sample()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            }
            assertEquals(true, field(service, "running"))
            sample()
            assertEquals(false, field(service, "running"))
            assertEquals(1, field(service, "reps"))
        } finally { second.destroy() }
    }

    @Test fun hourOfSetAndRestSnapshotsSavesTheSummaryAtBoundariesAndEverySixteenSeconds() {
        val tally = WatchSessionTally.get(RuntimeEnvironment.getApplication())
        val savedAt = WatchSessionTally::class.java.getDeclaredField("savedAtMs").apply { isAccessible = true }
        var saves = 0
        repeat(3600) { second ->
            val working = second % 120 < 60
            val now = 1_000L + second * 1_000L
            tally.observe("hour", "set-${second / 120}", "attempt", working, !working, false,
                8, 20.0, 95, now)
            if (savedAt.getLong(tally) == now) saves++
        }
        // Three interval saves per set, one at its end, and three during rest.
        // The first session save and one extra interval save in each later set make eight per pair.
        assertEquals(240, saves)
        val summary = requireNotNull(tally.finish("hour", 3_601_000L))
        assertEquals(30, summary.sets)
        assertEquals(95, summary.averageHeartRate)
    }
    @Test fun hourOfStableSetAndRestTrafficKeepsTheCompactPhoneCadence() {
        val telemetry = RestTelemetry()
        val heartbeat = WearSync.heartbeat("phone", compactRest = true, compactSet = true)
        var setMessages = 0
        var restMessages = 0
        repeat(3600) { second ->
            val now = second * 1_000L
            if (second % 3 == 0) telemetry.onHeartbeat("phone", heartbeat, now)
            val inPair = second % 120
            if (inPair < 60) setMessages += telemetry.setPaths("phone", now).size
            else restMessages += telemetry.paths("phone", now, immediate = inPair == 60).size
        }
        assertEquals(1800, setMessages)
        assertEquals(360, restMessages)
    }

    @Test fun stableRestUsesTheScreenClockWithoutSendingIdenticalSnapshots() {
        val owner = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val service = owner.get()
            service.onStartCommand(cmd("START", 1), 0, 1)
            val end = System.currentTimeMillis() + 60_000L
            service.onStartCommand(cmd("REST", 2).putExtra("restEndAtMs", end), 0, 2)
            val tick = field(service, "restTicker") as Runnable
            val handler = field(service, "handler") as Handler
            val event = service.javaClass.getDeclaredMethod("processSensorEvent", Integer.TYPE, java.lang.Long.TYPE,
                Integer.TYPE, FloatArray::class.java).apply { isAccessible = true }
            val before = field(service, "uiBroadcastCount") as Int
            val live = field(service, "liveStateCount") as Int
            // The JVM's wall clock can differ from the simulated sensor clock. Keep the rest
            // deadline fixed while measuring unchanged readings, then drive the cue boundaries.
            repeat(300) {
                org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(200))
                setTime(service, "restOffset", System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime())
                event.invoke(service, android.hardware.Sensor.TYPE_HEART_RATE,
                    android.os.SystemClock.elapsedRealtimeNanos(), 3, floatArrayOf(0f))
            }
            assertEquals("Unchanged readings should not redraw the rest screen", 0,
                (field(service, "uiBroadcastCount") as Int) - before)
            org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            event.invoke(service, android.hardware.Sensor.TYPE_HEART_RATE,
                android.os.SystemClock.elapsedRealtimeNanos(), 3, floatArrayOf(95f))
            assertEquals(95, state().getIntExtra("heartRate", 0))
            assertEquals(before + 1, field(service, "uiBroadcastCount"))
            for (second in 3L downTo 0L) {
                setTime(service, "restEndAtMs", System.currentTimeMillis() + second * 1_000L)
                handler.removeCallbacks(tick)
                tick.run()
                assertEquals(second, field(service, "lastRestCueSecond"))
            }
            assertEquals(4, (field(service, "liveStateCount") as Int) - live)
            assertFalse(state().getBooleanExtra("resting", true))
            assertEquals("One changed reading, three cues and the end", 5,
                (field(service, "uiBroadcastCount") as Int) - before)
        } finally { owner.destroy() }
    }

    @Test fun shorteningRestIntoLastSecondsVibratesImmediatelyAndKeepsTheSharedDeadline() {
        val owner = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val service = owner.get()
            service.onStartCommand(cmd("START", 1), 0, 1)
            val deadline = System.currentTimeMillis() + 22_000L
            service.onStartCommand(cmd("REST", 2).putExtra("restEndAtMs", deadline), 0, 2)
            assertEquals(22L, field(service, "lastRestCueSecond"))
            service.onStartCommand(cmd("REST_ADJUST").putExtra("deltaSeconds", -20), 0, 3)
            assertEquals(deadline - 20_000L, state().getLongExtra("restEndAtMs", 0))
            assertEquals(2L, field(service, "lastRestCueSecond"))
            assertEquals(70L, shadowOf(service.getSystemService(Vibrator::class.java)).milliseconds)
            val tick = field(service, "restTicker") as Runnable
            val handler = field(service, "handler") as Handler
            assertTrue(handler.hasCallbacks(tick))
            setTime(service, "restEndAtMs", System.currentTimeMillis() + 1_000L)
            handler.removeCallbacks(tick)
            tick.run()
            assertEquals(1L, field(service, "lastRestCueSecond"))
            setTime(service, "restEndAtMs", System.currentTimeMillis())
            handler.removeCallbacks(tick)
            tick.run()
            assertEquals(0L, field(service, "lastRestCueSecond"))
            assertFalse(handler.hasCallbacks(tick))
            assertFalse(state().getBooleanExtra("resting", true))
        } finally { owner.destroy() }
    }

    @Test fun reconnectRefreshesRestEvenBeforeTheHeartbeatWatchdogExpires() {
        val owner = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val service = owner.get()
            service.onStartCommand(cmd("START", 1), 0, 1)
            service.onStartCommand(cmd("REST", 2).putExtra("restEndAtMs", System.currentTimeMillis() + 60_000L), 0, 2)
            assertEquals(true, field(service, "paired"))
            val before = field(service, "liveStateCount") as Int
            service.onStartCommand(cmd("REST_LINK_READY"), 0, 3)
            assertEquals(before + 1, field(service, "liveStateCount"))
        } finally { owner.destroy() }
    }

    @Test fun pausedAutomaticEndHasNoPendingChecksAndResumeRestartsIt() {
        val owner = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val service = owner.get()
            val handler = field(service, "handler") as Handler
            val tick = field(service, "setEndTicker") as Runnable
            service.onStartCommand(cmd("START", 1), 0, 1)
            assertTrue(handler.hasCallbacks(tick))
            service.javaClass.getDeclaredField("measurementReady").apply { isAccessible = true }.setBoolean(service, true)
            service.onStartCommand(cmd("PAUSE", 2), 0, 2)
            assertFalse(handler.hasCallbacks(tick))
            tick.run()
            assertFalse(handler.hasCallbacks(tick))
            service.onStartCommand(cmd("RESUME", 3), 0, 3)
            assertTrue(state().getBooleanExtra("running", false))
            assertTrue(handler.hasCallbacks(tick))
        } finally { owner.destroy() }
    }

    @Test fun finishedTimedSetAndReachedHoldStopTheirServiceTicker() {
        val owner = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val service = owner.get()
            val handler = field(service, "handler") as Handler
            val tick = field(service, "setClockTicker") as Runnable
            service.onStartCommand(cmd("START", 1, "leg_press")
                .putExtra("setClockValue", System.currentTimeMillis() + 500L), 0, 1)
            assertTrue(handler.hasCallbacks(tick))
            setTime(service, "setClockValue", System.currentTimeMillis())
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(true, field(service, "setClockFinished"))
            assertFalse(handler.hasCallbacks(tick))
            service.onStartCommand(cmd("SET", 2, "custom_hold").putExtra("setId", "hold")
                .putExtra("holdExercise", true).putExtra("holdTargetSeconds", 1)
                .putExtra("holdClockValue", System.currentTimeMillis()), 0, 2)
            assertTrue(handler.hasCallbacks(tick))
            setTime(service, "holdClockValue", System.currentTimeMillis() - 1_000L)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            assertEquals(true, field(service, "setClockFinished"))
            assertFalse(handler.hasCallbacks(tick))
            assertTrue(state().getBooleanExtra("running", false))
        } finally { owner.destroy() }
    }
}
