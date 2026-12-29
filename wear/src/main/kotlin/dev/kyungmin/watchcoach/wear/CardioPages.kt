package dev.kyungmin.watchcoach.wear

import android.content.Context
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioRecord
import dev.kyungmin.watchcoach.core.CardioSettings
import dev.kyungmin.watchcoach.core.FLOOR_METERS
import java.text.DecimalFormatSymbols

internal fun Context.cardioPrimary(settings: CardioSettings, miles: Boolean): String {
    val number = cardioDecimal(settings.primaryIn(miles))
    return if (miles && settings.treadmill) getString(R.string.cardio_mph_value, number) else number
}

internal fun Context.cardioSecondary(settings: CardioSettings): String? = settings.secondary?.let { cardioDecimal(it) }

private fun Context.cardioDecimal(number: String): String =
    number.replace('.', DecimalFormatSymbols.getInstance(resources.configuration.locales[0]).decimalSeparator)

internal fun Context.labels(settings: CardioSettings, miles: Boolean): Pair<String, String?> {
    if (!settings.adjustable) return "" to null
    val first = getString(when {
        settings.treadmill -> R.string.cardio_speed
        settings.machine == CardioMachine.BIKE -> R.string.cardio_intensity
        else -> R.string.cardio_level
    })
    val second = cardioSecondary(settings)?.let {
        if (settings.treadmill) "${getString(R.string.cardio_grade)} ${getString(R.string.cardio_grade_value, it)}"
        else "${getString(R.string.cardio_watts)} $it W"
    }
    val primary = cardioPrimary(settings, miles)
    return (if (settings.treadmill && !miles) "$first $primary km/h" else "$first $primary") to second
}

/** What the watch measured so far; the heart rate has its own place on the face. */
internal fun Context.measured(record: CardioRecord): String {
    val space = if (resources.configuration.locales[0].language in setOf("ko", "en")) "" else " "
    return listOfNotNull("${record.kcal}${space}kcal", record.climbedM?.let {
        getString(R.string.cardio_floors, floors(it), floors(record.descendedM ?: 0))
    } ?: record.steps?.let {
        getString(if (record.settings.machine == CardioMachine.STAIRS) R.string.cardio_flights else R.string.cardio_steps, it.toString())
    }).joinToString(" · ")
}

private fun floors(meters: Int) = Math.round(meters / FLOOR_METERS).toString()
