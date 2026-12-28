package dev.kyungmin.watchcoach.wear

import android.content.Context
import dev.kyungmin.watchcoach.core.*

internal fun Context.labels(settings: CardioSettings): Pair<String, String?> {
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
