package dev.kyungmin.watchcoach.wear

import dev.kyungmin.watchcoach.core.WeightUnit
import java.math.BigDecimal
import java.math.RoundingMode

/** German, Spanish and Portuguese show a decimal comma; set by [WatchLanguage.wrap]. */
@Volatile internal var watchDecimalComma = false

/** Kg keeps the watch's existing two-decimal display. Pounds use the phone's weight text. */
internal fun watchWeightText(weightKg: Double, unit: WeightUnit): String {
    val text = if (unit == WeightUnit.LB) unit.text(weightKg)
    else BigDecimal.valueOf(weightKg).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    return if (watchDecimalComma) text.replace('.', ',') else text
}

internal fun watchWeightInputText(weightKg: Double, unit: WeightUnit): String {
    val text = if (unit == WeightUnit.LB) unit.text(weightKg)
    else if (weightKg % 1.0 == 0.0) weightKg.toInt().toString() else weightKg.toString()
    return if (watchDecimalComma) text.replace('.', ',') else text
}

internal fun watchWeightToSave(text: String, initial: String, storedKg: Double?, unit: WeightUnit): Double? =
    if (text == initial) storedKg else text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }?.let(unit::toKg)

internal fun stepWatchWeight(weightKg: Double, delta: Int, unit: WeightUnit): Double =
    unit.toKg((unit.fromKg(weightKg) + delta).coerceIn(0.0, unit.fromKg(999.0)))
