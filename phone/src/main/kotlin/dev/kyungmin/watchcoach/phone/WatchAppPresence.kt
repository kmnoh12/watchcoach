package dev.kyungmin.watchcoach.phone

internal sealed interface WatchAppStatus {
    data object Connected : WatchAppStatus
    data object Disconnected : WatchAppStatus
    data class Missing(val nodeId: String) : WatchAppStatus
}

internal class WatchAppPresence(private val capabilityRequired: Boolean) {
    private val repliesAt = mutableMapOf<String, Long>()
    private var lastConnectedAt: Long? = null
    private var missingCandidate: String? = null

    fun recordReply(nodeId: String, now: Long) {
        repliesAt[nodeId] = now
        lastConnectedAt = now
        missingCandidate = null
    }

    fun needsProbe(nodeId: String, now: Long): Boolean =
        repliesAt[nodeId]?.let { now - it >= REPLY_GRACE_MS / 2 } ?: true

    // Nodes are ordered with nearby watches first. A null capability scan means the API failed.
    fun status(nodes: List<String>, installed: Set<String>?, now: Long, hasUsedWatch: Boolean): WatchAppStatus? {
        repliesAt.entries.removeAll { now - it.value >= REPLY_GRACE_MS }
        if (nodes.any { it in installed.orEmpty() || it in repliesAt }) {
            lastConnectedAt = now
            missingCandidate = null
            return WatchAppStatus.Connected
        }
        val lastConnection = lastConnectedAt
        if (lastConnection != null && now - lastConnection < SNAPSHOT_GRACE_MS) return WatchAppStatus.Connected

        // The first Play test build ships the capability on every watch. The released development
        // build predates it, so silence and a missing capability cannot prove absence there.
        val candidate = nodes.firstOrNull()?.takeIf { capabilityRequired && installed != null }
        val previousCandidate = missingCandidate
        missingCandidate = candidate
        return when {
            candidate != null && candidate == previousCandidate -> WatchAppStatus.Missing(candidate)
            nodes.isEmpty() && (hasUsedWatch || lastConnection != null) -> WatchAppStatus.Disconnected
            else -> null
        }
    }

    private companion object {
        const val REPLY_GRACE_MS = 60_000L
        const val SNAPSHOT_GRACE_MS = 12_000L
    }
}
