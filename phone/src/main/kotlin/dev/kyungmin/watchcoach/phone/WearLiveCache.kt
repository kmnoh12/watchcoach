package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.content.SharedPreferences

internal class WearLiveCache(private val context: Context) {
    private val prefs = context.getSharedPreferences("wear-live", Context.MODE_PRIVATE)

    fun keepLast(key: String, timeKey: String?, payload: String) = synchronized(lock) {
        val sessionId = sessionOf(payload) ?: return@synchronized
        if (FinishedWorkoutStore(context).wasDeleted(sessionId)) return@synchronized
        prefs.edit().putString(key, payload)
            .apply { timeKey?.let { putLong(it, System.currentTimeMillis()) } }.apply()
    }

    fun discard(sessions: Set<String>) {
        synchronized(lock) { discardFrom(prefs, sessions) }
        // Old installs and restored backups can still contain the last messages in the archive.
        discardFrom(context.getSharedPreferences("wear-sync", Context.MODE_PRIVATE), sessions)
    }

    private fun discardFrom(store: SharedPreferences, sessions: Set<String>) {
        val keys = timestamps.keys.filter { sessionOf(store.getString(it, null)) in sessions }
        if (keys.isEmpty()) return
        check(store.edit().apply {
            keys.forEach { key ->
                remove(key)
                timestamps[key]?.let(::remove)
            }
        }.commit()) { "Failed to remove last live messages" }
    }

    private companion object {
        val lock = Any()
        val timestamps = mapOf("state" to "stateAt", "lastSample" to null, "lastCompletion" to "completionAt")
        fun sessionOf(payload: String?) = payload?.split('|', limit = 3)?.getOrNull(1)
    }
}
