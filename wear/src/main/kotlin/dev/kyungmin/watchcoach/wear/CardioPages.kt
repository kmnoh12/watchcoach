package dev.kyungmin.watchcoach.wear

import android.content.Context
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioRecord
import dev.kyungmin.watchcoach.core.CardioSettings
import dev.kyungmin.watchcoach.core.FLOOR_METERS
import dev.kyungmin.watchcoach.core.cardioDisplayMeasure
import java.text.DecimalFormatSymbols
import java.text.NumberFormat

internal fun Context.cardioPrimary(settings: CardioSettings, miles: Boolean, pace: Int = settings.paceValue): String {
    val number = settings.primaryIn(miles, pace)
    return if (miles && settings.treadmill)
        getString(R.string.cardio_mph_value, number.replace('.', DecimalFormatSymbols.getInstance(resources.configuration.locales[0]).decimalSeparator))
    else number
}

internal fun Context.labels(settings: CardioSettings, miles: Boolean, pace: Int = settings.paceValue): Pair<String, String?> {
    if (!settings.adjustable) return "" to null
    val first = getString(when {
        settings.treadmill -> R.string.cardio_speed
        settings.machine == CardioMachine.BIKE -> R.string.cardio_intensity
        else -> R.string.cardio_level
    })
    val second = settings.secondary?.let {
        if (settings.treadmill) "${getString(R.string.cardio_grade)} $it%" else "${getString(R.string.cardio_watts)} $it W"
    }
    val primary = cardioPrimary(settings, miles, pace)
    return (if (settings.treadmill && !miles) "$first $primary km/h" else "$first $primary") to second
}

/** What the watch measured so far; the heart rate has its own place on the face. */
internal fun Context.measured(record: CardioRecord, miles: Boolean): String = listOfNotNull(record.distanceKm?.takeIf { miles }?.let {
    val distance = NumberFormat.getNumberInstance(resources.configuration.locales[0]).apply { maximumFractionDigits = 2 }
    "${distance.format(it.cardioDisplayMeasure(true))} ${getString(R.string.cardio_mile_unit)}"
}, "${record.kcal}kcal", record.climbedM?.let {
    getString(R.string.cardio_floors, floors(it), floors(record.descendedM ?: 0))
} ?: record.steps?.let {
    getString(if (record.settings.machine == CardioMachine.STAIRS) R.string.cardio_flights else R.string.cardio_steps, it.toString())
}).joinToString(" · ")

private fun floors(meters: Int) = Math.round(meters / FLOOR_METERS).toString()
