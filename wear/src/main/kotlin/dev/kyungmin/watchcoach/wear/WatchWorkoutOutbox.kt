package dev.kyungmin.watchcoach.wear

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import dev.kyungmin.watchcoach.core.*
import org.json.JSONArray
import org.json.JSONObject

data class PendingWatchWorkoutControl(val command: WatchWorkoutControl, val ack: WatchWorkoutControlAck? = null,
    val createdElapsedMs: Long? = null, val boot: Int = 0)

class WatchWorkoutOutbox(private val context: Context) {
    private val prefs = context.getSharedPreferences("watch-workout-controls", Context.MODE_PRIVATE)
    fun receiveOffer(encoded: String): Boolean = synchronized(lock) {
        require(encoded.length <= 12_000)
        val envelope = WireCodec.decode(encoded)
        if (envelope.source == WireSource.PHONE && envelope.messageType == WireMessageType.HEARTBEAT &&
            envelope.sessionId == "workout-controls" && envelope.payload["kind"] == "WORKOUT_CONTROL_SUPPORT_V1")
            return@synchronized prefs.edit().putBoolean("controlSupported", true).commit()
        WatchWorkoutOffer.decode(encoded)
        prefs.edit().putString("offer", encoded).putBoolean("controlSupported", true).commit()
    }
    fun receivePhoneHello(fields: List<String>): Boolean = synchronized(lock) {
        require(fields.getOrNull(0) == "1" && fields.getOrNull(1) == "phone")
        prefs.edit().putBoolean("controlSupported", fields.getOrNull(3) == "WORKOUT_CONTROL_V1").commit()
    }
    fun supportsControls(): Boolean = synchronized(lock) { prefs.getBoolean("controlSupported", false) }
    fun offer(): WatchWorkoutOffer? = synchronized(lock) { prefs.getString("offer", null)?.let(WatchWorkoutOffer::decode) }
    fun enqueue(command: WatchWorkoutControl): Boolean = synchronized(lock) {
        val rows = read().toMutableList()
        rows.firstOrNull { it.command.commandId == command.commandId }?.let { return@synchronized it.command == command }
        val restActions = setOf(WatchWorkoutAction.REST_ADJUST, WatchWorkoutAction.REST_PAUSE, WatchWorkoutAction.REST_RESUME)
        val edits = restActions + WatchWorkoutAction.EDIT_SET
        if (command.action in restActions) {
            if (rows.any { it.command.sessionId == command.sessionId && it.command.action in restActions && it.command.seq >= command.seq }) return@synchronized false
            rows.removeAll { it.ack == null && it.command.sessionId == command.sessionId && it.command.action in restActions }
        }
        val pending = rows.filter { it.ack == null }.map { it.command.action }
        // A typed weight/rep edit waits for the phone without holding back finishing the set or adjusting its time.
        val blocked = if (command.action in edits) pending.any { it !in edits } else pending.any { it != WatchWorkoutAction.EDIT_SET }
        if (blocked) return@synchronized false
        if (rows.size >= 256) {
            val finished = rows.indexOfFirst { it.ack != null }
            if (finished < 0) return@synchronized false
            rows.removeAt(finished)
        }
        rows += PendingWatchWorkoutControl(command, createdElapsedMs = SystemClock.elapsedRealtime(), boot = boot())
        write(rows)
    }
    /** A weight/rep edit waiting for the phone does not count; other waiting requests do. */
    fun pendingBlocksCompletion(): Boolean = synchronized(lock) {
        read().any { it.ack == null && it.command.action != WatchWorkoutAction.EDIT_SET }
    }

    /** Requests the watch carries out itself while the phone is away, with how long ago each was made (null: before a restart). */
    fun unanswered(sessionId: String): List<Pair<WatchWorkoutControl, Long?>> = synchronized(lock) {
        read().filter { it.ack == null && it.command.sessionId == sessionId && it.command.action != WatchWorkoutAction.START_PREPARED }
            .map { row -> row.command to row.createdElapsedMs?.takeIf { row.boot == boot() }?.let { SystemClock.elapsedRealtime() - it } }
    }
    fun remove(commandIds: Set<String>): Boolean = synchronized(lock) {
        val rows = read()
        rows.none { it.command.commandId in commandIds } || write(rows.filter { it.command.commandId !in commandIds })
    }

    fun pending(): List<WatchWorkoutControl> = synchronized(lock) { read().filter { it.ack == null }.map { it.command } }
    /** What goes to the phone now: a weight edit also says how long ago it was typed, unless the watch has restarted since. */
    fun payload(command: WatchWorkoutControl): String = synchronized(lock) {
        val row = read().firstOrNull { it.command.commandId == command.commandId }
        val created = row?.createdElapsedMs
        val sent = command.restEndAtMs?.let { command.copy(restEndAtMs = PhoneClock(context).toPhone(it)) } ?: command
        // A weight and a timed finish both mean the moment of the tap, not of the delivery.
        val timed = command.action in setOf(WatchWorkoutAction.COMPLETE_MANUAL_SET, WatchWorkoutAction.COMPLETE_OTHER_SIDE)
        if (command.weightKg == null && !timed || created == null || row.boot != boot()) sent.encode()
        else WatchWorkoutControl.withAge(sent.encode(), SystemClock.elapsedRealtime() - created)
    }
    private fun boot() = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)
    fun latest(): PendingWatchWorkoutControl? = synchronized(lock) { read().lastOrNull() }
    /** Quick taps are separate messages; the number tells the phone which one came last when some are sent again. */
    fun nextEditSeq(sessionId: String): Long = synchronized(lock) {
        (read().filter { it.command.sessionId == sessionId && it.command.action == WatchWorkoutAction.EDIT_SET }.maxOfOrNull { it.command.seq } ?: 0L) + 1
    }
    /** The phone did not take the rest change [seq]. */
    fun restRefused(sessionId: String, seq: Long): Boolean = synchronized(lock) {
        seq > 0 && read().any { it.command.sessionId == sessionId && it.command.seq == seq && it.command.action != WatchWorkoutAction.EDIT_SET &&
            it.ack != null && it.ack.status !in setOf(WatchWorkoutControlStatus.APPLIED, WatchWorkoutControlStatus.DUPLICATE) }
    }
    fun acknowledge(ack: WatchWorkoutControlAck): Boolean = synchronized(lock) {
        val rows = read().toMutableList()
        val index = rows.indexOfFirst { it.command.commandId == ack.commandId && it.command.sessionId == ack.sessionId &&
            it.command.setId == ack.setId && it.command.attemptId == ack.attemptId }
        if (index < 0) return@synchronized false
        if (rows[index].ack != null) return@synchronized rows[index].ack == ack ||
            rows[index].ack!!.status in setOf(WatchWorkoutControlStatus.APPLIED, WatchWorkoutControlStatus.DUPLICATE) &&
                ack.status in setOf(WatchWorkoutControlStatus.APPLIED, WatchWorkoutControlStatus.DUPLICATE)
        val command = rows[index].command
        rows[index] = rows[index].copy(ack = ack)
        if (command.action == WatchWorkoutAction.START_PREPARED &&
            ack.status in setOf(WatchWorkoutControlStatus.APPLIED, WatchWorkoutControlStatus.DUPLICATE,
                WatchWorkoutControlStatus.NO_PLAN, WatchWorkoutControlStatus.STALE) && offer()?.sessionId == command.sessionId)
            return@synchronized write(rows, clearOffer = true)
        write(rows)
    }
    private fun read(): List<PendingWatchWorkoutControl> {
        val array = JSONArray(prefs.getString("entries", "[]")!!)
        return (0 until array.length()).map { index -> array.getJSONObject(index).let {
            PendingWatchWorkoutControl(WatchWorkoutControl.decode(it.getString("command")),
                it.optString("ack").takeIf { value -> value.isNotEmpty() }?.let(WatchWorkoutControlAck::decode),
                if (it.has("createdMs")) it.getLong("createdMs") else null, it.optInt("boot"))
        } }
    }
    private fun write(rows: List<PendingWatchWorkoutControl>, clearOffer: Boolean = false): Boolean {
        val edit = prefs.edit().putString("entries", JSONArray(rows.map { JSONObject().put("command", it.command.encode())
            .put("ack", it.ack?.encode().orEmpty()).put("createdMs", it.createdElapsedMs).put("boot", it.boot) }).toString())
        if (clearOffer) edit.remove("offer")
        return edit.commit()
    }
    companion object { private val lock = Any() }
}
