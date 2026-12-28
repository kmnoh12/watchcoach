package dev.kyungmin.watchcoach.wear

import android.content.Context
import dev.kyungmin.watchcoach.core.*

internal fun Context.labels(settings: CardioSettings): Pair<String, String?> {
    if (!settings.adjustable) return "" to null
    val first = getString(when {
        settings.treadmill -> R.string.cardio_speed
        settings.machine == CardioMachine.BIKE -> R.string.cardio_intensity
        else -> R.string.cardio_level
    })
    val second = settings.secondary?.let {
        getString(if (settings.treadmill) R.string.cardio_grade else R.string.cardio_watts) + " " + it
    }
    return "$first ${settings.primary}" to second
}

/** What the watch measured so far; the heart rate has its own place on the face. */
internal fun Context.measured(record: CardioRecord): String = listOfNotNull("${record.kcal}kcal", record.climbedM?.let {
    getString(R.string.cardio_floors, floors(it), floors(record.descendedM ?: 0))
} ?: record.steps?.let {
    getString(if (record.settings.machine == CardioMachine.STAIRS) R.string.cardio_flights else R.string.cardio_steps, it.toString())
}).joinToString(" · ")

private fun floors(meters: Int) = Math.round(meters / FLOOR_METERS).toString()
