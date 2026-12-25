package dev.kyungmin.watchcoach.core

/**
 * Ownership strength of a watch node for the active workout session.
 * A secondary/idle watch sending passive ACKs or 0-rep live heartbeats must never
 * supersede a worn watch that has actively counted reps or sent workout controls.
 */
enum class WatchOwnershipRank(val level: Int) {
    PASSIVE(0),
    LIVE_WORKING(1),
    INTERACTIVE(2),
}

/** Per-watch-node command revision and response tracking for multi-watch arbitration. */
data class WatchPeerRecord(
    val nodeId: String,
    val sessionId: String = "",
    val lastAckedRevision: Long = 0L,
    val lastPeerRevision: Long = 0L,
    val lastAckStatus: String = "",
    val lastSeenElapsedMs: Long = 0L,
    val rank: WatchOwnershipRank = WatchOwnershipRank.PASSIVE,
)

/** Phone-side peer routing state across connected watches. */
data class WatchPeerState(
    val sessionId: String = "",
    val activeNodeId: String? = null,
    val activeRank: WatchOwnershipRank = WatchOwnershipRank.PASSIVE,
    val activeLastSeenElapsedMs: Long = 0L,
    val peers: Map<String, WatchPeerRecord> = emptyMap(),
)

/** Outcome of evaluating a watch command ACK against multi-watch peer state. */
enum class WatchAckDisposition {
    IGNORED,
    APPLIED,
    RETRY,
    RESYNC,
    BLOCKED,
    ALREADY_CLOSED,
}

data class WatchAckDecision(
    val disposition: WatchAckDisposition,
    val state: WatchPeerState,
    val peerRevision: Long? = null,
)

/**
 * Pure multi-watch peer routing and command-ACK revision arbitration.
 *
 * When two watches are connected to the same phone, each watch maintains its own
 * command revision timeline. Delayed or stale responses from a non-active watch must
 * be tracked per node without clearing, blocking, or resyncing the active watch's command.
 */
object WatchPeerTracker {
    const val OUT_OF_TOUCH_MS = 15_000L
    const val MAX_PEERS = 8

    /**
     * Records activity from [nodeId] for [sessionId] and returns (updatedState, acceptedAsActive).
     * When [nodeId] is null or blank (emulator / single-peer fallback), activity is always accepted.
     */
    fun observeActivity(
        state: WatchPeerState,
        sessionId: String,
        nodeId: String?,
        rank: WatchOwnershipRank,
        nowElapsedMs: Long,
    ): Pair<WatchPeerState, Boolean> {
        if (nodeId.isNullOrBlank()) return state to true
        if (sessionId.isBlank()) return state to (state.activeNodeId == null || state.activeNodeId == nodeId)

        val existing = state.peers[nodeId]
        val updatedPeer = if (existing != null && existing.sessionId == sessionId) {
            existing.copy(
                lastSeenElapsedMs = maxOf(existing.lastSeenElapsedMs, nowElapsedMs),
                rank = if (rank.level >= existing.rank.level) rank else existing.rank,
            )
        } else {
            WatchPeerRecord(
                nodeId = nodeId,
                sessionId = sessionId,
                lastSeenElapsedMs = nowElapsedMs,
                rank = rank,
            )
        }
        val nextPeers = prunePeers(state.peers + (nodeId to updatedPeer), preserve = setOfNotNull(nodeId, state.activeNodeId))

        // Starting a new session resets active ownership to the first peer speaking for it.
        if (state.sessionId != sessionId) {
            return WatchPeerState(
                sessionId = sessionId,
                activeNodeId = nodeId,
                activeRank = rank,
                activeLastSeenElapsedMs = nowElapsedMs,
                peers = nextPeers,
            ) to true
        }

        val currentActive = state.activeNodeId
        if (currentActive == null || currentActive == nodeId) {
            val nextRank = if (currentActive == nodeId && state.activeRank.level > rank.level) state.activeRank else rank
            return state.copy(
                activeNodeId = nodeId,
                activeRank = nextRank,
                activeLastSeenElapsedMs = maxOf(state.activeLastSeenElapsedMs, nowElapsedMs),
                peers = nextPeers,
            ) to true
        }

        // Another watch is already active for this session.
        // Only a strictly higher ownership rank, or an INTERACTIVE takeover after the active watch went silent,
        // can supersede the active watch. An idle/charging watch at PASSIVE or 0-rep LIVE_WORKING never steals it.
        val activeStale = nowElapsedMs - state.activeLastSeenElapsedMs !in 0..OUT_OF_TOUCH_MS
        val supersedes = rank.level > state.activeRank.level ||
            (activeStale && rank == WatchOwnershipRank.INTERACTIVE)
        return if (supersedes) {
            state.copy(
                activeNodeId = nodeId,
                activeRank = rank,
                activeLastSeenElapsedMs = nowElapsedMs,
                peers = nextPeers,
            ) to true
        } else {
            state.copy(peers = nextPeers) to false
        }
    }

    /** Whether live/state telemetry from [nodeId] for [sessionId] belongs to the active watch. */
    fun acceptsLive(state: WatchPeerState, sessionId: String, nodeId: String?): Boolean {
        if (nodeId.isNullOrBlank()) return true
        if (state.sessionId.isNotBlank() && state.sessionId != sessionId) {
            // Another session's passive chatter must not overwrite the active session's cache/UI.
            return state.activeNodeId == null || state.activeNodeId == nodeId
        }
        return state.activeNodeId == null || state.activeNodeId == nodeId
    }

    /** Active watch node for [sessionId], or null when none is bound for that session. */
    fun activeNodeFor(state: WatchPeerState, sessionId: String): String? =
        state.activeNodeId?.takeIf { state.sessionId == sessionId }

    /**
     * Whether a pending command for [sessionId] at [revision] should be delivered to [nodeId].
     * Skips non-target nodes for targeted commands and skips nodes that already confirmed this exact revision.
     */
    fun shouldDeliverTo(
        state: WatchPeerState,
        nodeId: String,
        sessionId: String,
        revision: Long,
        targetNodeId: String? = null,
    ): Boolean {
        if (!targetNodeId.isNullOrBlank() && nodeId != targetNodeId) return false
        val peer = state.peers[nodeId] ?: return true
        if (peer.sessionId == sessionId && peer.lastAckedRevision == revision &&
            peer.lastAckStatus in setOf("APPLIED", "DUPLICATE")) {
            return false
        }
        return true
    }

    /**
     * Evaluates a command ACK from [sourceNodeId] against the pending command and per-node history.
     * Preserves single-watch semantics when [sourceNodeId] is null or blank.
     */
    fun evaluateCommandAck(
        state: WatchPeerState,
        pendingSessionId: String,
        pendingCommandType: String,
        pendingRevision: Long,
        targetNodeId: String?,
        sourceNodeId: String?,
        ackSessionId: String,
        ackRevision: Long,
        ackStatus: String,
        peerRevision: Long?,
        nowElapsedMs: Long,
    ): WatchAckDecision {
        if (ackSessionId != pendingSessionId || ackRevision != pendingRevision) {
            return WatchAckDecision(WatchAckDisposition.IGNORED, state)
        }
        if (peerRevision != null && ackStatus in setOf("APPLIED", "DUPLICATE") && peerRevision != ackRevision) {
            return WatchAckDecision(WatchAckDisposition.IGNORED, state)
        }
        val rawDisposition = when (ackStatus) {
            "APPLIED", "DUPLICATE" -> WatchAckDisposition.APPLIED
            "WAITING_COMPLETION", "CAPTURE_RECOVERY_REQUIRED" -> WatchAckDisposition.RETRY
            "WRONG_SESSION" -> WatchAckDisposition.RESYNC
            "STALE" -> if (peerRevision != null && peerRevision >= ackRevision) WatchAckDisposition.RESYNC else WatchAckDisposition.BLOCKED
            "CLOSED_SESSION" -> if (pendingCommandType in setOf("STOP", "END", "COMPLETE")) WatchAckDisposition.ALREADY_CLOSED else WatchAckDisposition.BLOCKED
            "INVALID", "PATTERN_NOT_READY", "PATTERN_BINDING_CHANGED", "START_CONTEXT_CHANGED", "START_PROFILE_CHANGED", "TEMPO_SETTINGS_CHANGED" -> WatchAckDisposition.BLOCKED
            else -> return WatchAckDecision(WatchAckDisposition.IGNORED, state)
        }
        if (sourceNodeId.isNullOrBlank()) {
            return WatchAckDecision(rawDisposition, state, peerRevision)
        }

        val existing = state.peers[sourceNodeId]
        val samePeerSession = existing != null && existing.sessionId == pendingSessionId
        // Reject delayed/out-of-order ACKs from the same node.
        if (samePeerSession) {
            val peer = existing!!
            if (ackRevision < peer.lastAckedRevision) {
                return WatchAckDecision(WatchAckDisposition.IGNORED, state)
            }
            if (ackRevision == peer.lastAckedRevision && peer.lastAckStatus in setOf("APPLIED", "DUPLICATE")) {
                return WatchAckDecision(WatchAckDisposition.IGNORED, state)
            }
            if (peerRevision != null && peerRevision < peer.lastPeerRevision) {
                return WatchAckDecision(WatchAckDisposition.IGNORED, state)
            }
        }

        val applied = rawDisposition == WatchAckDisposition.APPLIED
        val nextPeer = WatchPeerRecord(
            nodeId = sourceNodeId,
            sessionId = pendingSessionId,
            lastAckedRevision = if (applied) maxOf(if (samePeerSession) existing!!.lastAckedRevision else 0L, ackRevision)
            else if (samePeerSession) existing!!.lastAckedRevision else 0L,
            lastPeerRevision = maxOf(
                if (samePeerSession) existing!!.lastPeerRevision else 0L,
                peerRevision ?: if (applied) ackRevision else 0L,
            ),
            lastAckStatus = ackStatus,
            lastSeenElapsedMs = maxOf(existing?.lastSeenElapsedMs ?: 0L, nowElapsedMs),
            rank = if (samePeerSession) existing!!.rank else WatchOwnershipRank.PASSIVE,
        )
        val nextPeers = prunePeers(state.peers + (sourceNodeId to nextPeer), preserve = setOfNotNull(sourceNodeId, state.activeNodeId))

        // Determine whether this node is authoritative for this pending command.
        val isAuthoritative = when {
            !targetNodeId.isNullOrBlank() -> sourceNodeId == targetNodeId
            state.sessionId == pendingSessionId && state.activeNodeId != null -> sourceNodeId == state.activeNodeId
            else -> true
        }
        if (!isAuthoritative) {
            return WatchAckDecision(WatchAckDisposition.IGNORED, state.copy(peers = nextPeers))
        }

        val nextState = when {
            !targetNodeId.isNullOrBlank() -> state.copy(peers = nextPeers)
            state.sessionId != pendingSessionId -> if (applied) {
                WatchPeerState(
                    sessionId = pendingSessionId,
                    activeNodeId = sourceNodeId,
                    activeRank = WatchOwnershipRank.PASSIVE,
                    activeLastSeenElapsedMs = nowElapsedMs,
                    peers = nextPeers,
                )
            } else {
                state.copy(peers = nextPeers)
            }
            state.activeNodeId == null -> if (applied) {
                state.copy(
                    activeNodeId = sourceNodeId,
                    activeRank = WatchOwnershipRank.PASSIVE,
                    activeLastSeenElapsedMs = nowElapsedMs,
                    peers = nextPeers,
                )
            } else {
                state.copy(peers = nextPeers)
            }
            else -> state.copy(
                activeLastSeenElapsedMs = maxOf(state.activeLastSeenElapsedMs, nowElapsedMs),
                peers = nextPeers,
            )
        }
        return WatchAckDecision(rawDisposition, nextState, peerRevision)
    }

    private fun prunePeers(peers: Map<String, WatchPeerRecord>, preserve: Set<String>): Map<String, WatchPeerRecord> {
        if (peers.size <= MAX_PEERS) return peers
        val sorted = peers.values.sortedByDescending { it.lastSeenElapsedMs }
        val kept = linkedMapOf<String, WatchPeerRecord>()
        preserve.forEach { id -> peers[id]?.let { kept[id] = it } }
        for (peer in sorted) {
            if (kept.size >= MAX_PEERS) break
            kept.putIfAbsent(peer.nodeId, peer)
        }
        return kept
    }
}
