package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock

internal class WearLiveCache(private val context: Context) {
    private val prefs = context.getSharedPreferences("wear-live", Context.MODE_PRIVATE)

    fun keepLast(key: String, timeKey: String?, payload: String) = synchronized(lock) {
        val sessionId = sessionOf(payload) ?: return@synchronized
        if (FinishedWorkoutStore(context).wasDeleted(sessionId)) return@synchronized
        val cache = cacheFor(prefs)
        val previous = cache.values.put(key, payload)
        val now = SystemClock.elapsedRealtime()
        val last = cache.writtenAt[key]
        val write = cache.session[key] != sessionId ||
            key == "lastCompletion" && previous != payload ||
            last == null || now - last >= WRITE_INTERVAL_MS
        if (!write) return@synchronized
        prefs.edit().putString(key, payload)
            .apply { timeKey?.let { putLong(it, System.currentTimeMillis()) } }.apply()
        cache.session[key] = sessionId
        cache.writtenAt[key] = now
    }

    fun discard(sessions: Set<String>) {
        synchronized(lock) { discardFrom(prefs, sessions, cacheFor(prefs)) }
        // Old installs and restored backups can still contain the last messages in the archive.
        discardFrom(context.getSharedPreferences("wear-sync", Context.MODE_PRIVATE), sessions, null)
    }

    private fun discardFrom(store: SharedPreferences, sessions: Set<String>, cache: Cache?) {
        val keys = timestamps.keys.filter { sessionOf(store.getString(it, null)) in sessions }
        if (keys.isEmpty()) return
        check(store.edit().apply {
            keys.forEach { key ->
                remove(key)
                timestamps[key]?.let(::remove)
            }
        }.commit()) { "Failed to remove last live messages" }
        keys.forEach { key ->
            cache?.values?.remove(key)
            cache?.session?.remove(key)
            cache?.writtenAt?.remove(key)
        }
    }

    private class Cache {
        val values = mutableMapOf<String, String>()
        val session = mutableMapOf<String, String>()
        val writtenAt = mutableMapOf<String, Long>()
    }

    private companion object {
        const val WRITE_INTERVAL_MS = 60_000L
        val lock = Any()
        val timestamps = mapOf("state" to "stateAt", "lastSample" to null, "lastCompletion" to "completionAt")
        val caches = java.util.WeakHashMap<SharedPreferences, Cache>()
        fun cacheFor(prefs: SharedPreferences) = caches.getOrPut(prefs) { Cache() }
        fun sessionOf(payload: String?) = payload?.split('|', limit = 3)?.getOrNull(1)
    }
}
