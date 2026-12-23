package dev.kyungmin.watchcoach.phone

/** Laboratory (calibration and verification) screens ship in Korean and English only. */
internal object LabText {
    /** Set by [AppLanguage.wrap]; every other supported language reads the English text. */
    @Volatile var korean: Boolean = true
}

internal fun lab(korean: String, english: String): String = if (LabText.korean) korean else english

internal val dev.kyungmin.watchcoach.core.NonRepReason.labLabel: String
    get() = lab(label, when (this) {
        dev.kyungmin.watchcoach.core.NonRepReason.PREPARATION -> "Setup movement"
        dev.kyungmin.watchcoach.core.NonRepReason.PARTIAL_REPETITION -> "Partial rep · no return"
        dev.kyungmin.watchcoach.core.NonRepReason.HOLD -> "Mid-set pause"
        dev.kyungmin.watchcoach.core.NonRepReason.PUTTING_DOWN -> "Putting weight down"
        dev.kyungmin.watchcoach.core.NonRepReason.OCCLUDED -> "Hidden from view"
    })
