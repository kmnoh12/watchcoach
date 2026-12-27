package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioRecord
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

internal fun CardioRecord.summary(context: Context): String {
    val seconds = elapsedMs / 1000
    val time = if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
        else "%02d:%02d".format(seconds / 60, seconds % 60)
    val first = context.getString(when {
        settings.treadmill -> R.string.cardio_speed
        settings.machine == CardioMachine.BIKE -> R.string.cardio_intensity
        else -> R.string.cardio_level
    })
    val fields = buildList {
        add("$first ${settings.primary}")
        if (settings.treadmill) add(context.getString(R.string.cardio_grade) + " " + settings.secondary)
        if (settings.machine == CardioMachine.BIKE && settings.watts > 0) add(context.getString(R.string.cardio_watts) + " " + settings.watts)
    }
    val measures = buildList {
        add("${kcal}kcal")
        averageBpm?.let { add("♥ $it") }
        steps?.let {
            val label = if (settings.machine == CardioMachine.STAIRS) R.string.cardio_flights else R.string.cardio_steps
            add(context.getString(label, NumberFormat.getIntegerInstance().format(it)))
        }
    }
    return listOf(time, fields.joinToString(" · "), measures.joinToString(" · ")).joinToString("\n")
}
