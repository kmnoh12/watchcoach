package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import org.json.JSONArray
import org.json.JSONObject

/** Projection of committed session phase boundaries, not another workout source. */
internal class WorkoutTimeStore(context: Context) {
    private val prefs = context.getSharedPreferences("workout-phase-times", Context.MODE_PRIVATE)
    fun record(snapshot: WorkoutSnapshot, nowMs: Long) = synchronized(lock) {
        if (snapshot.startedAtMs <= 0) return@synchronized
        val row = prefs.getString(snapshot.sessionId, null)?.let(::JSONObject)
            ?: run {
                if (nowMs < snapshot.startedAtMs) return@synchronized
                JSONObject().put("start", snapshot.startedAtMs).put("partial", nowMs - snapshot.startedAtMs > 2_000)
                    .put("boundaries", JSONArray())
            }
        if (row.has("end")) return@synchronized
        val rows = row.getJSONArray("boundaries")
        // SessionStore moves the start with the phone clock. Keep the phase boundaries on that same timeline.
        val shift = snapshot.startedAtMs - row.getLong("start")
        if (shift != 0L) {
            row.put("start", snapshot.startedAtMs)
            for (index in 0 until rows.length()) {
                val boundary = rows.getJSONObject(index)
                boundary.put("at", boundary.getLong("at") + shift)
            }
        }
        val phase = if (snapshot.paused) "PAUSED" else snapshot.phase.name
        // A paused rest counts into the workout time, but is kept apart so that intensity analysis can leave it out.
        val restPause = snapshot.paused && snapshot.pausedRestRemainingMs > 0
        val last = rows.optJSONObject(rows.length() - 1)
        val at = if (last == null && !row.getBoolean("partial")) snapshot.startedAtMs else nowMs
        val changed = last == null || last.getString("phase") != phase || last.optBoolean("rest") != restPause
        if (changed && nowMs >= snapshot.startedAtMs && (last == null || at > last.getLong("at"))) {
            rows.put(JSONObject().put("at", at).put("phase", phase).put("rest", restPause))
        } else if (shift == 0L) return@synchronized
        check(prefs.edit().putString(snapshot.sessionId, row.toString()).commit())
    }
    fun discard(sessionId: String) = discard(setOf(sessionId))
    fun discard(sessionIds: Set<String>) = synchronized(lock) {
        val present = sessionIds.filter(prefs::contains)
        if (present.isNotEmpty()) check(prefs.edit().apply { present.forEach(::remove) }.commit())
    }
    fun close(sessionId: String, nowMs: Long) = synchronized(lock) {
        val row = prefs.getString(sessionId, null)?.let(::JSONObject) ?: return@synchronized
        if (row.has("end")) return@synchronized
        // A transition saved late (the app was not running) must not stretch the phase before it past the end.
        val rows = row.getJSONArray("boundaries")
        while (rows.length() > 0 && rows.getJSONObject(rows.length() - 1).getLong("at") > nowMs) rows.remove(rows.length() - 1)
        check(prefs.edit().putString(sessionId, row.put("end", nowMs).toString()).commit())
    }
    fun read(sessionId: String): JSONObject? = synchronized(lock) {
        val row = prefs.getString(sessionId, null)?.let(::JSONObject) ?: return@synchronized null
        val rows = row.getJSONArray("boundaries")
        val result = JSONObject().put("partial", row.getBoolean("partial"))
        for (i in 0 until rows.length()) {
            val a = rows.getJSONObject(i)
            val end = if (i + 1 < rows.length()) rows.getJSONObject(i + 1).getLong("at") else row.optLong("end", a.getLong("at"))
            val key = a.getString("phase").lowercase() + "_ms"
            val span = (end - a.getLong("at")).coerceAtLeast(0)
            result.put(key, result.optLong(key) + span)
            // Also part of paused_ms: how much of the pauses was inside a rest.
            if (a.optBoolean("rest")) result.put("rest_paused_ms", result.optLong("rest_paused_ms") + span)
        }
        result
    }
    companion object { private val lock = Any() }
}
