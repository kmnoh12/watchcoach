package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.os.SystemClock
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.SetIdentity
import dev.kyungmin.watchcoach.core.WatchAckDisposition
import dev.kyungmin.watchcoach.core.WatchOwnershipRank
import dev.kyungmin.watchcoach.core.WatchPeerRecord
import dev.kyungmin.watchcoach.core.WatchPeerState
import dev.kyungmin.watchcoach.core.WatchPeerTracker
import dev.kyungmin.watchcoach.core.WearSync
import dev.kyungmin.watchcoach.core.WeightUnit
import org.json.JSONObject

/** The latest desired command stays durable until the watch commits and acknowledges it. */
internal enum class CommandAckResult { IGNORED, APPLIED, RETRY, RESYNC, BLOCKED, ALREADY_CLOSED }

class PhoneCommandOutbox(private val context: Context) {
    private val prefs = context.getSharedPreferences("wear-command-outbox", Context.MODE_PRIVATE)

    fun enqueue(payload: String): String = enqueueForNode(payload, null)

    internal fun enqueueForNode(payload: String, targetNodeId: String?): String = synchronized(WorkoutRuntimeLock.monitor) { synchronized(lock) {
        val f = WearSync.parse(payload)
        if (f.getOrNull(1) == "QUERY") return@synchronized payload
        val rich = if (f.firstOrNull() == "1") {
            require(f.size >= 6)
            WearSync.parse(WearSync.richCommand(f[1], f[2], f[3], "", f[4].toInt(), f[5].toInt(), null, 0)).toMutableList()
        } else {
            require(f.size >= 10 && f[0] == "2")
            f.toMutableList()
        }
        // A rest change saved on the wrist is sent after it is stored; if the phone has already ended that rest and
        // queued the next set in between, the older rest must not take the outbox slot from the newer set. Only a REST
        // command is ever dropped: a set that never reached the watch would not be counted at all.
        val restRev = rich.getOrNull(22)?.toLongOrNull()
        if (rich[1] == "REST" && restRev != null) {
            val active = SessionStore(context).loadActive().getOrNull()?.takeIf { it.sessionId == rich[2] }
            if (active != null && restRev < active.restRev && active.restEndAtMs <= 0L && active.pausedRestRemainingMs <= 0L)
                return@synchronized prefs.getString("pending", null) ?: payload
        }
        val revision = Math.addExact(prefs.getLong("revision", 0), 1L)
        if (rich.size == 10) rich.add(revision.toString()) else rich[10] = revision.toString()
        val stamped = WorkoutLiveCount(context).decorateCommand(withWorkoutDisplay(rich))
        val edit = prefs.edit().putLong("revision", revision).putString("pending", stamped).remove("ackStatus").remove("deliveryBlocked")
        if (targetNodeId.isNullOrBlank()) edit.remove(KEY_TARGET_NODE) else edit.putString(KEY_TARGET_NODE, targetNodeId)
        check(edit.commit()) { "Failed to persist watch command" }
        stamped
    } }

    private fun withWorkoutDisplay(fields: List<String>): String {
        val payload = fields.joinToString("|")
        if (fields[1] !in setOf("START", "SET", "REST", "SYNC")) return payload
        val sessionId = fields[2]
        val poundExercises = WorkoutUnitStore(context).watchPoundExercises(sessionId)
        val resting = fields[1] == "REST" || fields.getOrNull(11) == "RESTING" ||
            (fields.getOrNull(12)?.toLongOrNull() ?: 0L) > 0L
        val previous = if (resting) {
            SessionStore(context).loadActive().getOrNull()?.takeIf { it.sessionId == sessionId }?.let { snapshot ->
                snapshot.plannedSets.firstOrNull {
                    SetIdentity.completionKey(sessionId, it) == snapshot.lastCompletedSetKey
                }
            }
        } else null
        fun unit(exerciseId: String?) = if (exerciseId in poundExercises) WeightUnit.LB else WeightUnit.KG
        val targetUnit = unit(fields[3])
        val withUnits = WearSync.withWeightUnits(payload, targetUnit, unit(previous?.exerciseId))
        val weighted = if (targetUnit == WeightUnit.LB && CardioMachine.fromId(fields[3])?.treadmill == true)
            WearSync.withTreadmillMiles(withUnits) else withUnits
        // What is saved for the finished set, however it was counted: the wrist edits it from these.
        val completed = previous?.takeIf { it.completed } ?: return weighted
        val identified = WearSync.withLastSetIdentity(weighted, completed.setId, completed.attemptId)
        val reps = completed.performedReps ?: return identified
        return WearSync.withLastSetWeight(WearSync.withLastSetReps(identified, reps), completed.weightKg)
    }

    fun pending(): String? = synchronized(lock) { prefs.getString("pending", null) }

    fun directionStoredOnWatch(profile: dev.kyungmin.watchcoach.core.StartDirectionRuntimeProfile): Boolean = synchronized(lock) {
        prefs.getString("directionStoredHash", null) == dev.kyungmin.watchcoach.core.StartDirectionRuntimeCodec.hash(
            dev.kyungmin.watchcoach.core.StartDirectionRuntimeCodec.encode(profile))
    }

    fun pendingForDelivery(): String? = synchronized(lock) {
        if (prefs.getBoolean("deliveryBlocked", false)) null else prefs.getString("pending", null)
    }

    internal fun observePeer(
        sessionId: String,
        nodeId: String?,
        rank: WatchOwnershipRank,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ): Boolean = synchronized(lock) {
        if (nodeId.isNullOrBlank()) return@synchronized true
        val current = readPeerState()
        val (updated, accepted) = WatchPeerTracker.observeActivity(current, sessionId, nodeId, rank, nowElapsedMs)
        if (updated != current) {
            prefs.edit().putString(KEY_PEER_STATE, encodePeerState(updated)).apply()
        }
        accepted
    }

    internal fun activeNodeId(sessionId: String): String? = synchronized(lock) {
        WatchPeerTracker.activeNodeFor(readPeerState(), sessionId)
    }

    internal fun peerState(): WatchPeerState = synchronized(lock) { readPeerState() }

    internal fun shouldDeliverTo(nodeId: String, payload: String): Boolean = synchronized(lock) {
        val fields = WearSync.parse(payload)
        if (fields.firstOrNull() != "2" || fields.size < 11) return@synchronized true
        val sessionId = fields[2]
        val revision = fields[10].toLongOrNull() ?: return@synchronized true
        val pending = prefs.getString("pending", null)
        val targetNode = if (pending == payload) prefs.getString(KEY_TARGET_NODE, null) else null
        WatchPeerTracker.shouldDeliverTo(readPeerState(), nodeId, sessionId, revision, targetNode)
    }

    fun acknowledge(payload: String): Boolean = receiveAck(payload, null) in setOf(CommandAckResult.APPLIED, CommandAckResult.ALREADY_CLOSED)

    internal fun receiveAck(payload: String): CommandAckResult = receiveAck(payload, null)

    internal fun receiveAck(
        payload: String,
        sourceNodeId: String?,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ): CommandAckResult = synchronized(lock) {
        val ack = WearSync.parse(payload)
        val pending = prefs.getString("pending", null)?.let(WearSync::parse) ?: return@synchronized CommandAckResult.IGNORED
        if (ack.size !in 4..7 || ack[0] != "1" || ack[1] != pending[2] || ack[2] != pending.getOrNull(10)) return@synchronized CommandAckResult.IGNORED
        val direction = pending.getOrNull(20).orEmpty()
        if (ack[3] in setOf("APPLIED", "DUPLICATE") && direction.isNotEmpty() &&
            ack.getOrNull(5) != dev.kyungmin.watchcoach.core.StartDirectionRuntimeCodec.hash(direction)) return@synchronized CommandAckResult.IGNORED
        val tempo = pending.getOrNull(21).orEmpty()
        if (ack[3] in setOf("APPLIED", "DUPLICATE") && tempo.isNotEmpty() &&
            ack.getOrNull(6) != dev.kyungmin.watchcoach.core.WorkoutTempoSettingsCodec.hash(tempo)) return@synchronized CommandAckResult.IGNORED
        val peerRevision = if (ack.size >= 5) ack[4].toLongOrNull()?.takeIf { it in 0 until Long.MAX_VALUE }
            ?: return@synchronized CommandAckResult.IGNORED else null
        val pendingRevision = pending.getOrNull(10)?.toLongOrNull() ?: return@synchronized CommandAckResult.IGNORED
        val ackRevision = ack[2].toLongOrNull() ?: return@synchronized CommandAckResult.IGNORED
        val currentPeers = readPeerState()
        val decision = WatchPeerTracker.evaluateCommandAck(
            state = currentPeers,
            pendingSessionId = pending[2],
            pendingCommandType = pending[1],
            pendingRevision = pendingRevision,
            targetNodeId = prefs.getString(KEY_TARGET_NODE, null),
            sourceNodeId = sourceNodeId,
            ackSessionId = ack[1],
            ackRevision = ackRevision,
            ackStatus = ack[3],
            peerRevision = peerRevision,
            nowElapsedMs = nowElapsedMs,
        )
        val result = when (decision.disposition) {
            WatchAckDisposition.IGNORED -> CommandAckResult.IGNORED
            WatchAckDisposition.APPLIED -> CommandAckResult.APPLIED
            WatchAckDisposition.RETRY -> CommandAckResult.RETRY
            WatchAckDisposition.RESYNC -> CommandAckResult.RESYNC
            WatchAckDisposition.BLOCKED -> CommandAckResult.BLOCKED
            WatchAckDisposition.ALREADY_CLOSED -> CommandAckResult.ALREADY_CLOSED
        }
        if (result == CommandAckResult.IGNORED) {
            if (decision.state != currentPeers) {
                check(prefs.edit().putString(KEY_PEER_STATE, encodePeerState(decision.state)).commit()) {
                    "Failed to persist secondary watch acknowledgement state"
                }
            }
            return@synchronized CommandAckResult.IGNORED
        }
        val edit = prefs.edit().putString("ackStatus", ack[3])
        if (decision.state != currentPeers) {
            edit.putString(KEY_PEER_STATE, encodePeerState(decision.state))
        }
        if (result == CommandAckResult.APPLIED && direction.isNotEmpty()) {
            edit.putString("directionStoredHash", ack[5]).putString("directionStoredSession", pending[2])
                .putLong("directionStoredAtMs", System.currentTimeMillis())
        }
        when (result) {
            CommandAckResult.APPLIED, CommandAckResult.ALREADY_CLOSED -> edit.remove("pending").remove("deliveryBlocked").remove(KEY_TARGET_NODE)
            CommandAckResult.RESYNC, CommandAckResult.BLOCKED -> edit.putBoolean("deliveryBlocked", true)
            CommandAckResult.RETRY -> edit.putBoolean("deliveryBlocked", false)
            else -> Unit
        }
        if (result == CommandAckResult.RESYNC && peerRevision != null) {
            edit.putLong("revision", maxOf(prefs.getLong("revision", 0L), peerRevision))
        }
        check(edit.commit()) { "Failed to persist command acknowledgement disposition" }
        result
    }

    private fun readPeerState(): WatchPeerState {
        val raw = prefs.getString(KEY_PEER_STATE, null) ?: return WatchPeerState()
        return runCatching {
            val root = JSONObject(raw)
            val peersJson = root.optJSONObject("peers") ?: JSONObject()
            val peers = linkedMapOf<String, WatchPeerRecord>()
            peersJson.keys().forEach { id ->
                val row = peersJson.optJSONObject(id) ?: return@forEach
                peers[id] = WatchPeerRecord(
                    nodeId = id,
                    sessionId = row.optString("sessionId"),
                    lastAckedRevision = row.optLong("lastAckedRevision", 0L),
                    lastPeerRevision = row.optLong("lastPeerRevision", 0L),
                    lastAckStatus = row.optString("lastAckStatus"),
                    lastSeenElapsedMs = row.optLong("lastSeenElapsedMs", 0L),
                    rank = runCatching { WatchOwnershipRank.valueOf(row.optString("rank", "PASSIVE")) }
                        .getOrDefault(WatchOwnershipRank.PASSIVE),
                )
            }
            WatchPeerState(
                sessionId = root.optString("sessionId"),
                activeNodeId = root.optString("activeNodeId").takeIf { it.isNotBlank() },
                activeRank = runCatching { WatchOwnershipRank.valueOf(root.optString("activeRank", "PASSIVE")) }
                    .getOrDefault(WatchOwnershipRank.PASSIVE),
                activeLastSeenElapsedMs = root.optLong("activeLastSeenElapsedMs", 0L),
                peers = peers,
            )
        }.getOrDefault(WatchPeerState())
    }

    private fun encodePeerState(state: WatchPeerState): String {
        val peersJson = JSONObject()
        state.peers.forEach { (id, peer) ->
            peersJson.put(id, JSONObject()
                .put("sessionId", peer.sessionId)
                .put("lastAckedRevision", peer.lastAckedRevision)
                .put("lastPeerRevision", peer.lastPeerRevision)
                .put("lastAckStatus", peer.lastAckStatus)
                .put("lastSeenElapsedMs", peer.lastSeenElapsedMs)
                .put("rank", peer.rank.name))
        }
        return JSONObject()
            .put("sessionId", state.sessionId)
            .put("activeNodeId", state.activeNodeId.orEmpty())
            .put("activeRank", state.activeRank.name)
            .put("activeLastSeenElapsedMs", state.activeLastSeenElapsedMs)
            .put("peers", peersJson)
            .toString()
    }

    companion object {
        private val lock = Any()
        private const val KEY_PEER_STATE = "peerState"
        private const val KEY_TARGET_NODE = "targetNode"
    }
}
