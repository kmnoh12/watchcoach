package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import dev.kyungmin.watchcoach.core.calories
import dev.kyungmin.watchcoach.core.CardioRecord
import dev.kyungmin.watchcoach.core.CardioSettings
import java.time.Instant
import java.time.ZoneId
import java.text.NumberFormat

internal val CardioRecord.day get() = Instant.ofEpochMilli(startedMs).atZone(ZoneId.systemDefault()).toLocalDate()

internal class CardioHistory(private val context: Context) {
    private val history = context.getSharedPreferences("cardio-history", Context.MODE_PRIVATE)
    private val pulse = context.getSharedPreferences("cardio-pulse", Context.MODE_PRIVATE)

    fun provisional(record: CardioRecord) = synchronized(lock) {
        if (history.contains(record.id)) return@synchronized
        check(pulse.edit().putBoolean("provisional:${record.id}", true).commit())
        check(history.edit().putString(record.id, record.encode()).commit())
    }

    // A deleted ID still acknowledges a retry when the first receipt was lost.
    fun receive(record: CardioRecord): Boolean = synchronized(lock) {
        val provisional = "provisional:${record.id}"
        if (history.contains(record.id) && !pulse.getBoolean(provisional, false)) return@synchronized false
        val bpm = record.averageBpm
        if (bpm != null) check(pulse.edit().putInt(record.id, bpm).commit())
        check(history.edit().putString(record.id, record.copy(averageBpm = null).encode()).commit())
        check(pulse.edit().remove(provisional).commit())
        true
    }

    fun load(): List<CardioRecord> = synchronized(lock) {
        history.all.values.mapNotNull { value ->
            val raw = value as? String ?: return@mapNotNull null
            if (raw.isEmpty()) return@mapNotNull null
            val record = CardioRecord.decode(raw)
            record.copy(averageBpm = pulse.getInt(record.id, 0).takeIf { it > 0 })
        }.sortedByDescending { it.startedMs }
    }

    fun delete(ids: List<String>) = synchronized(lock) {
        val removePulse = pulse.edit()
        val removeRows = history.edit()
        for (id in ids) {
            removePulse.remove(id).remove("provisional:$id")
            removeRows.putString(id, "")
        }
        check(removePulse.commit())
        check(removeRows.commit())
    }

    companion object { private val lock = Any() }
}

internal fun CardioRecord.title(context: Context) = settings.machine.title(context)

internal fun CardioMachine.title(context: Context) = context.getString(when (this) {
    CardioMachine.TREADMILL -> R.string.cardio_treadmill
    CardioMachine.INCLINE -> R.string.cardio_incline
    CardioMachine.STAIRS -> R.string.cardio_stairs
    CardioMachine.BIKE -> R.string.cardio_bike
})

internal fun cardioTime(elapsedMs: Long): String {
    val seconds = elapsedMs / 1000
    return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
        else "%02d:%02d".format(seconds / 60, seconds % 60)
}

internal fun CardioSettings.primaryLabel() = when {
    treadmill -> R.string.cardio_speed
    machine == CardioMachine.BIKE -> R.string.cardio_intensity
    else -> R.string.cardio_level
}

internal fun CardioSettings.metrics(context: Context, withUnits: Boolean = true): List<Pair<String, String>> = buildList {
    val speed = if (treadmill && withUnits) context.getString(R.string.cardio_speed_value, primary) else primary
    add(context.getString(primaryLabel()) to speed)
    if (treadmill) {
        val grade = if (withUnits) context.getString(R.string.cardio_grade_value, secondary) else secondary.orEmpty()
        add(context.getString(R.string.cardio_grade) to grade)
    }
    if (machine == CardioMachine.BIKE && watts > 0) add(context.getString(R.string.cardio_watts) to watts.toString())
}

internal fun CardioRecord.stepText(context: Context): String? = steps?.let {
    val label = if (settings.machine == CardioMachine.STAIRS) R.string.cardio_flights else R.string.cardio_steps
    context.getString(label, NumberFormat.getIntegerInstance().format(it))
}

internal fun CardioRecord.summary(context: Context, withUnits: Boolean = false): String {
    val fields = settings.metrics(context, withUnits).map { (label, value) -> "$label $value" }
    val measures = buildList {
        add("${kcal}kcal")
        averageBpm?.let { add("♥ $it") }
        stepText(context)?.let(::add)
    }
    return listOf(cardioTime(elapsedMs), fields.joinToString(" · "), measures.joinToString(" · ")).joinToString("\n")
}

/** A phone completion is durable even when the watch is offline. The attempt UUID also identifies its trace. */
internal fun WorkoutSnapshot.withCardioResults(context: Context): WorkoutSnapshot {
    if (plannedSets.none { it.completed && it.cardioSettings != null && it.cardioRecord == null }) return this
    val weight = UserProfileStore(context).deviceProfile()?.profile?.weightKg
    return copy(plannedSets = plannedSets.map { set ->
        val settings = set.cardioSettings
        if (settings == null || !set.completed || set.cardioRecord != null) return@map set
        val elapsed = set.completedDurationMs ?: (set.durationSeconds ?: 0) * 1000L
        val id = runCatching { java.util.UUID.fromString(set.attemptId).toString() }.getOrElse {
            java.util.UUID.nameUUIDFromBytes("$sessionId:${set.setId}:${set.attemptId}".toByteArray()).toString()
        }
        val started = set.workingStartedAtMs.takeIf { it > 0 } ?: startedAtMs
        set.copy(cardioRecord = CardioRecord(id, started.coerceAtLeast(1), elapsed, settings, null,
            settings.calories(elapsed, weight, null, null), null))
    })
}
