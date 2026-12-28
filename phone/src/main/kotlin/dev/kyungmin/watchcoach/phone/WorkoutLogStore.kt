package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.WorkoutLog
import dev.kyungmin.watchcoach.core.WorkoutLogCodec

/** Keeps every finished workout, on this phone only. */
class WorkoutLogStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("workout-log", Context.MODE_PRIVATE)

    fun load(): List<WorkoutLog> {
        CardioHistory(context).migrate()
        if (!prefs.getBoolean(VOLUME_RULE, false)) runCatching { recalculateVolumes() }
        return read()
    }

    private fun read(): List<WorkoutLog> = synchronized(lock) {
        runCatching {
            val text = prefs.getString(KEY, "").orEmpty()
            val cached = decoded.get()
            if (cached != null && cached.first == text) cached.second.toList()
            else WorkoutLogCodec.decode(text).also {
                decoded = java.lang.ref.SoftReference(text to it)
            }.toList()
        }.getOrDefault(emptyList())
    }

    fun add(log: WorkoutLog): List<WorkoutLog> = synchronized(lock) {
        val updated = read().filterNot { log.sessionId != null && it.sessionId == log.sessionId } + log
        check(prefs.edit().putString(KEY, WorkoutLogCodec.encode(updated)).commit()) { "Failed to save workout log" }
        updated
    }

    internal fun hasRowFor(sessionIds: Set<String>) = sessionIds.isNotEmpty() && read().any { it.sessionId in sessionIds }

    /** Drops every log the predicate matches; used when a record is deleted or about to be re-projected. */
    fun remove(retryPending: Boolean = false, match: (WorkoutLog) -> Boolean): List<WorkoutLog> = synchronized(lock) {
        val before = read()
        val updated = before.filterNot(match)
        if (!retryPending && before == updated) return@synchronized before
        check(prefs.edit().putString(KEY, WorkoutLogCodec.encode(updated)).commit()) { "Failed to save workout log" }
        updated
    }

    /**
     * One-time: rows used to count a missing weight or count as 0 and drop decimals. A failed write leaves them for the
     * next read. The sessions are read before taking this store's lock: finishing takes the two locks in that order.
     */
    private fun recalculateVolumes() {
        val before = read().toSet()
        val volumes = FinishedWorkoutStore(context).volumes(before.mapNotNull { it.sessionId }.toSet())
        synchronized(lock) {
            if (prefs.getBoolean(VOLUME_RULE, false)) return
            val updated = read().map { row -> volumes[row.sessionId].takeIf { row in before }?.let { row.copy(volumeKg = it.knownKg, volumeKnown = it.totalKg != null) } ?: row }
            check(prefs.edit().putString(KEY, WorkoutLogCodec.encode(updated)).putBoolean(VOLUME_RULE, true).commit()) { "Failed to save workout log" }
        }
    }

    private companion object {
        val lock = Any()
        var decoded = java.lang.ref.SoftReference<Pair<String, List<WorkoutLog>>>(null)
        const val KEY = "logs"
        const val VOLUME_RULE = "volume-rule-v2"
    }
}
