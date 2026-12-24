package dev.kyungmin.watchcoach.wear

import dev.kyungmin.watchcoach.core.WearSync
import java.util.concurrent.ConcurrentHashMap

/** A phone opts in on its heartbeat. Unknown and expired peers retain the original traffic. */
internal class RestTelemetry {
    private val capableUntil = ConcurrentHashMap<String, Long>()
    private val setCapableUntil = ConcurrentHashMap<String, Long>()
    private val lastRefresh = ConcurrentHashMap<String, Long>()

    fun onHeartbeat(nodeId: String, payload: String, nowMs: Long) {
        if (WearSync.supportsCompactRest(payload)) capableUntil[nodeId] = nowMs + 12_000L
        else {
            capableUntil.remove(nodeId)
            lastRefresh.remove(nodeId)
        }
        if (WearSync.supportsCompactSet(payload)) setCapableUntil[nodeId] = nowMs + 12_000L
        else setCapableUntil.remove(nodeId)
    }

    fun forget(nodeId: String) {
        capableUntil.remove(nodeId)
        setCapableUntil.remove(nodeId)
        lastRefresh.remove(nodeId)
    }

    fun paths(nodeId: String, nowMs: Long, immediate: Boolean): List<String> {
        if (nowMs >= (capableUntil[nodeId] ?: 0L)) return listOf(WearSync.PATH_LIVE, WearSync.PATH_STATE)
        val last = lastRefresh[nodeId]
        if (!immediate && last != null && nowMs - last < 5_000L) return emptyList()
        lastRefresh[nodeId] = nowMs
        return listOf(WearSync.PATH_LIVE)
    }

    fun setPaths(nodeId: String, nowMs: Long): List<String> {
        if (nowMs >= (setCapableUntil[nodeId] ?: 0L)) return listOf(WearSync.PATH_LIVE, WearSync.PATH_STATE)
        return listOf(WearSync.PATH_LIVE)
    }

    companion object {
        val peers = RestTelemetry()
        const val EMULATOR_PEER = ""
    }
}
