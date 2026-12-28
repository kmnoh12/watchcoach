package dev.kyungmin.watchcoach.wear

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.google.android.gms.wearable.Wearable
import dev.kyungmin.watchcoach.core.*
import org.json.JSONObject
import java.util.UUID
import kotlin.math.roundToInt

internal data class CardioSession(
    val settings: CardioSettings,
    val weightKg: Double,
    val startedMs: Long,
    val runningSince: Long?,
    val id: String = UUID.randomUUID().toString(),
    val elapsedMs: Long = 0,
    val steps: Int? = null,
    val pulseSum: Long = 0,
    val pulseCount: Int = 0,
    val editing: Boolean = false,
    val boot: Int = 0,
    val revision: Long = 0,
    val watchSequence: Long = 0,
) {
    fun elapsed(now: Long) = elapsedMs + (runningSince?.let { (now - it).coerceAtLeast(0) } ?: 0)
    val average get() = if (pulseCount == 0) null else (pulseSum.toDouble() / pulseCount).roundToInt()
    fun record(now: Long) = CardioRecord(id, startedMs, elapsed(now), settings, steps,
        settings.calories(elapsed(now), weightKg, steps, average), average)

    fun pause(now: Long) = copy(elapsedMs = elapsed(now), runningSince = null)
    fun resume(now: Long) = if (editing || runningSince != null) this else copy(runningSince = now)
    fun finish(now: Long) = pause(now).copy(editing = true)
    fun apply(command: CardioCommand, now: Long): CardioSession {
        if (editing || command.id != id || command.revision <= revision) return this
        val next = when (command.phase) {
            CardioPhase.RUNNING -> resume(now)
            CardioPhase.PAUSED -> pause(now)
            CardioPhase.FINISHED -> finish(now)
        }
        return next.copy(revision = command.revision, watchSequence = 0)
    }

    fun sample(step: Boolean, bpm: Int?) = if (runningSince == null) this else copy(
        steps = if (step) (steps ?: 0) + 1 else steps,
        pulseSum = pulseSum + (bpm ?: 0),
        pulseCount = pulseCount + if (bpm == null) 0 else 1,
    )

    fun encode() = JSONObject().put("record", record(runningSince ?: 0).encode())
        .put("since", runningSince ?: -1).put("kg", weightKg).put("sum", pulseSum)
        .put("count", pulseCount).put("editing", editing).put("boot", boot)
        .put("revision", revision).put("sequence", watchSequence).toString()

    companion object {
        fun decode(raw: String): CardioSession {
            val json = JSONObject(raw)
            val row = CardioRecord.decode(json.getString("record"))
            return CardioSession(row.settings, json.getDouble("kg"), row.startedMs,
                json.getLong("since").takeIf { it >= 0 }, row.id, row.elapsedMs, row.steps,
                json.getLong("sum"), json.getInt("count"), json.getBoolean("editing"), json.getInt("boot"),
                json.optLong("revision"), json.optLong("sequence"))
        }
    }
}

internal class CardioStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("cardio", Context.MODE_PRIVATE)
    private fun boot() = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    fun current(): CardioSession? = prefs.getString("active", null)?.let {
        val session = CardioSession.decode(it)
        if (session.boot == boot() && (session.runningSince ?: 0) <= SystemClock.elapsedRealtime()) session
        else session.copy(runningSince = null, boot = boot())
    }

    fun start(command: CardioCommand): Boolean = synchronized(lock) {
        if (current() != null || prefs.contains("closed:" + command.id)) return@synchronized false
        if (command.phase == CardioPhase.FINISHED) {
            prefs.edit().putBoolean("closed:" + command.id, true).commit()
            return@synchronized false
        }
        val weight = WatchHomeStore(context).overview()?.optDouble("weightKg")?.takeIf { it in 1.0..300.0 } ?: 70.0
        val running = SystemClock.elapsedRealtime().takeIf { command.phase == CardioPhase.RUNNING }
        val session = CardioSession(command.settings, weight, command.startedMs, running, command.id,
            elapsedMs = command.elapsedMs, boot = boot(), revision = command.revision)
        prefs.edit().putString("active", session.encode()).commit()
    }

    fun closed(id: String) = prefs.contains("closed:$id")

    fun sendState(session: CardioSession) {
        val phase = when {
            session.editing -> CardioPhase.FINISHED
            session.runningSince == null -> CardioPhase.PAUSED
            else -> CardioPhase.RUNNING
        }
        val state = CardioCommand(session.id, session.startedMs, session.settings, phase,
            session.elapsed(SystemClock.elapsedRealtime()), session.revision, session.watchSequence)
        sendState(state)
    }

    fun sendState(state: CardioCommand) {
        Wearable.getNodeClient(context).connectedNodes.addOnSuccessListener { nodes ->
            nodes.forEach { node ->
                Wearable.getMessageClient(context).sendMessage(node.id, CardioCommand.STATE, state.encode().toByteArray())
            }
        }
    }

    fun persist(session: CardioSession): Boolean = synchronized(lock) {
        val old = current() ?: return@synchronized false
        if (old.id != session.id || old.editing && !session.editing) return@synchronized false
        prefs.edit().putString("active", session.encode()).commit()
    }

    // One transaction: the editor can disappear only when the final row is queued.
    fun save(settings: CardioSettings): Boolean = synchronized(lock) {
        val session = current()?.takeIf { it.editing && it.settings.machine == settings.machine } ?: return@synchronized false
        val row = session.copy(settings = settings).record(0)
        prefs.edit().remove("active").putBoolean("closed:" + row.id, true)
            .putString("queue:" + row.id, row.encode()).commit()
    }

    fun queue(measurement: CardioMeasurement) = synchronized(lock) {
        val id = measurement.attemptId
        if (!closed(id)) check(prefs.edit().putString("measurement:$id", measurement.encode())
            .putBoolean("closed:$id", true).commit())
        retry()
    }

    fun acknowledgeMeasurement(id: String) = synchronized(lock) {
        prefs.edit().remove("measurement:$id").commit()
    }

    fun pending() = prefs.all.filterKeys { it.startsWith("queue:") }.values.map { CardioRecord.decode(it as String) }
    fun acknowledge(id: String) = synchronized(lock) { prefs.edit().remove("queue:" + id).commit() }

    fun retry() {
        CardioTrace.send(context, ::closed)
        val rows = pending()
        val measurements = prefs.all.filterKeys { it.startsWith("measurement:") }.values.map { it as String }
        if (rows.isEmpty() && measurements.isEmpty()) return
        if (android.os.SystemClock.elapsedRealtime() - lastAttempt < 10_000 && lastAttempt > 0) return
        lastAttempt = android.os.SystemClock.elapsedRealtime()
        Wearable.getNodeClient(context).connectedNodes.addOnSuccessListener { nodes ->
            nodes.forEach { node ->
                measurements.forEach { message ->
                    Wearable.getMessageClient(context).sendMessage(node.id, CardioMeasurement.PATH, message.toByteArray())
                }
                rows.forEach { row ->
                    Wearable.getMessageClient(context).sendMessage(node.id, CardioRecord.PATH, row.encode().toByteArray())
                }
            }
        }
    }

    companion object {
        private val lock = Any()
        @Volatile private var lastAttempt = 0L
    }
}
