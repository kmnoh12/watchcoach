package dev.kyungmin.watchcoach.wear

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.google.android.gms.wearable.Wearable
import dev.kyungmin.watchcoach.core.*
import org.json.JSONObject
import kotlin.math.roundToInt

/** What the watch measured for one cardio attempt: running time, steps and heart rate. */
internal data class CardioSession(
    val settings: CardioSettings,
    val weightKg: Double,
    val startedMs: Long,
    val runningSince: Long?,
    val id: String,
    val elapsedMs: Long = 0,
    val steps: Int? = null,
    val pulseSum: Long = 0,
    val pulseCount: Int = 0,
    val climbedM: Double? = null,
    val descendedM: Double? = null,
    /** The way each step went, for the phone's 3D; null without a barometer. */
    val stairs: LiveStairs? = null,
    /** Time the watch actually had sensors running for this attempt (<= elapsedMs when connected late). */
    val measuredMs: Long = elapsedMs,
    val pace: CardioPace? = null,
    val paceValue: Int = settings.paceValue,
    val paceCadence: Int? = null,
    val paceSince: Long? = runningSince,
) {
    fun elapsed(now: Long) = elapsedMs + (runningSince?.let { (now - it).coerceAtLeast(0) } ?: 0)
    fun measured(now: Long) = measuredMs + (runningSince?.let { (now - it).coerceAtLeast(0) } ?: 0)
    val average get() = if (pulseCount == 0) null else (pulseSum.toDouble() / pulseCount).roundToInt()
    fun record(now: Long): CardioRecord {
        val height = climbedM?.let { ClimbMeter.checked(it, descendedM ?: 0.0, steps) }
        val total = elapsed(now)
        val paceAtEnd = accruePace(now).pace?.takeIf { it.coveredMs > 0 }
        return CardioRecord(id, startedMs, total, settings, steps,
            paceAtEnd?.calories(total, settings, weightKg, average)
                ?: settings.calories(total, weightKg, steps, average, height?.first, height?.second, measuredMs = measured(now)), average,
            height?.first?.roundToInt(), height?.second?.roundToInt(), paceAtEnd)
    }

    fun accruePace(now: Long): CardioSession {
        val since = paceSince ?: return this
        return copy(pace = pace?.add((now - since).coerceAtLeast(0L), settings, paceValue, paceCadence), paceSince = maxOf(now, since))
    }

    fun pause(now: Long) = accruePace(now).copy(elapsedMs = elapsed(now), measuredMs = measured(now), runningSince = null, paceSince = null)

    fun sample(step: Boolean, bpm: Int?) = if (runningSince == null) this else copy(
        steps = if (step) (steps ?: 0) + 1 else steps,
        pulseSum = pulseSum + (bpm ?: 0),
        pulseCount = pulseCount + if (bpm == null) 0 else 1,
    )

    fun climb(meters: Double) = if (runningSince == null) this else copy(
        climbedM = (climbedM ?: 0.0) + meters.coerceAtLeast(0.0), descendedM = (descendedM ?: 0.0) + (-meters).coerceAtLeast(0.0))

    fun encode() = JSONObject().put("record", record(runningSince ?: 0).encode())
        .put("since", runningSince ?: -1).put("kg", weightKg).put("sum", pulseSum)
        .put("count", pulseCount).putOpt("up", climbedM).putOpt("down", descendedM)
        .put("measured", measuredMs).putOpt("stairs", stairs?.encode())
        .putOpt("paceState", pace?.encode()).put("paceValue", paceValue).putOpt("paceCadence", paceCadence)
        .putOpt("paceSince", paceSince).toString()

    companion object {
        fun decode(raw: String): CardioSession {
            val json = JSONObject(raw)
            val row = CardioRecord.decode(json.getString("record"))
            return CardioSession(row.settings, json.getDouble("kg"), row.startedMs,
                json.getLong("since").takeIf { it >= 0 }, row.id, row.elapsedMs, row.steps,
                json.getLong("sum"), json.getInt("count"), 
                json.optDouble("up").takeIf { it.isFinite() }, json.optDouble("down").takeIf { it.isFinite() },
                json.optString("stairs").let(LiveStairs::decode),
                json.optLong("measured", row.elapsedMs),
                json.optString("paceState").takeIf { it.isNotEmpty() }?.let(CardioPace::decode),
                json.optInt("paceValue", row.settings.paceValue),
                json.optInt("paceCadence").takeIf { it > 0 },
                json.optLong("paceSince", -1).takeIf { it >= 0 })
        }
    }
}

/** Measurements the phone has not confirmed yet, and the results an older app version left behind. */
internal class CardioStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("cardio", Context.MODE_PRIVATE)

    fun closed(id: String) = prefs.contains("closed:$id")

    fun suspend(sessionId: String, setId: String, session: CardioSession) {
        check(prefs.edit().putString("suspended:$sessionId:$setId:${session.id}", session.encode()).commit())
    }

    fun suspended(sessionId: String, setId: String, attemptId: String): CardioSession? =
        prefs.getString("suspended:$sessionId:$setId:$attemptId", null)?.let(CardioSession::decode)

    fun finishSuspensions(sessionId: String, doneAttempts: Set<String>, terminal: Boolean) {
        if (!terminal && doneAttempts.isEmpty()) return
        val prefix = "suspended:$sessionId:"
        val finished = prefs.all.filterKeys { it.startsWith(prefix) && (terminal || it.substringAfterLast(':') in doneAttempts) }
        if (finished.isEmpty()) return
        val edit = prefs.edit()
        for ((key, value) in finished) {
            val (setId, attemptId) = key.removePrefix(prefix).split(':', limit = 2)
            if (attemptId in doneAttempts) queue(sessionId, setId, CardioSession.decode(value as String))
            edit.remove(key)
        }
        check(edit.commit())
    }

    fun queue(sessionId: String, setId: String, paused: CardioSession) {
        val record = paused.record(0)
        queue(CardioMeasurement(sessionId, setId, paused.id, record, measuredMs = paused.measuredMs.coerceIn(0, record.elapsedMs)))
    }

    fun queue(measurement: CardioMeasurement) = synchronized(lock) {
        val id = measurement.attemptId
        if (!closed(id)) check(prefs.edit().putString("measurement:$id", measurement.encode())
            .putBoolean("closed:$id", true).commit())
        retry()
    }

    fun acknowledgeMeasurement(id: String) = synchronized(lock) { prefs.edit().remove("measurement:$id").commit() }

    /** Tracks whether the paired phone announced v2 cardio measured-time support in its heartbeat. */
    fun onPhoneHeartbeat(payload: String) = synchronized(lock) {
        val fields = WearSync.parse(payload)
        if (fields.getOrNull(0) != "1" || fields.getOrNull(1) != "phone") return@synchronized
        val measured = WearSync.supportsCardioMeasured(payload)
        val pace = WearSync.supportsCardioPace(payload)
        if (prefs.getBoolean(KEY_PHONE_MEASURED, false) != measured || supportsPace() != pace) {
            prefs.edit().putBoolean(KEY_PHONE_MEASURED, measured).putBoolean(KEY_PHONE_PACE, pace).apply()
        }
    }

    fun supportsPace() = prefs.getBoolean(KEY_PHONE_PACE, false)

    internal fun outgoingPayload(stored: String): String {
        val measured = prefs.getBoolean(KEY_PHONE_MEASURED, false)
        val pace = supportsPace()
        if (measured && pace) return stored
        return runCatching {
            val result = CardioMeasurement.decode(stored)
            if (measured) result.encode(includePace = pace) else result.encodeV1(includePace = pace)
        }.getOrDefault(stored)
    }

    /** "queue:" rows and "active" were written by the separate cardio screen of older versions; nothing adds new ones. */
    fun oldResults() = prefs.all.filterKeys { it.startsWith("queue:") }.values.map { CardioRecord.decode(it as String) }
    fun acknowledgeOld(id: String) = synchronized(lock) { prefs.edit().remove("queue:$id").commit() }

    /** The cardio that was still open there becomes a result with the time so far, in one write. */
    private fun finishOldActive() = synchronized(lock) {
        val raw = prefs.getString("active", null) ?: return@synchronized
        val session = CardioSession.decode(raw)
        val now = SystemClock.elapsedRealtime()
        val sameBoot = JSONObject(raw).optInt("boot") == Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0) &&
            (session.runningSince ?: 0) <= now
        val row = (if (sameBoot) session else session.copy(runningSince = null)).record(now)
        prefs.edit().remove("active").putBoolean("closed:${row.id}", true).putString("queue:${row.id}", row.encode()).commit()
    }

    fun retry() {
        runCatching { finishOldActive() }
            .onFailure { android.util.Log.w("WatchCoachCardio", "old running cardio kept for a later try", it) }
        if (!BuildConfig.STORE_BUILD) CardioTrace.send(context, ::closed)
        val messages = prefs.all.filterKeys { it.startsWith("measurement:") }.values.map { raw ->
            CardioMeasurement.PATH to outgoingPayload(raw as String)
        } + oldResults().map { CardioRecord.PATH to it.encode() }
        if (messages.isEmpty()) return
        if (SystemClock.elapsedRealtime() - lastAttempt < 10_000 && lastAttempt > 0) return
        lastAttempt = SystemClock.elapsedRealtime()
        Wearable.getNodeClient(context).connectedNodes.addOnSuccessListener { nodes ->
            nodes.forEach { node ->
                messages.forEach { (path, message) ->
                    Wearable.getMessageClient(context).sendMessage(node.id, path, message.toByteArray())
                }
            }
        }
    }

    companion object {
        private val lock = Any()
        private const val KEY_PHONE_PACE = "phoneSupportsPace"
        private const val KEY_PHONE_MEASURED = "phoneSupportsMeasured"
        @Volatile private var lastAttempt = 0L
    }
}
