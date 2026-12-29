package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import dev.kyungmin.watchcoach.core.WeightUnit
import dev.kyungmin.watchcoach.phone.LocaleFormat
import dev.kyungmin.watchcoach.phone.R
import dev.kyungmin.watchcoach.phone.WorkoutProfile
import dev.kyungmin.watchcoach.phone.WorkoutUnitStore
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt

private const val CM_PER_INCH = 2.54
private const val INCHES_PER_FOOT = 12

internal class ProfileMeasurementError(val messageId: Int) : IllegalArgumentException()

@Composable
internal fun rememberProfileMeasurements(locale: Locale, profile: WorkoutProfile): ProfileMeasurements {
    val context = LocalContext.current
    val pounds = WorkoutUnitStore(context).defaultUnitIsPounds()
    return remember(pounds, locale, profile) { ProfileMeasurements(pounds, locale, profile) }
}

internal class ProfileMeasurements(val pounds: Boolean, private val locale: Locale, private val profile: WorkoutProfile? = null) {
    val weightLabel = if (pounds) R.string.profile_weight_lb else R.string.profile_weight
    val muscleLabel = if (pounds) R.string.profile_muscle_lb else R.string.profile_muscle

    private val weightRange = 22.1..1102.3
    private val muscleRange = 0.0..661.3

    fun heightText(cm: Double?): String = if (pounds) inches(cm)?.div(INCHES_PER_FOOT)?.toString().orEmpty()
        else metricText(cm, profile?.heightEnteredInFeet ?: (cm != null && abs(cm - round(cm / CM_PER_INCH) * CM_PER_INCH) < 1e-9))

    fun inchText(cm: Double?): String = if (pounds) inches(cm)?.rem(INCHES_PER_FOOT)?.toString().orEmpty() else ""

    fun weightText(kg: Double?): String = if (pounds) poundText(kg, weightRange)
        else metricText(kg, profile?.weightEnteredInPounds ?: looksConvertedFromPounds(kg))

    fun muscleText(kg: Double?): String = if (pounds) poundText(kg, 0.1..muscleRange.endInclusive)
        else metricText(kg, profile?.muscleEnteredInPounds ?: looksConvertedFromPounds(kg))

    fun heightCm(height: String, inch: String, originalCm: Double?): Double? {
        if (!pounds) return unchangedMetric(height, originalCm, heightText(originalCm))
        if (height.isBlank() && inch.isBlank()) return null
        val feet = height.trim().toIntOrNull()?.takeIf { it in 1..8 }
            ?: throw ProfileMeasurementError(R.string.profile_height_ft_range)
        val remainder = if (inch.isBlank()) 0 else inch.trim().toIntOrNull()?.takeIf { it in 0 until INCHES_PER_FOOT }
            ?: throw ProfileMeasurementError(R.string.profile_height_in_range)
        val total = feet * INCHES_PER_FOOT + remainder
        // The form shows whole inches. Saving the displayed number must keep the original cm precision.
        if (total == inches(originalCm)) return originalCm
        if (total !in 20..102) throw ProfileMeasurementError(R.string.profile_height_ft_range)
        return total * CM_PER_INCH
    }

    fun weightKg(text: String, originalKg: Double?): Double? = massKg(text, originalKg, weightText(originalKg),
        weightRange, R.string.profile_weight_lb_range)

    fun muscleKg(text: String, originalKg: Double?, weightKg: Double?): Double? {
        val muscle = massKg(text, originalKg, muscleText(originalKg), muscleRange, R.string.profile_muscle_lb_range)
        if (pounds && muscle != null && weightKg != null && muscle > weightKg) {
            throw ProfileMeasurementError(R.string.profile_muscle_lb_above_weight)
        }
        return muscle
    }

    fun updateProfile(original: WorkoutProfile, heightCm: Double?, weightKg: Double?, muscleKg: Double?): WorkoutProfile =
        original.copy(
            heightCm = heightCm,
            weightKg = weightKg,
            skeletalMuscleKg = muscleKg,
            // Keep the input unit for each measurement independently when a different field was edited.
            heightEnteredInFeet = if (heightCm == original.heightCm) original.heightEnteredInFeet else heightCm?.let { pounds },
            weightEnteredInPounds = if (weightKg == original.weightKg) original.weightEnteredInPounds else weightKg?.let { pounds },
            muscleEnteredInPounds = if (muscleKg == original.skeletalMuscleKg) original.muscleEnteredInPounds else muscleKg?.let { pounds },
            weightMeasuredOn = when {
                weightKg == null -> ""
                weightKg == original.weightKg -> original.weightMeasuredOn
                else -> LocalDate.now().toString()
            },
        )

    fun stepWeight(text: String, female: Boolean, delta: Double): String {
        val value = LocaleFormat.parseDecimal(text)?.takeIf { it.isFinite() }
        if (pounds) {
            if (value == null) return if (female) "120" else "155"
            val next = (value.toBigDecimal() + delta.toBigDecimal())
                .coerceIn(weightRange.start.toBigDecimal(), weightRange.endInclusive.toBigDecimal())
            return LocaleFormat.localizeDecimalString(next.stripTrailingZeros().toPlainString(), locale)
        }
        val next = value?.let { (it + delta).coerceIn(20.0, 300.0) } ?: if (female) 55.0 else 70.0
        return LocaleFormat.localizeDecimalString(if (next % 1.0 == 0.0) next.toInt().toString() else next.toString(), locale)
    }

    private fun inches(cm: Double?) = cm?.let { (it / CM_PER_INCH).roundToInt() }

    private fun metricText(value: Double?, converted: Boolean): String = when {
        value == null -> ""
        converted -> LocaleFormat.formatWeight(value, locale)
        else -> LocaleFormat.localizeDecimalString(value.toString(), locale)
    }

    /** Older profiles did not record the input unit. Match values that look like a customary pound entry. */
    private fun looksConvertedFromPounds(kg: Double?): Boolean {
        if (kg == null || abs(kg * 1000 - round(kg * 1000)) < 1e-9) return false
        val pounds = WeightUnit.LB.fromKg(kg) * 1000
        return abs(pounds - round(pounds)) < 1e-8
    }

    private fun unchangedMetric(text: String, original: Double?, displayed: String): Double? {
        val entered = parseProfileDecimal(text)
        return if (entered == LocaleFormat.parseDecimal(displayed)) original else entered
    }

    private fun poundText(kg: Double?, range: ClosedFloatingPointRange<Double>) = kg?.let {
        LocaleFormat.formatWeight(WeightUnit.LB.fromKg(it).coerceIn(range), locale)
    }.orEmpty()

    private fun massKg(text: String, originalKg: Double?, displayed: String,
        range: ClosedFloatingPointRange<Double>, error: Int): Double? {
        if (!pounds) return unchangedMetric(text, originalKg, displayed)
        if (text.isBlank()) return null
        val value = LocaleFormat.parseDecimal(text)
        if (value == null || value <= 0 || value !in range) throw ProfileMeasurementError(error)
        // Treat numerically equivalent edits (such as 170 -> 170.0) as the same displayed weight.
        return if (value == LocaleFormat.parseDecimal(displayed)) originalKg else WeightUnit.LB.toKg(value)
    }
}

internal fun parseProfileDecimal(value: String): Double? =
    value.trim().takeIf { it.isNotEmpty() }?.let { requireNotNull(LocaleFormat.parseDecimal(it)) }
