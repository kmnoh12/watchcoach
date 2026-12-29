package dev.kyungmin.watchcoach.core

const val POUNDS_PER_KG = 2.20462

/** Snap generated loads to a 5 lb plate or pin, including zero assistance. */
fun roundPounds(pounds: Double): Double = kotlin.math.floor(pounds / 5.0 + 0.5) * 5.0

enum class WeightUnit(val label: String, private val unitsPerKg: Double) {
    KG("kg", 1.0),
    LB("lb", POUNDS_PER_KG);

    fun fromKg(weightKg: Double): Double = weightKg * unitsPerKg
    fun toKg(weight: Double): Double = weight / unitsPerKg
    fun text(weightKg: Double): String {
        val display = cleanWeightText(fromKg(weightKg))
        return if (this == LB) display.removeSuffix(".0") else display
    }

    companion object {
        fun fromLabel(label: String?): WeightUnit = if (label == LB.label) LB else KG
    }
}

/** Whole weights have no decimal point. Other weights display one decimal place. */
fun cleanWeightText(value: Double): String =
    if (value % 1.0 == 0.0) value.toInt().toString() else String.format(java.util.Locale.US, "%.1f", value)
