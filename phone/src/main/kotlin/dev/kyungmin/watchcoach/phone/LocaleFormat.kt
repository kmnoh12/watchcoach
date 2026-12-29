package dev.kyungmin.watchcoach.phone

import android.content.Context
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.floor

/**
 * Locale-aware formatting and parsing for dates, weekdays, decimals, and default weight units.
 * Internal storage and wire protocols stay unchanged (dot decimals, Monday-first calculations).
 */
object LocaleFormat {
    fun activeLocale(context: Context?): Locale {
        if (context == null) return Locale.getDefault()
        val resLang = runCatching {
            val id = context.resources.getIdentifier("i18n_active_lang", "string", context.packageName)
            if (id != 0) context.resources.getString(id) else null
        }.getOrNull()
        return when (resLang) {
            "ko" -> Locale.KOREA
            "en" -> Locale.US
            "ja" -> Locale.JAPAN
            "es" -> Locale.forLanguageTag("es-ES")
            "de" -> Locale.GERMANY
            "pt-BR" -> Locale.forLanguageTag("pt-BR")
            "zh-Hans" -> Locale.SIMPLIFIED_CHINESE
            "zh-Hant" -> Locale.TRADITIONAL_CHINESE
            else -> context.resources?.configuration?.locales?.takeIf { !it.isEmpty }?.get(0) ?: Locale.getDefault()
        }
    }

    /** German, Spanish, and Brazilian Portuguese use a decimal comma for display and input. */
    fun usesDecimalComma(locale: Locale): Boolean =
        locale.language.lowercase(Locale.ROOT) in setOf("de", "es", "pt")

    fun decimalSeparator(locale: Locale): Char = if (usesDecimalComma(locale)) ',' else '.'

    /** Converts stored dot-decimal string (e.g. "62.5") for localized display ("62,5" in de/es/pt). */
    fun localizeDecimalString(dotDecimal: String, locale: Locale): String =
        if (usesDecimalComma(locale)) dotDecimal.replace('.', ',') else dotDecimal

    /** Normalizes either comma or dot input into canonical dot-decimal storage text. */
    fun canonicalDecimalString(input: String): String = input.trim().replace(',', '.')

    /** Parses a user-entered decimal number accepting either '.' or ','. */
    fun parseDecimal(input: String): Double? = canonicalDecimalString(input).toDoubleOrNull()

    fun formatDecimal(value: Double, locale: Locale, maxDecimals: Int = 1): String {
        val pattern = if (maxDecimals <= 0) "#,##0" else "#,##0." + "#".repeat(maxDecimals)
        return DecimalFormat(pattern, DecimalFormatSymbols.getInstance(locale)).format(value)
    }

    fun formatWeight(value: Double, locale: Locale): String {
        val clean = if (value == floor(value)) value.toLong().toString()
        else DecimalFormat("0.#", DecimalFormatSymbols.getInstance(locale)).format(value)
        return clean
    }

    fun formatFixed1(value: Double, locale: Locale): String =
        String.format(locale, "%.1f", value)

    fun formatSignedPercent1(value: Double, locale: Locale): String =
        String.format(locale, "%+.1f%%", value)

    fun formatInteger(value: Double, locale: Locale): String =
        String.format(locale, "%,.0f", value)

    fun formatInteger(value: Long, locale: Locale): String =
        NumberFormat.getIntegerInstance(locale).format(value)

    fun formatKilos(value: Double, locale: Locale): String =
        String.format(locale, "%.1fk", value / 1000.0)

    fun formatStorageBytes(bytes: Long, locale: Locale): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "${formatInteger(safe, locale)} B"
            safe < 1024L * 1024L -> "${formatDecimal(safe / 1024.0, locale, if (safe < 10L * 1024L) 1 else 0)} KB"
            safe < 1024L * 1024L * 1024L -> "${formatFixed1(safe / (1024.0 * 1024.0), locale)} MB"
            else -> "${formatDecimal(safe / (1024.0 * 1024.0 * 1024.0), locale, 2)} GB"
        }
    }

    /** Monday-first 7 weekday labels (keeps exact Korean single-char "월".."일"). */
    fun weekdayShorts(locale: Locale): List<String> = when (locale.language.lowercase(Locale.ROOT)) {
        "ko" -> listOf("월", "화", "수", "목", "금", "토", "일")
        "ja" -> listOf("月", "火", "水", "木", "金", "土", "日")
        "zh" -> listOf("一", "二", "三", "四", "五", "六", "日")
        else -> DayOfWeek.entries.map { day ->
            day.getDisplayName(TextStyle.SHORT_STANDALONE, locale).removeSuffix(".")
        }
    }

    /** Sunday-first 7 calendar header weekday labels. */
    fun calendarWeekdaysSundayFirst(locale: Locale): List<String> = when (locale.language.lowercase(Locale.ROOT)) {
        "ko" -> listOf("일", "월", "화", "수", "목", "금", "토")
        "ja" -> listOf("日", "月", "火", "水", "木", "金", "土")
        "zh" -> listOf("日", "一", "二", "三", "四", "五", "六")
        "en" -> (listOf(DayOfWeek.SUNDAY) + DayOfWeek.entries.take(6))
            .map { it.getDisplayName(TextStyle.NARROW_STANDALONE, locale) }
        else -> weekdayShorts(locale).let { listOf(it.last()) + it.dropLast(1) }
    }

    /** Full weekday name for 0=Monday .. 6=Sunday. */
    fun weekdayFull(dayIndex0Mon: Int, locale: Locale): String {
        val dow = DayOfWeek.of((dayIndex0Mon % 7) + 1)
        return dow.getDisplayName(TextStyle.FULL_STANDALONE, locale)
    }

    fun formatMonthTitle(ym: YearMonth, locale: Locale): String = when (locale.language.lowercase(Locale.ROOT)) {
        "ko" -> "${ym.year}년 ${ym.monthValue}월"
        "ja" -> "${ym.year}年${ym.monthValue}月"
        "zh" -> "${ym.year}年${ym.monthValue}月"
        else -> ym.atDay(1).format(DateTimeFormatter.ofPattern("LLLL yyyy", locale))
            .replaceFirstChar { it.titlecase(locale) }
    }

    fun formatMonthShort(month: Int, locale: Locale): String = when (locale.language.lowercase(Locale.ROOT)) {
        "ko" -> "${month}월"
        "ja" -> "${month}月"
        "zh" -> "${month}月"
        else -> LocalDate.of(2026, month.coerceIn(1, 12), 1)
            .format(DateTimeFormatter.ofPattern("MMM", locale))
            .removeSuffix(".")
            .replaceFirstChar { it.titlecase(locale) }
    }

    fun formatFullDateTime(zdt: ZonedDateTime, locale: Locale): String = when (locale.language.lowercase(Locale.ROOT)) {
        "ko" -> zdt.format(DateTimeFormatter.ofPattern("yyyy년 M월 d일 EEEE · a h:mm", Locale.KOREA))
        "ja" -> zdt.format(DateTimeFormatter.ofPattern("yyyy年M月d日(E) · H:mm", Locale.JAPAN))
        "de" -> zdt.format(DateTimeFormatter.ofPattern("EEEE, d. MMM yyyy · HH:mm", Locale.GERMANY))
        "es" -> zdt.format(DateTimeFormatter.ofPattern("EEEE, d MMM yyyy · H:mm", Locale.forLanguageTag("es-ES")))
        "pt" -> zdt.format(DateTimeFormatter.ofPattern("EEEE, d 'de' MMM 'de' yyyy · HH:mm", Locale.forLanguageTag("pt-BR")))
        "zh" -> zdt.format(DateTimeFormatter.ofPattern("yyyy年M月d日 EEEE · H:mm", locale))
        else -> zdt.format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy · h:mm a", Locale.US))
    }

    fun formatShortDateTime(zdt: ZonedDateTime, locale: Locale): String = when (locale.language.lowercase(Locale.ROOT)) {
        "ko" -> zdt.format(DateTimeFormatter.ofPattern("M월 d일 EEEE · a h:mm", Locale.KOREA))
        "ja" -> zdt.format(DateTimeFormatter.ofPattern("M月d日(E) · H:mm", Locale.JAPAN))
        "de" -> zdt.format(DateTimeFormatter.ofPattern("E, d. MMM · HH:mm", Locale.GERMANY))
        "es" -> zdt.format(DateTimeFormatter.ofPattern("E, d MMM · H:mm", Locale.forLanguageTag("es-ES")))
        "pt" -> zdt.format(DateTimeFormatter.ofPattern("E, d MMM · HH:mm", Locale.forLanguageTag("pt-BR")))
        "zh" -> zdt.format(DateTimeFormatter.ofPattern("M月d日 EEEE · H:mm", locale))
        else -> zdt.format(DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a", Locale.US))
    }

    fun formatFatigueDate(zdt: ZonedDateTime, locale: Locale): String = when (locale.language.lowercase(Locale.ROOT)) {
        "ko" -> zdt.format(DateTimeFormatter.ofPattern("M월 d일 (E) H시", Locale.KOREAN))
        "ja" -> zdt.format(DateTimeFormatter.ofPattern("M月d日(E) H時", Locale.JAPAN))
        "de" -> zdt.format(DateTimeFormatter.ofPattern("E, d. MMM HH:00", Locale.GERMANY))
        "es" -> zdt.format(DateTimeFormatter.ofPattern("E, d MMM H:00", Locale.forLanguageTag("es-ES")))
        "pt" -> zdt.format(DateTimeFormatter.ofPattern("E, d MMM HH:00", Locale.forLanguageTag("pt-BR")))
        "zh" -> zdt.format(DateTimeFormatter.ofPattern(if (chineseTag(locale) == "zh-Hant") "M月d日(E) H時" else "M月d日(E) H时", locale))
        else -> zdt.format(DateTimeFormatter.ofPattern("EEE, MMM d · h a", Locale.US))
    }

    fun formatRecordDate(date: LocalDate, locale: Locale): String = when (locale.language.lowercase(Locale.ROOT)) {
        "ko" -> date.format(DateTimeFormatter.ofPattern("M월 d일 (E)", Locale.KOREAN))
        "ja" -> date.format(DateTimeFormatter.ofPattern("M月d日(E)", Locale.JAPAN))
        "de" -> date.format(DateTimeFormatter.ofPattern("E, d. MMM", Locale.GERMANY))
        "es" -> date.format(DateTimeFormatter.ofPattern("E, d MMM", Locale.forLanguageTag("es-ES")))
        "pt" -> date.format(DateTimeFormatter.ofPattern("E, d MMM", Locale.forLanguageTag("pt-BR")))
        "zh" -> date.format(DateTimeFormatter.ofPattern("M月d日(E)", locale))
        else -> date.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US))
    }

    fun formatWeekSpan(start: LocalDate, end: LocalDate, locale: Locale): String = when (locale.language.lowercase(Locale.ROOT)) {
        "ko", "ja", "zh" -> "${start.monthValue}.${start.dayOfMonth}–${end.monthValue}.${end.dayOfMonth}"
        "de", "es", "pt" -> "${formatMonthDay(start, locale)}–${formatMonthDay(end, locale)}"
        else -> "${start.format(DateTimeFormatter.ofPattern("MMM d", locale))}–${end.format(DateTimeFormatter.ofPattern("MMM d", locale))}"
    }

    fun formatMonthDay(date: LocalDate, locale: Locale): String = when (locale.language.lowercase(Locale.ROOT)) {
        "ko" -> "${date.monthValue}월 ${date.dayOfMonth}일"
        "ja" -> "${date.monthValue}月${date.dayOfMonth}日"
        "de" -> date.format(DateTimeFormatter.ofPattern("d. MMM", Locale.GERMANY))
        "es" -> date.format(DateTimeFormatter.ofPattern("d MMM", Locale.forLanguageTag("es-ES")))
        "pt" -> date.format(DateTimeFormatter.ofPattern("d MMM", Locale.forLanguageTag("pt-BR")))
        "zh" -> "${date.monthValue}月${date.dayOfMonth}日"
        else -> date.format(DateTimeFormatter.ofPattern("MMM d", Locale.US))
    }

    /** First-time default weight unit by region: US uses pounds, others default to kg. */
    fun defaultWeightUnitIsPounds(locale: Locale = Locale.getDefault()): Boolean =
        locale.country.uppercase(Locale.ROOT) in setOf("US", "LR", "MM")
}
