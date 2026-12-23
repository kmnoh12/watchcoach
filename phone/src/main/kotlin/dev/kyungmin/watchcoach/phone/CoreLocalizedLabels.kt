package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.CoachReason
import dev.kyungmin.watchcoach.core.ExerciseKind
import dev.kyungmin.watchcoach.core.HoldExercise
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.UnilateralExercises

/**
 * Presentation helpers for strings that originate in the pure-JVM `core` module.
 * Keeps `core` untouched for existing core unit tests while preventing any Korean
 * strings from leaking onto non-Korean phone screens.
 */
object CoreLocalizedLabels {
    fun otherSideName(context: Context, exerciseId: String): String {
        val ctx = AppLanguage.wrap(context)
        return ctx.getString(
            if (UnilateralExercises.isLegExercise(exerciseId)) R.string.workout_other_leg
            else R.string.workout_other_arm,
        )
    }

    fun setInsight(context: Context, tempoConsistency: Int?, lateSetDegradation: Double?): String? {
        val ctx = AppLanguage.wrap(context)
        val parts = buildList {
            tempoConsistency?.let { add(ctx.getString(R.string.insight_tempo, it)) }
            lateSetDegradation?.let {
                val percent = Math.round(it * 100).toInt()
                when {
                    percent >= 8 -> add(ctx.getString(R.string.insight_slower, percent))
                    percent <= -8 -> add(ctx.getString(R.string.insight_faster, -percent))
                    else -> add(ctx.getString(R.string.insight_steady))
                }
            }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    fun holdRecord(context: Context, set: PlannedSetSnapshot): String {
        val ctx = AppLanguage.wrap(context)
        val locale = LocaleFormat.activeLocale(ctx)
        val weight = set.weightKg?.let {
            val formatted = if (it % 1.0 == 0.0) it.toInt().toString()
            else LocaleFormat.localizeDecimalString(it.toString(), locale)
            "${formatted}kg × "
        }.orEmpty()
        return weight + if (set.exerciseKind == ExerciseKind.HOLD) {
            set.durationSeconds?.let(HoldExercise::time) ?: ctx.getString(R.string.hold_time_unentered)
        } else {
            set.performedReps?.let { ctx.getString(R.string.unit_reps_format, it) }
                ?: ctx.getString(R.string.notif_reps_unentered)
        }
    }

    fun progressionReason(context: Context, reason: CoachReason?): String? {
        if (reason == null) return null
        val ctx = AppLanguage.wrap(context)
        return when (reason) {
            CoachReason.BODYWEIGHT_ADD_REP -> ctx.getString(R.string.prog_reason_bodyweight_add_rep)
            CoachReason.ALL_TOP -> ctx.getString(R.string.prog_reason_all_top)
            CoachReason.BELOW_MIN -> ctx.getString(R.string.prog_reason_below_min)
            CoachReason.ADD_REP -> ctx.getString(R.string.prog_reason_add_rep)
            CoachReason.HR_HIGH -> ctx.getString(R.string.rest_reason_hr_high)
            CoachReason.NEAR_FAILURE -> ctx.getString(R.string.rest_reason_near_failure)
        }
    }
}
