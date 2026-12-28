package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.ExerciseHistory
import dev.kyungmin.watchcoach.core.ExerciseHistoryCodec
import dev.kyungmin.watchcoach.core.ExerciseLog
import dev.kyungmin.watchcoach.core.ProgressionDefaults

/** Keeps what was actually done per exercise, on this phone only. */
class ExerciseHistoryStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("exercise-history", Context.MODE_PRIVATE)

    fun load(): ExerciseHistory = synchronized(lock) {
        val stored = runCatching {
            val text = prefs.getString(KEY, "").orEmpty()
            val cached = decoded.get()
            if (cached != null && cached.first == text) cached.second
            else ExerciseHistory(ExerciseHistoryCodec.decode(text)).also {
                decoded = java.lang.ref.SoftReference(text to it)
            }
        }.getOrElse { return@synchronized ExerciseHistory() }
        if (prefs.getBoolean(UNIFIED_5KG, false)) stored
        // Result.map does not catch: a failed rewrite (full disk) used to throw out of every history read.
        // Keep the stored records; the rewrite runs again on the next read.
        else runCatching { unifyOnce(stored) }.getOrDefault(stored)
    }

    /** One-time: machine/cable weights typed from pound stacks move to the nearest 5 kg number. */
    private fun unifyOnce(history: ExerciseHistory): ExerciseHistory {
        val equipmentById = WorkoutData.catalog.associate { it.id to it.equipment }
        val finished = context.getSharedPreferences("finished-workouts", Context.MODE_PRIVATE)
        val updated = ExerciseHistory(history.all.map { log ->
            // An owned row has an original. A missing cache marker cannot authorize changing its weight.
            if (log.sessionId?.let { finished.contains("session:$it") } == true) return@map log
            val equipment = log.equipment.ifEmpty { equipmentById[log.exerciseId].orEmpty() }
            log.copy(sets = log.sets.map { set ->
                set.copy(weightKg = set.weightKg?.let { ProgressionDefaults.unifiedRecordWeight(it, equipment) })
            })
        })
        check(prefs.edit().putString(KEY, ExerciseHistoryCodec.encode(updated.all)).putBoolean(UNIFIED_5KG, true)
            .putLong(UNIFIED_5KG_AT, Long.MIN_VALUE).commit()) {
            "Failed to save exercise history"
        }
        return updated
    }

    internal fun isUnified(): Boolean = prefs.getBoolean(UNIFIED_5KG, false)

    /** When the one-time 5 kg move ran; finished sessions up to then are read with the moved numbers. */
    internal fun unifiedAtMs(): Long? = prefs.getLong(UNIFIED_5KG_AT, Long.MIN_VALUE).takeIf { prefs.contains(UNIFIED_5KG_AT) }

    private val carryOver = CarryOverStore(context)

    /** What next-time targets and "last time" read: everything except sessions the user chose not to carry over. */
    fun loadForCarry(): ExerciseHistory {
        val skipped = carryOver.excluded()
        return ExerciseHistory(load().all.asSequence().filterNot { it.sessionId in skipped }.map { log ->
            val equipment = targetHistoryEquipment(log.exerciseId, log.equipment)
            if (equipment == log.equipment) log else log.copy(equipment = equipment)
        }.toList())
    }

    fun add(log: ExerciseLog): ExerciseHistory = addAll(listOf(log))

    /** One write for a whole workout: its exercises are stored together or not at all. */
    fun addAll(logs: List<ExerciseLog>): ExerciseHistory = synchronized(lock) {
        val before = load()
        if (logs.isEmpty()) return@synchronized before
        val updated = logs.fold(before) { history, log -> history.with(log) }
        check(prefs.edit().putString(KEY, ExerciseHistoryCodec.encode(updated.all)).commit()) { "Failed to save exercise history" }
        updated
    }

    /** Removes the logs one finished session contributed, so comparisons and records forget it. */
    fun removeSession(sessionId: String): ExerciseHistory = removeSessions(setOf(sessionId))

    fun removeSessions(sessionIds: Set<String>, retryPending: Boolean = false): ExerciseHistory = synchronized(lock) {
        val before = load()
        val remaining = before.all.filterNot { it.sessionId in sessionIds }
        if (!retryPending && remaining.size == before.all.size) return@synchronized before
        val updated = ExerciseHistory(remaining)
        check(prefs.edit().putString(KEY, ExerciseHistoryCodec.encode(updated.all)).commit()) { "Failed to save exercise history" }
        updated
    }

    private companion object {
        val lock = Any()
        var decoded = java.lang.ref.SoftReference<Pair<String, ExerciseHistory>>(null)
        const val KEY = "logs"
        const val UNIFIED_5KG = "unified-5kg-v1"
        const val UNIFIED_5KG_AT = "unified-5kg-v1-at"
    }
}

/** Old records can recover equipment only from a definition for their own ID. */
internal fun targetHistoryEquipment(exerciseId: String, equipment: String, definition: ExerciseDefinition? = null): String = when {
    equipment == "맨몸" && exerciseId in setOf("weighted_dip", "weighted_pull_up") -> "기타"
    equipment.isEmpty() -> WorkoutData.catalog.firstOrNull { it.id == exerciseId }?.equipment
        ?: definition?.takeIf { it.id == exerciseId }?.equipment.orEmpty()
    else -> equipment
}
