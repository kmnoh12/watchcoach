package dev.kyungmin.watchcoach.phone

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal object ResultTextExport {
    fun save(context: Context, sessionId: String): Result<Unit> = runCatching {
        val store = FinishedWorkoutStore(context)
        val record = store.evidenceForSessions(setOf(sessionId)).single()
        val text = format(context, record, store.usePounds(sessionId))
        val title = DisplayLabels.title(context, record.title).trim().replace(Regex("[\\\\/:*?\"<>|\\s]+"), "-").take(24).ifBlank { context.getString(R.string.save_workout_fallback) }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "${context.getString(R.string.save_folder)}-$title-${System.currentTimeMillis()}.txt")
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + context.getString(R.string.save_folder))
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Cannot create text file")
        try {
            val stream = resolver.openOutputStream(uri) ?: error("Cannot open text file")
            stream.bufferedWriter(Charsets.UTF_8).use { it.write(text) }
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) > 0)
        } catch (error: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
    }

    internal fun format(context: Context, record: FinishedWorkoutStore.Evidence, pounds: Boolean): String = buildString {
        val done = record.snapshot.plannedSets.filter { it.completed }
        val unit = if (pounds) "lb" else "kg"
        val locale = LocaleFormat.activeLocale(context)
        fun weight(kg: Double): String {
            val value = kg * if (pounds) 2.20462 else 1.0
            return if (value % 1.0 == 0.0) value.toLong().toString() else String.format(locale, "%.1f", value)
        }
        appendLine(DisplayLabels.title(context, record.title))
        val date = Instant.ofEpochMilli(record.snapshot.startedAtMs).atZone(ZoneId.systemDefault())
        appendLine(if (locale.language in setOf("ko", "en")) date.format(DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm"))
            else LocaleFormat.formatFullDateTime(date, locale))
        val count = done.count { it.cardioSettings == null }
        if (count > 0) appendLine(context.countText(R.plurals.records_duration_sets, count, record.minutes, count))
        done.groupBy { it.exerciseIndex }.values.forEach { sets ->
            appendLine()
            appendLine(DisplayLabels.exerciseName(context, sets.first().exerciseId, sets.first().exerciseName.ifBlank { context.getString(R.string.stats_workouts) }))
            sets.sortedBy { it.setIndex }.forEachIndexed { index, set ->
                set.cardioRecord?.let {
                    appendLine(it.summary(context))
                    return@forEachIndexed
                }
                val type = SetType.entries.firstOrNull { it.storageValue == set.setType }
                val label = if (set.setType == "NORMAL") context.getString(R.string.set_number_label, (index + 1).toString()) else context.getString(R.string.record_set_with_type, index + 1, type?.let { DisplayLabels.setType(context, it) } ?: set.setType)
                val load = set.weightKg?.let { "${weight(it)} $unit" } ?: context.getString(R.string.record_weight_missing)
                val reps = if (set.exerciseKind == dev.kyungmin.watchcoach.core.ExerciseKind.HOLD) set.durationSeconds?.let(dev.kyungmin.watchcoach.core.HoldExercise::time) ?: context.getString(R.string.hold_time_unentered) else set.performedReps?.let { context.countText(R.plurals.count_reps, it) } ?: context.getString(R.string.notif_reps_unentered)
                appendLine("$label · $load × $reps${set.rpe?.takeIf { it.isNotBlank() }?.let { " · RPE $it" }.orEmpty()}")
            }
        }
    }
}
