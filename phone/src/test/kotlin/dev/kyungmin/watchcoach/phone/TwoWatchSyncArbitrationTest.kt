package dev.kyungmin.watchcoach.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Two watches connected to one phone keep separate command revisions and never let an idle watch clobber the active watch. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TwoWatchSyncArbitrationTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = SessionStore(app)
    private val outbox get() = PhoneCommandOutbox(app)

    private fun set(index: Int, completed: Boolean = false) = PlannedSetSnapshot(
        0, "dumbbell_curl", index, 10, 20.0, completed, exerciseName = "덤벨 컬", restSeconds = 60,
        setId = "set-$index", attemptId = "try-$index", identityRequired = true,
        performedReps = if (completed) 10 else null, repSource = if (completed) SetRepSource.WATCH else null,
    )

    private fun seedSession(id: String = "two-watch"): WorkoutSnapshot {
        val snap = WorkoutSnapshot(
            sessionId = id, routineId = "r", routineName = "팔", exerciseIndex = 0, setIndex = 0,
            plannedSets = listOf(set(0), set(1)), performedReps = emptyMap(), phase = WorkoutPhase.WORKING,
            restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = 1_000L,
            pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap(),
        )
        assertTrue(store.saveActive(snap))
        return snap
    }

    private fun invokeHandle(listener: PhoneWearListenerService, path: String, payload: String, nodeId: String?) {
        PhoneWearListenerService::class.java
            .getDeclaredMethod("handlePayload", String::class.java, String::class.java, String::class.java)
            .apply { isAccessible = true }
            .invoke(listener, path, payload, nodeId)
    }

    @Test
    fun secondaryWatchAckDoesNotClearPendingCommandAndRetrySkipsSecondary() {
        seedSession()
        assertTrue(outbox.observePeer("two-watch", "watch-a", WatchOwnershipRank.INTERACTIVE))
        val pending = outbox.enqueue(WearSync.command("SET", "two-watch", "dumbbell_curl", 0, 10))
        val rev = WearSync.parse(pending)[10]

        // Secondary watch replies APPLIED first: pending stays for watch-a.
        assertEquals(CommandAckResult.IGNORED, outbox.receiveAck("1|two-watch|$rev|APPLIED|$rev", "watch-b"))
        assertEquals(pending, outbox.pendingForDelivery())
        assertFalse("watch-b already confirmed this rev", outbox.shouldDeliverTo("watch-b", pending))
        assertTrue("watch-a still needs this rev", outbox.shouldDeliverTo("watch-a", pending))

        // Retry via PhoneWearBridge sends only to watch-a, not watch-b.
        val deliveredTo = Collections.synchronizedList(mutableListOf<String>())
        val latch = CountDownLatch(1)
        val bridge = PhoneWearBridge(
            app,
            connectedNodes = { listOf("watch-a", "watch-b") },
            sendToNode = { nodeId, path, _ ->
                if (path == WearSync.PATH_COMMAND) {
                    deliveredTo += nodeId
                    latch.countDown()
                }
            },
        )
        try {
            bridge.retryPendingCommand()
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertEquals(listOf("watch-a"), deliveredTo.toList())
        } finally {
            bridge.close()
        }

        // Active watch confirms rev -> outbox clears.
        assertEquals(CommandAckResult.APPLIED, outbox.receiveAck("1|two-watch|$rev|APPLIED|$rev", "watch-a"))
        assertNull(outbox.pending())
    }

    @Test
    fun secondaryWatchStaleOrBlockedAckCannotDisruptActiveWatch() {
        seedSession()
        assertTrue(outbox.observePeer("two-watch", "watch-a", WatchOwnershipRank.INTERACTIVE))
        val pending = outbox.enqueue(WearSync.command("SET", "two-watch", "dumbbell_curl", 0, 10))
        val rev = WearSync.parse(pending)[10].toLong()

        var rejectedReason: String? = null
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                rejectedReason = intent.getStringExtra("reason")
            }
        }
        app.registerReceiver(receiver, IntentFilter(PhoneWearListenerService.ACTION_COMMAND_REJECTED), Context.RECEIVER_NOT_EXPORTED)
        try {
            val listener = Robolectric.buildService(PhoneWearListenerService::class.java).get()
            invokeHandle(listener, WearSync.PATH_COMMAND_ACK, "1|two-watch|$rev|STALE|999", "watch-b")
            invokeHandle(listener, WearSync.PATH_COMMAND_ACK, "1|two-watch|$rev|CLOSED_SESSION|$rev", "watch-b")
            invokeHandle(listener, WearSync.PATH_COMMAND_ACK, "1|two-watch|$rev|INVALID|$rev", "watch-b")
            shadowOf(Looper.getMainLooper()).idle()

            assertNull("secondary rejection must not alert UI", rejectedReason)
            assertEquals("pending command stays deliverable for watch-a", pending, outbox.pendingForDelivery())
            val next = outbox.enqueue(WearSync.command("SET", "two-watch", "dumbbell_curl", 0, 10))
            assertEquals("secondary STALE|999 must not jump active revision", rev + 1, WearSync.parse(next)[10].toLong())
        } finally {
            app.unregisterReceiver(receiver)
        }
    }

    @Test
    fun secondaryWatchLiveDoesNotOverwriteActiveWatchCountOrRefreshHeardTime() {
        val snap = seedSession()
        val live = WorkoutLiveCount(app)
        val listener = Robolectric.buildService(PhoneWearListenerService::class.java).get()

        val liveBroadcasts = mutableListOf<String>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                liveBroadcasts += intent.getStringExtra("payload").orEmpty()
            }
        }
        app.registerReceiver(receiver, IntentFilter(PhoneWearListenerService.ACTION_LIVE), Context.RECEIVER_NOT_EXPORTED)
        try {
            // Active watch-a reports 7 reps.
            val watchALive = WearSync.liveState("two-watch", "dumbbell_curl", "덤벨 컬", 0, 7, 10, 20.0, 110,
                "WORKING", true, setId = "set-0", attemptId = "try-0")
            invokeHandle(listener, WearSync.PATH_LIVE, watchALive, "watch-a")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(7, live.count(snap, snap.plannedSets[0]))
            assertEquals(1, liveBroadcasts.size)

            // 20 seconds later watch-a is silent, while idle watch-b sends 0 reps.
            ShadowSystemClock.advanceBy(Duration.ofSeconds(20))
            val watchBLive = WearSync.liveState("two-watch", "dumbbell_curl", "덤벨 컬", 0, 0, 10, 20.0, 0,
                "WORKING", true, setId = "set-0", attemptId = "try-0")
            invokeHandle(listener, WearSync.PATH_LIVE, watchBLive, "watch-b")
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals("idle watch-b must not overwrite watch-a reps", 7, live.count(snap, snap.plannedSets[0]))
            assertEquals("idle watch-b must not broadcast over watch-a UI", 1, liveBroadcasts.size)

            // Because watch-b did not refresh HEARD, adjusting on phone still knows watch-a is out of touch.
            assertTrue(live.adjust(snap, snap.plannedSets[0], 1))
            assertTrue("watch-a is out of touch despite watch-b chatter", live.prefs.getBoolean(WorkoutLiveCount.AWAY, false))
        } finally {
            app.unregisterReceiver(receiver)
        }
    }

    @Test
    fun secondaryWatchPlanAckDoesNotSuppressPlanDeliveryToActiveWatch() {
        seedSession()
        assertTrue(outbox.observePeer("two-watch", "watch-a", WatchOwnershipRank.INTERACTIVE))
        val sender = WatchPlanSender(app)
        val encoded = sender.due()!!
        val fp = WatchPlan.decode(encoded).fingerprint

        // watch-b ACKs the plan, but active watch-a has not.
        WatchPlanSender.held(app, fp, "watch-b")
        assertNotNull("watch-a still needs the plan", sender.due())

        // Once watch-a ACKs the plan, sending stops; watch-b clearing its plan does not clobber watch-a.
        WatchPlanSender.held(app, fp, "watch-a")
        assertNull(sender.due())
        WatchPlanSender.held(app, "", "watch-b")
        assertNull(sender.due())
    }

    @Test
    fun closedSessionStopTriggeredBySecondaryWatchTargetsOnlyThatWatch() {
        val snap = seedSession("closed-two")
        FinishedWorkoutStore(app).finish(snap.copy(plannedSets = listOf(set(0, completed = true), set(1))), "팔", 5)
        assertTrue(store.clearActive("closed-two"))
        assertTrue(outbox.observePeer("closed-two", "watch-a", WatchOwnershipRank.INTERACTIVE))

        val listener = Robolectric.buildService(PhoneWearListenerService::class.java).get()
        val staleLive = WearSync.liveState("closed-two", "dumbbell_curl", "덤벨 컬", 0, 3, 10, 20.0, 95,
            "WORKING", true, setId = "set-0", attemptId = "try-0")
        invokeHandle(listener, WearSync.PATH_LIVE, staleLive, "watch-b")

        val pending = outbox.pending()!!
        val parsed = WearSync.parse(pending)
        assertEquals("COMPLETE", parsed[1])
        assertEquals("closed-two", parsed[2])
        assertFalse(outbox.shouldDeliverTo("watch-a", pending))
        assertTrue(outbox.shouldDeliverTo("watch-b", pending))

        val rev = parsed[10]
        // watch-a replying CLOSED_SESSION must not clear watch-b's targeted stop.
        assertEquals(CommandAckResult.IGNORED, outbox.receiveAck("1|closed-two|$rev|CLOSED_SESSION|$rev", "watch-a"))
        assertEquals(pending, outbox.pending())
        // watch-b confirming APPLIED clears it.
        assertEquals(CommandAckResult.APPLIED, outbox.receiveAck("1|closed-two|$rev|APPLIED|$rev", "watch-b"))
        assertNull(outbox.pending())
    }
}
