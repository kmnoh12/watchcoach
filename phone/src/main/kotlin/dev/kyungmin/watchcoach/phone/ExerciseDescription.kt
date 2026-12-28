package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.ExerciseKind

/**
 * [name] with the topic particle its last syllable takes: 은 after a final consonant, 는 without one. A closing
 * "(핀식)" is not read for the particle. A name that does not end in Hangul shows both forms, since its reading is unknown.
 */
internal fun withTopicParticle(name: String): String {
    val last = name.replace(Regex("(\\s*\\([^()]*\\))+\\s*$"), "").trimEnd().lastOrNull()
    return name + when {
        last == null || last !in '가'..'힣' -> "은(는)"
        (last - '가') % 28 != 0 -> "은"
        else -> "는"
    }
}

private fun openDescriptionAsset(context: Context, path: String): String? =
    runCatching { context.assets.open(path).bufferedReader().use { it.readText().trimEnd() } }.getOrNull()

/**
 * The how-to text shown on the info screen:
 *   descriptions/<lang>/<exerciseId>.txt -> descriptions/en/<exerciseId>.txt -> descriptions/<exerciseId>.txt
 * Falls back to [genericDescription] when an exercise has no file (e.g. pull_up and custom exercises).
 */
internal fun exerciseDescription(context: Context, exercise: ExerciseDefinition): String {
    val ctx = AppLanguage.wrap(context)
    val lang = ctx.getString(R.string.i18n_active_lang)
    if (lang != "ko") {
        openDescriptionAsset(ctx, "descriptions/$lang/${exercise.id}.txt")?.let { return it }
        if (lang != "en") {
            openDescriptionAsset(ctx, "descriptions/en/${exercise.id}.txt")?.let { return it }
        }
    }
    if (lang == "ko" || exercise.id != "pull_up") {
        openDescriptionAsset(ctx, "descriptions/${exercise.id}.txt")?.let { return it }
    }
    return genericDescription(ctx, exercise)
}

/** Pull-ups, then the fallback for custom exercises. Timed holds and bodyweight work get their own wording: no repetitions, no weights. */
internal fun genericDescription(context: Context, exercise: ExerciseDefinition): String {
    val ctx = AppLanguage.wrap(context)
    exercise.cardioMachine?.let { machine ->
        return dev.kyungmin.watchcoach.core.CardioSettings(machine).metrics(ctx, true)
            .joinToString(" · ") { (label, value) -> "$label $value" }
    }
    if (exercise.id == "pull_up") return ctx.getString(R.string.desc_pull_up)
    val displayName = DisplayLabels.exerciseName(ctx, exercise)
    val subject = if (DisplayLabels.isKorean(ctx)) withTopicParticle(displayName) else displayName
    val muscles = DisplayLabels.muscleLine(ctx, exercise.muscles)
    val resId = when {
        exercise.kind == ExerciseKind.HOLD -> R.string.desc_generic_hold
        exercise.equipment == "맨몸" -> R.string.desc_generic_bodyweight
        else -> R.string.desc_generic_weighted
    }
    return ctx.getString(resId, subject, muscles)
}
