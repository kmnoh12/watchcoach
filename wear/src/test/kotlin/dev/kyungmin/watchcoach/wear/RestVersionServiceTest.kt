package dev.kyungmin.watchcoach.wear

import android.content.Intent
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RestVersionServiceTest {
    private fun command(type: String) = Intent().putExtra("command", type).putExtra("session", "rest-session")
        .putExtra("exerciseId", "leg_press").putExtra("setId", "set").putExtra("attemptId", "attempt")
        .putExtra("targetReps", 8).putExtra("restSeconds", 90)
    private fun state() = shadowOf(RuntimeEnvironment.getApplication()).broadcastIntents.last { it.action == WearWorkoutService.ACTION_STATE }
    private fun sync(rev: Long, seq: Long, end: Long) = command("SYNC").putExtra("syncPhase", "RESTING")
        .putExtra("restRev", rev).putExtra("watchRestSeq", seq).putExtra("restEndAtMs", end)
    private fun start(service: WearWorkoutService): Long {
        val end = System.currentTimeMillis() + 90_000
        service.onStartCommand(command("START").putExtra("commandRevision", 1L), 0, 1)
        service.onStartCommand(sync(1, 0, end).putExtra("commandRevision", 2L), 0, 2)
        return end
    }

    @Test fun unitChangeAtTheSameRestRevisionKeepsTheDeadlineAndSurvivesRecreation() {
        var controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val end = start(controller.get())
            controller.get().onStartCommand(sync(1, 0, end + 10_000).putExtra("commandRevision", 3L)
                .putExtra("weightUnit", "lb").putExtra("previousWeightUnit", "kg"), 0, 3)
            assertEquals(end, state().getLongExtra("restEndAtMs", 0))
            assertEquals("lb", state().getStringExtra("weightUnit"))
            assertEquals("kg", state().getStringExtra("previousWeightUnit"))
            controller.destroy()
            controller = Robolectric.buildService(WearWorkoutService::class.java).create()
            assertEquals("lb", state().getStringExtra("weightUnit"))
            controller.get().onStartCommand(sync(1, 0, end).putExtra("commandRevision", 5L).putExtra("weightUnit", "kg"), 0, 4)
            controller.get().onStartCommand(sync(1, 0, end).putExtra("commandRevision", 4L).putExtra("weightUnit", "lb"), 0, 5)
            assertEquals("kg", state().getStringExtra("weightUnit"))
            assertEquals(end, state().getLongExtra("restEndAtMs", 0))
        } finally { controller.destroy() }
    }

    @Test fun theRingIsMeasuredAgainstTheLongestTimeLeftInThisRest() {
        var controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val service = controller.get(); start(service)
            fun total() = state().getLongExtra("restTotalMs", 0)
            assertEquals(90_000.0, total().toDouble(), 50.0)
            service.onStartCommand(command("REST_ADJUST").putExtra("deltaSeconds", -10), 0, 3)
            assertEquals(90_000.0, total().toDouble(), 50.0)
            repeat(3) { service.onStartCommand(command("REST_ADJUST").putExtra("deltaSeconds", 10), 0, 4) }
            assertEquals(110_000.0, total().toDouble(), 2_000.0)
            val longest = total()
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(5))
            service.onStartCommand(command("REST_PAUSE"), 0, 5)
            assertEquals(longest.toDouble(), total().toDouble(), 100.0)
            service.onStartCommand(command("REST_RESUME"), 0, 6)
            service.onStartCommand(command("REST_ADJUST").putExtra("deltaSeconds", -10), 0, 7)
            assertEquals(longest.toDouble(), total().toDouble(), 100.0)
            val end = state().getLongExtra("restEndAtMs", 0)

            controller.destroy()
            controller = Robolectric.buildService(WearWorkoutService::class.java).create()

            assertEquals(end, state().getLongExtra("restEndAtMs", 0))
            assertEquals(longest, total())

            controller.destroy()
            val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("workout-runtime", 0)
            val oldState = org.json.JSONObject(prefs.getString("state", null)!!)
            oldState.remove("restRingLongestMs")
            assertTrue(prefs.edit().putString("state", oldState.toString()).commit())
            controller = Robolectric.buildService(WearWorkoutService::class.java).create()
            assertEquals(end, state().getLongExtra("restEndAtMs", 0))
            assertTrue(total() in 90_000L until longest)
        } finally { controller.destroy() }
    }

    @Test fun phoneRepCorrectionsUpdateWearWithoutReplacingTheAttemptOrRestDeadline() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val service = controller.get()
            service.onStartCommand(command("START").putExtra("commandRevision", 1L), 0, 1)
            service.onStartCommand(command("SYNC").putExtra("syncPhase", "WORKING").putExtra("restRev", 0L)
                .putExtra("commandRevision", 2L).putExtra("repAdjustment", 2), 0, 2)
            assertEquals(2, state().getIntExtra("reps", -1))
            assertEquals("attempt", state().getStringExtra("attemptId"))
            // Only the UI count has been adjusted. A SET for the same paused attempt must preserve the raw count too.
            WearWorkoutService::class.java.getDeclaredField("reps").apply { isAccessible = true }.setInt(service, 5)
            service.onStartCommand(command("SYNC").putExtra("syncPhase", "PAUSED").putExtra("restRev", 1L)
                .putExtra("commandRevision", 3L).putExtra("repAdjustment", 2), 0, 3)
            service.onStartCommand(command("SET").putExtra("restRev", 2L)
                .putExtra("commandRevision", 4L).putExtra("repAdjustment", 2), 0, 4)
            assertFalse(state().getBooleanExtra("paused", true))
            assertEquals(7, state().getIntExtra("reps", -1))
            val end = System.currentTimeMillis() + 90_000
            service.onStartCommand(sync(3, 0, end).putExtra("commandRevision", 5L), 0, 5)
            service.onStartCommand(sync(3, 0, end + 10_000).putExtra("commandRevision", 6L)
                .putExtra("lastSetReps", 11), 0, 6)
            assertEquals(11, state().getIntExtra("lastSetReps", -1))
            assertEquals(end, state().getLongExtra("restEndAtMs", 0))
        } finally { controller.destroy() }
    }

    @Test fun rapidEditsKeepLocalDeadlineUntilAcknowledgedAndShuffledSyncsConvergeExactly() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val service = controller.get(); val end = start(service)
            for (delta in listOf(10, 10, -10, 10)) service.onStartCommand(command("REST_ADJUST").putExtra("deltaSeconds", delta), 0, 3)
            val latest = WatchWorkoutOutbox(RuntimeEnvironment.getApplication()).pending().single()
            assertEquals(4L, latest.seq); assertEquals(end + 20_000, latest.restEndAtMs)
            val expected = latest.restEndAtMs!!
            service.onStartCommand(sync(3, 2, end - 10_000).putExtra("commandRevision", 10L), 0, 4)
            assertEquals(expected, state().getLongExtra("restEndAtMs", 0))
            // A rest revision takes precedence even when the transport revision arrived out of order.
            service.onStartCommand(sync(5, 4, expected + 1_234).putExtra("commandRevision", 8L), 0, 5)
            assertEquals(expected + 1_234, state().getLongExtra("restEndAtMs", 0))
            for (rev in listOf(1L, 4L, 5L, 2L)) {
                service.onStartCommand(sync(rev, 4, end).putExtra("commandRevision", 20L + rev), 0, 6)
                assertEquals(expected + 1_234, state().getLongExtra("restEndAtMs", 0))
            }
            service.onStartCommand(command("REST").putExtra("restEndAtMs", end), 0, 7)
            assertEquals(expected + 1_234, state().getLongExtra("restEndAtMs", 0))
        } finally { controller.destroy() }
    }

    @Test fun aRefusedRestChangeGivesWayToThePhoneStateItKeptOut() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val service = controller.get(); start(service)
            service.onStartCommand(command("REST_ADJUST").putExtra("deltaSeconds", 10), 0, 3)
            val adjust = WatchWorkoutOutbox(RuntimeEnvironment.getApplication()).pending().single()
            // The phone skipped the rest while the change was on its way, so it refuses the change.
            service.onStartCommand(command("SYNC").putExtra("syncPhase", "WORKING").putExtra("restRev", 2L).putExtra("commandRevision", 3L), 0, 4)
            assertTrue(state().getBooleanExtra("resting", false))
            service.onStartCommand(Intent().putExtra("command", "WORKOUT_CONTROL_ACK").putExtra("payload",
                WatchWorkoutControlAck(adjust.commandId, adjust.sessionId, adjust.setId, adjust.attemptId, WatchWorkoutControlStatus.STALE).encode()), 0, 5)
            assertFalse("The rest goes on although the phone is in the set", state().getBooleanExtra("resting", true))
            assertTrue(state().getBooleanExtra("running", false))
        } finally { controller.destroy() }
    }

    @Test fun aPausedRestShortenedToNothingIsStillAPausedRest() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val service = controller.get(); start(service)
            service.onStartCommand(sync(2, 0, System.currentTimeMillis() + 5_000).putExtra("commandRevision", 3L), 0, 3)
            service.onStartCommand(command("REST_PAUSE"), 0, 4)
            service.onStartCommand(command("REST_ADJUST").putExtra("deltaSeconds", -10), 0, 5)
            assertTrue(state().getBooleanExtra("restPaused", false))
            service.onStartCommand(command("REST_RESUME"), 0, 6)
            assertFalse("The wrist can go on by itself", state().getBooleanExtra("paused", true))
        } finally { controller.destroy() }
    }

    @Test fun aTwoHundredTapRestAdjustBurstKeepsOneLatestDeadlineAndDoesNotThrow() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val service = controller.get(); val end = start(service)
            var expected = end
            repeat(200) { i ->
                val delta = if (i % 2 == 0) 10 else -10
                service.onStartCommand(command("REST_ADJUST").putExtra("deltaSeconds", delta), 0, 10 + i)
                expected += delta * 1_000L
            }
            val pending = WatchWorkoutOutbox(RuntimeEnvironment.getApplication()).pending()
            assertEquals("A burst must coalesce into the newest command", 1, pending.size)
            assertEquals(200L, pending.single().seq)
            assertEquals(expected, pending.single().restEndAtMs)
            assertEquals(expected, state().getLongExtra("restEndAtMs", 0))
        } finally { controller.destroy() }
    }

    @Test fun localPauseFreezesImmediatelyAndLatestResumeSurvivesOldPhoneStatesAndRecreation() {
        var controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val end = start(controller.get())
            controller.get().onStartCommand(command("REST_PAUSE"), 0, 3)
            val pause = WatchWorkoutOutbox(RuntimeEnvironment.getApplication()).pending().single()
            assertEquals(WatchWorkoutAction.REST_PAUSE, pause.action); assertEquals(1L, pause.seq)
            assertTrue(state().getBooleanExtra("restPaused", false)); assertTrue(state().getBooleanExtra("paused", false))
            val frozen = state().getLongExtra("pausedRestRemainingMs", 0)
            assertTrue(frozen > 0)
            controller.get().onStartCommand(sync(2, 0, end), 0, 4)
            assertEquals(frozen, state().getLongExtra("pausedRestRemainingMs", 0))
            controller.destroy()
            controller = Robolectric.buildService(WearWorkoutService::class.java).create()
            assertEquals(1L, state().getLongExtra("watchRestSeq", 0))
            assertEquals(2L, state().getLongExtra("restRev", 0))
            assertEquals(frozen, state().getLongExtra("pausedRestRemainingMs", 0))
            controller.get().onStartCommand(command("REST_RESUME"), 0, 5)
            val resume = WatchWorkoutOutbox(RuntimeEnvironment.getApplication()).pending().single()
            assertEquals(WatchWorkoutAction.REST_RESUME, resume.action); assertEquals(2L, resume.seq)
            assertFalse(state().getBooleanExtra("paused", true)); assertTrue(state().getBooleanExtra("resting", false))
            assertEquals(resume.restEndAtMs!!, state().getLongExtra("restEndAtMs", 0))
            controller.get().onStartCommand(sync(3, 1, 0).putExtra("syncPhase", "PAUSED")
                .putExtra("pausedRestRemainingMs", frozen), 0, 6)
            assertFalse(state().getBooleanExtra("paused", true))
            controller.get().onStartCommand(sync(4, 2, resume.restEndAtMs!!), 0, 7)
            assertEquals(resume.restEndAtMs!!, state().getLongExtra("restEndAtMs", 0))
            assertEquals(4L, state().getLongExtra("restRev", 0))
            controller.get().onStartCommand(sync(5, 2, 0).putExtra("syncPhase", "PAUSED")
                .putExtra("pausedRestRemainingMs", 12_345L), 0, 8)
            assertEquals(0L, state().getLongExtra("restEndAtMs", -1))
            assertEquals(12_345L, state().getLongExtra("pausedRestRemainingMs", 0))
            controller.get().onStartCommand(sync(5, 2, end), 0, 9)
            assertTrue(state().getBooleanExtra("restPaused", false))
            assertEquals(12_345L, state().getLongExtra("pausedRestRemainingMs", 0))
        } finally { controller.destroy() }
    }
}
