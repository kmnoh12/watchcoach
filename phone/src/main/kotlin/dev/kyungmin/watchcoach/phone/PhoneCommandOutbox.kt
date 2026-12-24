package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.SetIdentity
import dev.kyungmin.watchcoach.core.WearSync
import dev.kyungmin.watchcoach.core.WeightUnit

/** The latest desired command stays durable until the watch commits and acknowledges it. */
internal enum class CommandAckResult { IGNORED, APPLIED, RETRY, RESYNC, BLOCKED, ALREADY_CLOSED }

class PhoneCommandOutbox(private val context: Context) {
    private val prefs = context.getSharedPreferences("wear-command-outbox", Context.MODE_PRIVATE)

    fun enqueue(payload: String): String = synchronized(WorkoutRuntimeLock.monitor) { synchronized(lock) {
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
        // queued the next set in between, the older rest number must not take the outbox slot from the newer set.
        val restRev = rich.getOrNull(22)?.toLongOrNull()
        if (restRev != null) {
            val active = SessionStore(context).loadActive().getOrNull()?.takeIf { it.sessionId == rich.getOrNull(2) }
            val sameRest = active?.phase == dev.kyungmin.watchcoach.core.WorkoutPhase.RESTING &&
                rich.getOrNull(9)?.toLongOrNull() == active.restEndAtMs
            if (active != null && restRev < active.restRev && !sameRest)
                return@synchronized prefs.getString("pending", null) ?: payload
        }
        val revision = Math.addExact(prefs.getLong("revision", 0), 1L)
        if (rich.size == 10) rich.add(revision.toString()) else rich[10] = revision.toString()
        val stamped = WorkoutLiveCount(context).decorateCommand(withWorkoutDisplay(rich))
        check(prefs.edit().putLong("revision", revision).putString("pending", stamped).remove("ackStatus").remove("deliveryBlocked").commit()) { "Failed to persist watch command" }
        stamped
    } }

    private fun withWorkoutDisplay(fields: List<String>): String {
        val payload = fields.joinToString("|")
        if (fields[1] !in setOf("START", "SET", "REST", "SYNC")) return payload
        val sessionId = fields[2]
        val poundExercises = WorkoutUnitStore(context).poundExercises(sessionId)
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
        val weighted = if (poundExercises.isEmpty()) payload else WearSync.withWeightUnits(payload, unit(fields[3]), unit(previous?.exerciseId))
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

    fun acknowledge(payload: String): Boolean = receiveAck(payload) in setOf(CommandAckResult.APPLIED, CommandAckResult.ALREADY_CLOSED)

    internal fun receiveAck(payload: String): CommandAckResult = synchronized(lock) {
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
        if (peerRevision != null && ack[3] in setOf("APPLIED", "DUPLICATE") && peerRevision != ack[2].toLong()) return@synchronized CommandAckResult.IGNORED
        val result = when (ack[3]) {
            "APPLIED", "DUPLICATE" -> CommandAckResult.APPLIED
            "WAITING_COMPLETION", "CAPTURE_RECOVERY_REQUIRED" -> CommandAckResult.RETRY
            "WRONG_SESSION" -> CommandAckResult.RESYNC
            "STALE" -> if (peerRevision != null && peerRevision >= ack[2].toLong()) CommandAckResult.RESYNC else CommandAckResult.BLOCKED
            "CLOSED_SESSION" -> if (pending[1] in setOf("STOP", "END", "COMPLETE")) CommandAckResult.ALREADY_CLOSED else CommandAckResult.BLOCKED
            "INVALID", "PATTERN_NOT_READY", "PATTERN_BINDING_CHANGED", "START_CONTEXT_CHANGED", "START_PROFILE_CHANGED", "TEMPO_SETTINGS_CHANGED" -> CommandAckResult.BLOCKED
            else -> return@synchronized CommandAckResult.IGNORED
        }
        val edit = prefs.edit().putString("ackStatus", ack[3])
        if (result == CommandAckResult.APPLIED && direction.isNotEmpty()) {
            edit.putString("directionStoredHash", ack[5]).putString("directionStoredSession", pending[2])
                .putLong("directionStoredAtMs", System.currentTimeMillis())
        }
        when (result) {
            CommandAckResult.APPLIED, CommandAckResult.ALREADY_CLOSED -> edit.remove("pending").remove("deliveryBlocked")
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

    companion object { private val lock = Any() }
}
