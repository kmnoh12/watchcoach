package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WatchPeerTrackerTest {
    @Test
    fun `secondary watch applied ack does not clear active watch command and skips re-delivery to secondary`() {
        val (state0, acceptedA) = WatchPeerTracker.observeActivity(
            WatchPeerState(), "s1", "watch-a", WatchOwnershipRank.INTERACTIVE, nowElapsedMs = 1_000L,
        )
        assertTrue(acceptedA)
        assertEquals("watch-a", WatchPeerTracker.activeNodeFor(state0, "s1"))

        // Secondary watch replies APPLIED first to rev=10.
        val sec = WatchPeerTracker.evaluateCommandAck(
            state = state0,
            pendingSessionId = "s1",
            pendingCommandType = "SET",
            pendingRevision = 10L,
            targetNodeId = null,
            sourceNodeId = "watch-b",
            ackSessionId = "s1",
            ackRevision = 10L,
            ackStatus = "APPLIED",
            peerRevision = 10L,
            nowElapsedMs = 1_100L,
        )
        assertEquals(WatchAckDisposition.IGNORED, sec.disposition)
        assertEquals(10L, sec.state.peers["watch-b"]?.lastAckedRevision)
        assertFalse(WatchPeerTracker.shouldDeliverTo(sec.state, "watch-b", "s1", 10L))
        assertTrue(WatchPeerTracker.shouldDeliverTo(sec.state, "watch-a", "s1", 10L))

        // Active watch now confirms rev=10.
        val act = WatchPeerTracker.evaluateCommandAck(
            state = sec.state,
            pendingSessionId = "s1",
            pendingCommandType = "SET",
            pendingRevision = 10L,
            targetNodeId = null,
            sourceNodeId = "watch-a",
            ackSessionId = "s1",
            ackRevision = 10L,
            ackStatus = "APPLIED",
            peerRevision = 10L,
            nowElapsedMs = 1_200L,
        )
        assertEquals(WatchAckDisposition.APPLIED, act.disposition)
        assertEquals(10L, act.state.peers["watch-a"]?.lastAckedRevision)
    }

    @Test
    fun `secondary watch stale or closed ack cannot block or resync active watch`() {
        val (state0, _) = WatchPeerTracker.observeActivity(
            WatchPeerState(), "s1", "watch-a", WatchOwnershipRank.INTERACTIVE, nowElapsedMs = 1_000L,
        )
        for (status in listOf("STALE", "CLOSED_SESSION", "INVALID", "WRONG_SESSION", "WAITING_COMPLETION")) {
            val peerRev = if (status == "STALE") 500L else 10L
            val decision = WatchPeerTracker.evaluateCommandAck(
                state = state0,
                pendingSessionId = "s1",
                pendingCommandType = "SET",
                pendingRevision = 10L,
                targetNodeId = null,
                sourceNodeId = "watch-b",
                ackSessionId = "s1",
                ackRevision = 10L,
                ackStatus = status,
                peerRevision = peerRev,
                nowElapsedMs = 1_500L,
            )
            assertEquals(WatchAckDisposition.IGNORED, decision.disposition, "secondary $status must be ignored")
            assertEquals("watch-a", decision.state.activeNodeId)
        }
    }

    @Test
    fun `worn watch supersedes idle charging watch that acked start first`() {
        // Watch B on charger ACKs START rev=1 first -> provisional PASSIVE ownership.
        val startAck = WatchPeerTracker.evaluateCommandAck(
            state = WatchPeerState(),
            pendingSessionId = "s1",
            pendingCommandType = "START",
            pendingRevision = 1L,
            targetNodeId = null,
            sourceNodeId = "watch-b",
            ackSessionId = "s1",
            ackRevision = 1L,
            ackStatus = "APPLIED",
            peerRevision = 1L,
            nowElapsedMs = 1_000L,
        )
        assertEquals(WatchAckDisposition.APPLIED, startAck.disposition)
        assertEquals("watch-b", startAck.state.activeNodeId)
        assertEquals(WatchOwnershipRank.PASSIVE, startAck.state.activeRank)

        // Watch A starts counting reps -> INTERACTIVE supersedes PASSIVE immediately.
        val (afterA, acceptedA) = WatchPeerTracker.observeActivity(
            startAck.state, "s1", "watch-a", WatchOwnershipRank.INTERACTIVE, nowElapsedMs = 2_000L,
        )
        assertTrue(acceptedA)
        assertEquals("watch-a", afterA.activeNodeId)
        assertEquals(WatchOwnershipRank.INTERACTIVE, afterA.activeRank)

        // Watch B's 0-rep LIVE_WORKING cannot steal ownership back even after silence.
        val (afterIdleB, acceptedIdleB) = WatchPeerTracker.observeActivity(
            afterA, "s1", "watch-b", WatchOwnershipRank.LIVE_WORKING, nowElapsedMs = 30_000L,
        )
        assertFalse(acceptedIdleB)
        assertEquals("watch-a", afterIdleB.activeNodeId)

        // Genuine INTERACTIVE activity on Watch B after Watch A went silent (>15s) can take over.
        val (afterTakeoverB, acceptedTakeoverB) = WatchPeerTracker.observeActivity(
            afterIdleB, "s1", "watch-b", WatchOwnershipRank.INTERACTIVE, nowElapsedMs = 30_000L,
        )
        assertTrue(acceptedTakeoverB)
        assertEquals("watch-b", afterTakeoverB.activeNodeId)
    }

    @Test
    fun `delayed lower peer revision or downgrade ack from same node is ignored`() {
        val ack10 = WatchPeerTracker.evaluateCommandAck(
            state = WatchPeerState(),
            pendingSessionId = "s1",
            pendingCommandType = "SET",
            pendingRevision = 10L,
            targetNodeId = null,
            sourceNodeId = "watch-a",
            ackSessionId = "s1",
            ackRevision = 10L,
            ackStatus = "APPLIED",
            peerRevision = 10L,
            nowElapsedMs = 1_000L,
        )
        assertEquals(WatchAckDisposition.APPLIED, ack10.disposition)

        // Delayed WAITING_COMPLETION for rev=10 after rev=10 was already APPLIED.
        val delayedSame = WatchPeerTracker.evaluateCommandAck(
            state = ack10.state,
            pendingSessionId = "s1",
            pendingCommandType = "SET",
            pendingRevision = 10L,
            targetNodeId = null,
            sourceNodeId = "watch-a",
            ackSessionId = "s1",
            ackRevision = 10L,
            ackStatus = "WAITING_COMPLETION",
            peerRevision = 9L,
            nowElapsedMs = 1_100L,
        )
        assertEquals(WatchAckDisposition.IGNORED, delayedSame.disposition)

        // Out-of-order ACK for rev=11 carrying an older peerRevision=9 (< 10).
        val delayedLowerPeer = WatchPeerTracker.evaluateCommandAck(
            state = ack10.state,
            pendingSessionId = "s1",
            pendingCommandType = "SET",
            pendingRevision = 11L,
            targetNodeId = null,
            sourceNodeId = "watch-a",
            ackSessionId = "s1",
            ackRevision = 11L,
            ackStatus = "WAITING_COMPLETION",
            peerRevision = 9L,
            nowElapsedMs = 1_200L,
        )
        assertEquals(WatchAckDisposition.IGNORED, delayedLowerPeer.disposition)
    }

    @Test
    fun `targeted command delivers only to target node and ignores other nodes ack`() {
        val (state, _) = WatchPeerTracker.observeActivity(
            WatchPeerState(), "s1", "watch-a", WatchOwnershipRank.INTERACTIVE, nowElapsedMs = 1_000L,
        )
        assertFalse(WatchPeerTracker.shouldDeliverTo(state, "watch-a", "s1", 20L, targetNodeId = "watch-b"))
        assertTrue(WatchPeerTracker.shouldDeliverTo(state, "watch-b", "s1", 20L, targetNodeId = "watch-b"))

        val fromA = WatchPeerTracker.evaluateCommandAck(
            state = state,
            pendingSessionId = "s1",
            pendingCommandType = "COMPLETE",
            pendingRevision = 20L,
            targetNodeId = "watch-b",
            sourceNodeId = "watch-a",
            ackSessionId = "s1",
            ackRevision = 20L,
            ackStatus = "CLOSED_SESSION",
            peerRevision = 20L,
            nowElapsedMs = 1_200L,
        )
        assertEquals(WatchAckDisposition.IGNORED, fromA.disposition)

        val fromB = WatchPeerTracker.evaluateCommandAck(
            state = fromA.state,
            pendingSessionId = "s1",
            pendingCommandType = "COMPLETE",
            pendingRevision = 20L,
            targetNodeId = "watch-b",
            sourceNodeId = "watch-b",
            ackSessionId = "s1",
            ackRevision = 20L,
            ackStatus = "APPLIED",
            peerRevision = 20L,
            nowElapsedMs = 1_300L,
        )
        assertEquals(WatchAckDisposition.APPLIED, fromB.disposition)
        assertNull(WatchPeerTracker.activeNodeFor(fromB.state, "other-session"))
    }
}
