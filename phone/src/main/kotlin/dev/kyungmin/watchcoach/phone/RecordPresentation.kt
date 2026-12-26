package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.AssistedExercise
import dev.kyungmin.watchcoach.core.RecordHit
import dev.kyungmin.watchcoach.core.RecordKind
import dev.kyungmin.watchcoach.core.POUNDS_PER_KG
import dev.kyungmin.watchcoach.phone.ui.RecordTier
import dev.kyungmin.watchcoach.phone.ui.RecordUi
import java.util.Locale

/** Words a broken record for the screen, in the unit the user trains in. */
object RecordPresentation {

    fun record(context: Context, name: String, hit: RecordHit, pounds: Boolean): RecordUi {
        val unit = if (pounds) POUNDS_PER_KG else 1.0
        val suffix = if (pounds) "lb" else "kg"
        val locale = LocaleFormat.activeLocale(context)
        fun weight(kg: Double) = LocaleFormat.formatDecimal(kg * unit, locale)
        return when (hit.kind) {
            RecordKind.HEAVIEST_WEIGHT -> {
                val detail = if (hit.value < hit.previous) {
                    "${context.getString(R.string.result_previous)} ${weight(hit.previous)}$suffix · −${weight(hit.previous - hit.value)}$suffix"
                } else {
                    context.getString(R.string.record_previous_weight, weight(hit.previous), suffix, weight(hit.value - hit.previous))
                }
                RecordUi(name, RecordTier.MAX_WEIGHT, "${weight(hit.value)}$suffix", detail,
                    value = hit.value * unit, previous = hit.previous * unit)
            }
            RecordKind.SAME_WEIGHT_REPS -> RecordUi(name, RecordTier.REPS,
                context.countText(R.plurals.record_weight_reps, hit.value.toInt(), hit.weightKg?.let { "${weight(it)}$suffix " }.orEmpty(), clean(hit.value)),
                context.getString(R.string.record_same_weight_pr, clean(hit.previous)), reps = hit.value.toInt(), previousReps = hit.previous.toInt())
            RecordKind.ESTIMATED_ONE_REP_MAX -> RecordUi(name, RecordTier.ESTIMATE,
                context.getString(R.string.record_1rm_change, weight(hit.previous), weight(hit.value), suffix), "")
            RecordKind.BEST_VOLUME -> RecordUi(name, RecordTier.ESTIMATE,
                context.getString(R.string.record_volume_change, weight(hit.previous), weight(hit.value), suffix), "")
        }
    }

    private fun clean(value: Double): String =
        if (value % 1.0 == 0.0) value.toInt().toString() else String.format(Locale.US, "%.1f", value)
}

/**
 * Decides which record to celebrate right after a set: the first one an exercise breaks, then only a stronger
 * kind or a bigger value, so finishing more sets at the same level stays quiet.
 */
class RecordBannerTracker {
    private val shown = mutableMapOf<String, Pair<Int, Double>>()

    fun reset() = shown.clear()

    fun pick(hits: List<RecordHit>): RecordHit? {
        val hit = hits.minWithOrNull(compareBy<RecordHit> { rank(it.kind) }.thenByDescending { strengthKey(it) }) ?: return null
        val last = shown[hit.exerciseId]
        val key = strengthKey(hit)
        val stronger = last == null || rank(hit.kind) < last.first || (rank(hit.kind) == last.first && key > last.second)
        if (!stronger) return null
        shown[hit.exerciseId] = rank(hit.kind) to key
        return hit
    }

    private fun strengthKey(hit: RecordHit): Double =
        if (hit.kind == RecordKind.HEAVIEST_WEIGHT && (AssistedExercise.matches(hit.exerciseId) || hit.value < hit.previous)) -hit.value
        else hit.value

    private fun rank(kind: RecordKind) = when (kind) {
        RecordKind.HEAVIEST_WEIGHT -> 0
        RecordKind.SAME_WEIGHT_REPS -> 1
        RecordKind.ESTIMATED_ONE_REP_MAX -> 2
        RecordKind.BEST_VOLUME -> 3
    }
}
