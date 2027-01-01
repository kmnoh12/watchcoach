package dev.kyungmin.watchcoach.wear

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import android.os.SystemClock
import android.os.Vibrator
import dev.kyungmin.watchcoach.core.WearSync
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
import java.util.concurrent.PriorityBlockingQueue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RepCueSyncTest {
    private val vibrator get() = shadowOf(RuntimeEnvironment.getApplication().getSystemService(Vibrator::class.java))
    private fun field(name: String) = WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun command(type: String, revision: Long, setId: String = "set", attemptId: String = "attempt") = Intent()
        .putExtra("command", type)
        .putExtra("session", "cue-sync")
        .putExtra("exerciseId", "chest_press")
        .putExtra("setId", setId)
        .putExtra("attemptId", attemptId)
        .putExtra("targetReps", 5)
        .putExtra("restSeconds", 60)
        .putExtra("commandRevision", revision)

    private fun delayedRep(service: WearWorkoutService, cueDelayMs: Long) {
        WearWorkoutService::class.java.getDeclaredMethod(
            "recordDetectedRepAt",
            Long::class.javaPrimitiveType,
            java.lang.Long::class.java,
            Long::class.javaPrimitiveType,
        ).apply { isAccessible = true }.invoke(service, SystemClock.elapsedRealtimeNanos(), null, cueDelayMs)
    }

    private fun callBroadcast(service: WearWorkoutService, force: Boolean = true) {
        WearWorkoutService::class.java.getDeclaredMethod("broadcastState", Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(service, force)
    }

    private fun callSendLive(service: WearWorkoutService, phase: String, recording: Boolean, force: Boolean) {
        WearWorkoutService::class.java.getDeclaredMethod(
            "sendLiveState",
            String::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
        ).apply { isAccessible = true }.invoke(service, phase, recording, force, false, false)
    }

    private fun registerStateLog(): MutableList<Intent> {
        val states = mutableListOf<Intent>()
        RuntimeEnvironment.getApplication().registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) { states += intent }
            },
            IntentFilter(WearWorkoutService.ACTION_STATE),
            Context.RECEIVER_NOT_EXPORTED,
        )
        return states
    }

    private fun latestPersistedReps(service: WearWorkoutService): Int {
        assertTrue(service.drainPersistence())
        val raw = service.getSharedPreferences("workout-runtime", Context.MODE_PRIVATE).getString("state", null)
        assertNotNull(raw)
        return org.json.JSONObject(raw!!).getInt("reps")
    }

    @Before fun clean() = ShadowVibrator.reset()

    @Test fun delayedRepHoldsWatchDisplayAndPeriodicLiveStateUntilHapticWhileKeepingRealRepsAuthoritative() {
        val states = registerStateLog()
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(command("START", 1), 0, 1)
            field("measurementReady").set(service, true)
            idle(0)
            states.clear()
            ShadowVibrator.reset()

            delayedRep(service, 400L)

            // Authoritative real count and checkpoint are immediate.
            assertEquals(1, field("reps").getInt(service))
            assertEquals(1, latestPersistedReps(service))
            assertEquals(0L, vibrator.milliseconds)

            // Mid-delay periodic UI broadcast must NOT jump ahead of the haptic.
            callBroadcast(service, force = true)
            idle(100)
            assertEquals("watch screen must stay at 0 before cueDelayMs elapses", 0, states.last().getIntExtra("reps", -1))
            assertEquals(0L, vibrator.milliseconds)

            // Mid-delay periodic live state must NOT leak 1 to the phone before the haptic.
            val announcedMethod = WearWorkoutService::class.java.getDeclaredMethod("announcedReps").apply { isAccessible = true }
            assertEquals(0, announcedMethod.invoke(service))

            // Once cueDelayMs elapses, haptic fires and watch screen advances to 1 together.
            idle(320)
            assertEquals(100L, vibrator.milliseconds)
            assertEquals(1, states.last().getIntExtra("reps", -1))
            assertEquals(1, announcedMethod.invoke(service))
        } finally {
            controller.destroy()
        }
    }

    @Test fun overlappingDelayedRepsReleaseInOrderWithoutSkipping() {
        val states = registerStateLog()
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(command("START", 1), 0, 1)
            field("measurementReady").set(service, true)
            idle(0)
            states.clear()

            delayedRep(service, 400L)
            idle(150)
            delayedRep(service, 400L)
            callBroadcast(service, force = true)
            idle(0)
            assertEquals(2, field("reps").getInt(service))
            assertEquals(0, states.last().getIntExtra("reps", -1))

            idle(260) // ~410ms after rep 1, ~260ms after rep 2
            assertEquals(1, states.last().getIntExtra("reps", -1))

            idle(160) // ~420ms after rep 2
            assertEquals(2, states.last().getIntExtra("reps", -1))
        } finally {
            controller.destroy()
        }
    }

    @Test fun pauseEditAndForcedCompletionCancelPendingBuzzAndRevealAuthoritativeReps() {
        val states = registerStateLog()
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(command("START", 1), 0, 1)
            field("measurementReady").set(service, true)
            idle(0)

            // 1) Editor COUNTING_PAUSE reveals real count and suppresses delayed buzz.
            delayedRep(service, 400L)
            ShadowVibrator.reset()
            service.onStartCommand(command("COUNTING_PAUSE", 0), 0, 2)
            idle(0)
            assertEquals("editor must see real count 1", 1, states.last().getIntExtra("reps", -1))
            idle(500)
            assertEquals("no delayed buzz while editing", 0L, vibrator.milliseconds)
            service.onStartCommand(command("COUNTING_RESUME", 0), 0, 3)
            idle(0)
            assertEquals(1, states.last().getIntExtra("reps", -1))

            // 2) PAUSE reveals real count and suppresses delayed buzz.
            delayedRep(service, 400L)
            ShadowVibrator.reset()
            service.onStartCommand(command("PAUSE", 2), 0, 4)
            idle(0)
            assertEquals("paused state must show real count 2", 2, states.last().getIntExtra("reps", -1))
            idle(500)
            assertEquals(0L, vibrator.milliseconds)
            service.onStartCommand(command("RESUME", 3), 0, 5)
            field("measurementReady").set(service, true)
            idle(0)

            // 3) Forced SET_COMPLETE cancels delayed buzz and sends authoritative count 3.
            delayedRep(service, 400L)
            ShadowVibrator.reset()
            service.onStartCommand(command("SET_COMPLETE", 4), 0, 6)
            idle(0)
            val completion = field("pendingCompletion").get(service) as String
            assertEquals("3", WearSync.parse(completion)[5])
            assertEquals(3, states.last().getIntExtra("reps", -1))
            assertArrayEquals(longArrayOf(0L, 300L, 100L, 300L, 100L, 300L), vibrator.pattern)
            ShadowVibrator.reset()
            idle(500)
            assertEquals(0L, vibrator.milliseconds)
            assertNull(vibrator.pattern)
        } finally {
            controller.destroy()
        }
    }

    @Test fun manualRepAdjustmentAppliesCleanlyAcrossDelayedCue() {
        val states = registerStateLog()
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(command("START", 1).putExtra("repAdjustment", 2), 0, 1)
            field("measurementReady").set(service, true)
            idle(0)
            assertEquals(2, states.last().getIntExtra("reps", -1))

            delayedRep(service, 400L)
            callBroadcast(service, force = true)
            idle(100)
            assertEquals("before cue, adjustment applies to announcedReps (0 + 2)", 2, states.last().getIntExtra("reps", -1))

            idle(320)
            assertEquals("after cue, adjustment applies to announcedReps (1 + 2)", 3, states.last().getIntExtra("reps", -1))
        } finally {
            controller.destroy()
        }
    }

    @Test fun nextSetArrivalCancelsPreviousSetDelayedCueAndResetsCount() {
        val states = registerStateLog()
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(command("START", 1, setId = "s1", attemptId = "a1"), 0, 1)
            field("measurementReady").set(service, true)
            delayedRep(service, 400L)
            ShadowVibrator.reset()

            service.onStartCommand(command("SET", 2, setId = "s2", attemptId = "a2"), 0, 2)
            idle(0)
            assertEquals(0, states.last().getIntExtra("reps", -1))
            idle(500)
            assertEquals("previous set cue must not buzz in new set", 0L, vibrator.milliseconds)
        } finally {
            controller.destroy()
        }
    }

    @Test fun restNumberWakesJustAfterTheSameBoundaryAsTheCue() {
        assertEquals(355L, WearWorkoutService.restBoundaryDelayMs(3_350L))
        assertEquals(1_005L, WearWorkoutService.restBoundaryDelayMs(3_000L))
    }

    private fun checkNextRestCue(service: WearWorkoutService) {
        // Robolectric advances handler uptime independently of the JVM wall clock used by the service.
        field("restEndAtMs").setLong(service, System.currentTimeMillis() + 1_900L)
        val tick = field("restTicker").get(service) as Runnable
        (field("handler").get(service) as android.os.Handler).removeCallbacks(tick)
        tick.run()
        assertEquals(2L, field("lastRestCueSecond").getLong(service))
        assertEquals(70L, vibrator.milliseconds)
    }

    @Test fun resumingInTheSameSecondDoesNotReplayTheRestCue() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(command("SYNC", 1).putExtra("syncPhase", "RESTING")
                .putExtra("restEndAtMs", System.currentTimeMillis() + 2_500L), 0, 1)
            assertEquals(70L, vibrator.milliseconds)
            service.onStartCommand(command("REST_PAUSE", 0), 0, 2)
            ShadowVibrator.reset()
            service.onStartCommand(command("REST_RESUME", 0), 0, 3)
            assertTrue(field("resting").getBoolean(service))
            assertEquals(0L, vibrator.milliseconds)
            checkNextRestCue(service)
        } finally { controller.destroy() }
    }

    @Test fun serviceRestartDoesNotReplayTheRestCue() {
        var controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            controller.get().onStartCommand(command("SYNC", 1).putExtra("syncPhase", "RESTING")
                .putExtra("restEndAtMs", System.currentTimeMillis() + 2_500L), 0, 1)
            assertEquals(70L, vibrator.milliseconds)
            controller.destroy()
            ShadowVibrator.reset()
            controller = Robolectric.buildService(WearWorkoutService::class.java).create()
            assertTrue(field("resting").getBoolean(controller.get()))
            assertEquals(0L, vibrator.milliseconds)
            checkNextRestCue(controller.get())
        } finally { controller.destroy() }
    }

    @Test fun restEndVibrationStillFiresWhenTheSleepingWatchMissedItsCountdown() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(command("START", 1, setId = "s1", attemptId = "a1"), 0, 1)
            val soon = System.currentTimeMillis() + 200L
            service.onStartCommand(command("REST", 2, setId = "s2", attemptId = "a2").putExtra("restEndAtMs", soon), 0, 2)
            idle(0)
            // The watch can sleep through 3·2·1 and wake to the phone's SET.
            field("lastRestCueSecond").setLong(service, 4L)
            ShadowVibrator.reset()

            // Phone clock hit 0 slightly earlier and delivered SET while watch still has ~200ms left.
            service.onStartCommand(command("SET", 3, setId = "s2", attemptId = "a2"), 0, 3)
            assertArrayEquals(
                "watch must still play rest-end pattern instead of silently dropping it",
                longArrayOf(0L, 100L, 70L, 100L, 70L, 200L),
                vibrator.pattern,
            )
            ShadowVibrator.reset()
            service.onStartCommand(command("SET", 3, setId = "s2", attemptId = "a2"), 0, 4)
            assertNull(vibrator.pattern)
        } finally {
            controller.destroy()
        }
    }

    @Test fun preparationAndLateHandoffUseTheSameCountdownWithoutASecondEndCue() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            val end = System.currentTimeMillis() + 2_500L
            service.onStartCommand(command("SYNC", 1).putExtra("syncPhase", "RESTING")
                .putExtra("restSeconds", 10).putExtra("restEndAtMs", end), 0, 1)
            assertEquals(70L, vibrator.milliseconds)
            ShadowVibrator.reset()
            service.onStartCommand(command("SYNC", 2).putExtra("syncPhase", "RESTING")
                .putExtra("restSeconds", 10).putExtra("restEndAtMs", end), 0, 2)
            assertEquals(0L, vibrator.milliseconds)
            // The delayed phone SET beats the watch's queued timer after sleep.
            field("restEndAtMs").setLong(service, System.currentTimeMillis() - 4_000L)
            service.onStartCommand(command("SET", 3), 0, 3)
            assertArrayEquals(longArrayOf(0L, 100L, 70L, 100L, 70L, 200L), vibrator.pattern)
            ShadowVibrator.reset()
            idle(1_000L)
            assertNull(vibrator.pattern)
        } finally { controller.destroy() }
    }

    @Test fun explicitRestSkipWithinToleranceDoesNotPlayRestEndVibration() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(command("START", 1, setId = "s1", attemptId = "a1"), 0, 1)
            val soon = System.currentTimeMillis() + 200L
            service.onStartCommand(command("REST", 2, setId = "s2", attemptId = "a2").putExtra("restEndAtMs", soon), 0, 2)
            idle(0)
            assertEquals(1L, field("lastRestCueSecond").getLong(service))
            ShadowVibrator.reset()

            // Explicit phone skip arrives within 750ms of watch deadline: must NOT play 0s rest-end cue.
            service.onStartCommand(
                command("SET", 3, setId = "s2", attemptId = "a2").putExtra("restSkipped", true),
                0, 3,
            )
            assertNull("explicit rest skip within 750ms must not vibrate rest-end", vibrator.pattern)
            assertEquals(0L, vibrator.milliseconds)

            // Same protection applies to SYNC WORKING (e.g. watch NEXT_SET resync) within 750ms of deadline.
            service.onStartCommand(
                command("REST", 4, setId = "s3", attemptId = "a3").putExtra("restEndAtMs", System.currentTimeMillis() + 200L),
                0, 4,
            )
            idle(0)
            assertEquals(1L, field("lastRestCueSecond").getLong(service))
            ShadowVibrator.reset()
            service.onStartCommand(
                command("SYNC", 5, setId = "s3", attemptId = "a3")
                    .putExtra("syncPhase", "WORKING")
                    .putExtra("restSkipped", true),
                0, 5,
            )
            assertNull("SYNC WORKING from explicit rest skip within 750ms must not vibrate rest-end", vibrator.pattern)
            assertEquals(0L, vibrator.milliseconds)
        } finally {
            controller.destroy()
        }
    }

    @Test fun restExtensionViaWatchAndPhoneResetsCueStateSoCountdownFiresAgain() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(command("START", 1, setId = "s1", attemptId = "a1"), 0, 1)
            val now = System.currentTimeMillis()
            service.onStartCommand(
                command("REST", 2, setId = "s2", attemptId = "a2")
                    .putExtra("restEndAtMs", now + 2_500L)
                    .putExtra("restRev", 1L),
                0, 2,
            )
            idle(0)
            assertEquals(3L, field("lastRestCueSecond").getLong(service))
            assertEquals(70L, vibrator.milliseconds)
            assertNotEquals("the countdown must not follow the notification vibration settings",
                android.os.VibrationAttributes.USAGE_NOTIFICATION,
                (vibrator.vibrationAttributesFromLastVibration as android.os.VibrationAttributes?)?.usage)
            ShadowVibrator.reset()

            // Path A: Watch local +10s extension during rest.
            service.onStartCommand(
                command("REST_ADJUST", 0, setId = "s2", attemptId = "a2").putExtra("deltaSeconds", 10),
                0, 3,
            )
            idle(0)
            assertTrue("watch +10s extension must advance lastRestCueSecond above 3", field("lastRestCueSecond").getLong(service) >= 12L)
            assertEquals("extending rest above 3s must not vibrate", 0L, vibrator.milliseconds)

            // Counting back down to 3s triggers countdown buzz again.
            field("restEndAtMs").setLong(service, System.currentTimeMillis() + 2_500L)
            WearWorkoutService::class.java.getDeclaredMethod("updateRestClock", Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(service, false)
            assertEquals(3L, field("lastRestCueSecond").getLong(service))
            assertEquals("3s countdown must buzz again after watch +10s extension", 70L, vibrator.milliseconds)
            ShadowVibrator.reset()

            // Path B: Phone SYNC RESTING with +10s extension (newer restRev, matching watchRestSeq).
            val seq = field("mySeq").getLong(service)
            service.onStartCommand(
                command("SYNC", 3, setId = "s2", attemptId = "a2")
                    .putExtra("syncPhase", "RESTING")
                    .putExtra("restEndAtMs", System.currentTimeMillis() + 12_500L)
                    .putExtra("restRev", 2L)
                    .putExtra("watchRestSeq", seq),
                0, 4,
            )
            idle(0)
            assertTrue("phone +10s extension must advance lastRestCueSecond above 3", field("lastRestCueSecond").getLong(service) >= 12L)
            assertEquals("extending rest via phone SYNC must not vibrate", 0L, vibrator.milliseconds)

            field("restEndAtMs").setLong(service, System.currentTimeMillis() + 2_500L)
            WearWorkoutService::class.java.getDeclaredMethod("updateRestClock", Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(service, false)
            assertEquals(3L, field("lastRestCueSecond").getLong(service))
            assertEquals("3s countdown must buzz again after phone +10s extension", 70L, vibrator.milliseconds)
        } finally {
            controller.destroy()
        }
    }

    @Test fun earlyRestSkipDoesNotPlayRestEndVibration() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(command("START", 1, setId = "s1", attemptId = "a1"), 0, 1)
            service.onStartCommand(
                command("REST", 2, setId = "s2", attemptId = "a2").putExtra("restEndAtMs", System.currentTimeMillis() + 25_000L),
                0, 2,
            )
            idle(0)
            ShadowVibrator.reset()

            service.onStartCommand(command("SET", 3, setId = "s2", attemptId = "a2"), 0, 3)
            assertNull("skipping rest with 25s left must not vibrate rest-end", vibrator.pattern)
            assertEquals(0L, vibrator.milliseconds)
        } finally {
            controller.destroy()
        }
    }

    @Test fun repLiveUpdateRanksAboveHeartRateSampleInOutboundPriority() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            val priorityMethod = WearWorkoutService::class.java.getDeclaredMethod(
                "outboundPriority",
                String::class.java,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
            ).apply { isAccessible = true }
            val repLive = priorityMethod.invoke(service, WearSync.PATH_LIVE, true, true) as Int
            val heartRate = priorityMethod.invoke(service, WearSync.PATH_HEART_RATE_SAMPLE, true, false) as Int
            val periodicLive = priorityMethod.invoke(service, WearSync.PATH_LIVE, true, false) as Int
            val control = priorityMethod.invoke(service, WearSync.PATH_COMMAND_ACK, false, false) as Int
            assertTrue("control ($control) must beat repLive ($repLive)", control < repLive)
            assertTrue("repLive ($repLive) must beat heartRate ($heartRate)", repLive < heartRate)
            assertTrue("repLive ($repLive) must beat periodicLive ($periodicLive)", repLive < periodicLive)
            assertTrue("heartRate ($heartRate) must not preempt control ($control)", heartRate > control)
        } finally {
            controller.destroy()
        }
    }

    @Test fun abortAndManualSubmitCancelPendingCueAndZeroDelayBroadcastsImmediately() {
        val states = registerStateLog()
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(command("START", 1), 0, 1)
            field("measurementReady").set(service, true)
            idle(0)
            states.clear()
            ShadowVibrator.reset()

            // Zero-delay rep broadcasts immediately without waiting for 125ms UI throttle.
            delayedRep(service, 0L)
            idle(0)
            assertEquals(100L, vibrator.milliseconds)
            assertEquals(1, states.last().getIntExtra("reps", -1))

            // STOP cancels a pending delayed cue.
            delayedRep(service, 400L)
            ShadowVibrator.reset()
            service.onStartCommand(command("STOP", 2), 0, 2)
            idle(500)
            assertEquals("aborted session must not buzz delayed rep", 0L, vibrator.milliseconds)
            assertEquals(0, field("heldBackReps").getInt(service))
        } finally {
            controller.destroy()
        }
    }

    @Test fun countingPauseDuringDelayedRepKeepsSetEndGateArmedForResume() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(command("START", 1), 0, 1)
            field("measurementReady").set(service, true)
            delayedRep(service, 400L)

            service.onStartCommand(command("COUNTING_PAUSE", 0), 0, 2)
            assertTrue("real rep armed setEndGate even while cue was held back", field("setEndHeld").getBoolean(service))
            assertEquals(0, field("heldBackReps").getInt(service))
            service.onStartCommand(command("COUNTING_RESUME", 0), 0, 3)
            assertFalse(field("setEndHeld").getBoolean(service))
            assertEquals(1, field("reps").getInt(service))
        } finally {
            controller.destroy()
        }
    }
}
