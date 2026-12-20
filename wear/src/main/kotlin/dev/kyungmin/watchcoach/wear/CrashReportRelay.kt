package dev.kyungmin.watchcoach.wear

import android.content.Context
import android.os.SystemClock
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import dev.kyungmin.watchcoach.core.WearSync
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hands the previous run's crash report to the phone on the next launch.
 * The watch has no export UI, so without this relay a watch crash leaves no retrievable stack.
 */
internal object CrashReportRelay {
    private const val PREFS = "crash-report-relay"
    private const val KEY_SENT = "sentHash"
    /** Wear Data Layer messages are capped near 100 KB; stay under it without chunking. */
    private const val MAX_PAYLOAD_BYTES = 90_000
    private const val LIVE_RELAY_INTERVAL_MS = 30_000L
    private val reportNames = listOf("last-exception.json", "system-exits.json", "last-state.json",
        "exception-history.json", "event-history.json", "runtime-events.json", "memory-events.json", "device-info.json",
        "diagnostics-status.json")

    /** True until a phone has accepted the current report, so a reconnect can finish a send that found no phone. */
    @Volatile private var undelivered = true
    @Volatile private var liveDirty = false
    @Volatile private var lastLiveRelayMs = 0L
    private val relayInFlight = AtomicBoolean(false)

    internal fun markDirty() {
        undelivered = true
        liveDirty = true
    }

    fun relayIfUndelivered(context: Context) { if (undelivered) relay(context) }

    /** Best-effort throttled relay for diagnostics produced while the watch process stays alive. */
    fun relayAsyncIfDirty(context: Context, force: Boolean = false) {
        if (!liveDirty || !LocalExitDiagnostics.isInstalled()) return
        val now = SystemClock.elapsedRealtime()
        if (!force && lastLiveRelayMs > 0L && now - lastLiveRelayMs < LIVE_RELAY_INTERVAL_MS) return
        if (!relayInFlight.compareAndSet(false, true)) return
        liveDirty = false
        lastLiveRelayMs = now
        val app = context.applicationContext
        Thread({
            try { runCatching { relay(app) } }
            finally { relayInFlight.set(false) }
        }, "crash-report-live").apply { isDaemon = true }.start()
    }

    fun relay(context: Context) {
        if (!LocalExitDiagnostics.isInstalled()) return
        LocalExitDiagnostics.refreshSystemHistory(context)
        val reports = LocalExitDiagnostics.readReports().getOrElse {
            LocalExitDiagnostics.event("relay-read-failed", detail = it.javaClass.simpleName)
            return
        }
        val payload = buildPayload(reports) ?: run {
            if ("last-exception.json" in reports || "system-exits.json" in reports ||
                "runtime-events.json" in reports || "memory-events.json" in reports)
                LocalExitDiagnostics.event("relay-payload-too-large")
            else undelivered = false
            return
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_SENT, null) == hash) { undelivered = false; return }
        var sent = false
        runCatching {
            Tasks.await(Wearable.getNodeClient(context).connectedNodes).forEach { node ->
                Tasks.await(Wearable.getMessageClient(context).sendMessage(
                    node.id, WearSync.PATH_DIAGNOSTICS, payload.toByteArray(),
                ))
                sent = true
            }
        }.onFailure { LocalExitDiagnostics.event("relay-send-failed", detail = it.javaClass.simpleName) }
        // Only remember it once a phone actually accepted the message, so an offline crash retries next launch.
        if (sent) { prefs.edit().putString(KEY_SENT, hash).apply(); undelivered = false } else undelivered = true
    }

    /**
     * Null when there is nothing to report. A Java exception is not the only way the watch app dies: the system kills it
     * for memory, a missed foreground deadline or an ANR without leaving an exception, so the system exit history alone
     * is also worth sending.
     */
    internal fun buildPayload(reports: Map<String, String>): String? {
        val crash = reports["last-exception.json"]
        val exits = reports["system-exits.json"]
        val runtime = reports["runtime-events.json"]
        val memory = reports["memory-events.json"]
        if (crash == null && exits == null && runtime == null && memory == null) return null
        val (leadingKey, leading) = when {
            crash != null -> "last-exception.json" to crash
            exits != null -> "system-exits.json" to exits
            runtime != null -> "runtime-events.json" to runtime
            else -> "memory-events.json" to memory!!
        }
        fun lastEventAtMs(jsonText: String, key: String): Long = runCatching {
            val rows = JSONObject(jsonText).getJSONArray(key)
            if (rows.length() > 0) rows.getJSONObject(rows.length() - 1).optLong("atMs") else 0L
        }.getOrDefault(0L)
        fun encode(selected: Map<String, String>): String = JSONObject()
            .put("atMs", runCatching {
                when {
                    crash != null -> JSONObject(crash).optLong("atMs")
                    exits != null -> JSONObject(exits).getJSONArray("exits").getJSONObject(0).optLong("atMs")
                    runtime != null -> lastEventAtMs(runtime, "events")
                    else -> lastEventAtMs(memory!!, "events")
                }
            }.getOrDefault(0L))
            .put("appVersion", BuildConfig.VERSION_NAME)
            .put("reports", JSONObject(selected))
            .toString()

        val full = LinkedHashMap<String, String>().apply {
            reportNames.forEach { name -> reports[name]?.let { put(name, it) } }
        }
        // JSON escaping also consumes wire bytes. Trim oldest journal entries, preserving all report names.
        val journals = listOf("runtime-events.json" to "events", "event-history.json" to "events",
            "exception-history.json" to "exceptions", "memory-events.json" to "events")
        var payload = encode(full)
        for ((name, key) in journals) {
            val journal = full[name]?.let { runCatching { JSONObject(it) }.getOrNull() } ?: continue
            val rows = journal.optJSONArray(key) ?: continue
            while (payload.toByteArray(Charsets.UTF_8).size > MAX_PAYLOAD_BYTES && rows.length() > 1) {
                rows.remove(0)
                full[name] = journal.put("relayTruncated", true).toString()
                full["diagnostics-status.json"] = JSONObject().put("failure", "relay-history-truncated")
                    .put("sourceStatus", reports["diagnostics-status.json"]).toString()
                payload = encode(full)
            }
        }
        if (payload.toByteArray(Charsets.UTF_8).size <= MAX_PAYLOAD_BYTES) return payload
        val crashOnly = encode(mapOf(leadingKey to leading,
            "diagnostics-status.json" to JSONObject().put("failure", "relay-payload-too-large").toString()))
        return crashOnly.takeIf { it.toByteArray(Charsets.UTF_8).size <= MAX_PAYLOAD_BYTES }
    }
}
