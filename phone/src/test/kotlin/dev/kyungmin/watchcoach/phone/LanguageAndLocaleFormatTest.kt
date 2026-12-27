package dev.kyungmin.watchcoach.phone

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import dev.kyungmin.watchcoach.core.WearSync
import dev.kyungmin.watchcoach.phone.ui.SetValueEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LanguageAndLocaleFormatTest {
    @Test
    fun unsupportedSystemLanguagesResolveToEnglish() {
        assertEquals(Locale.ENGLISH, AppLanguage.resolveLocale(AppLanguageChoice.SYSTEM, listOf(Locale.FRENCH)))
        assertEquals(Locale.ENGLISH, AppLanguage.resolveLocale(AppLanguageChoice.SYSTEM, listOf(Locale.FRENCH, Locale.ITALIAN)))
        assertEquals(Locale.ENGLISH, AppLanguage.resolveLocale(AppLanguageChoice.SYSTEM, listOf(Locale.forLanguageTag("ar-SA"))))
        assertEquals(Locale.KOREAN, AppLanguage.resolveLocale(AppLanguageChoice.SYSTEM, listOf(Locale.KOREA)))
        assertEquals(Locale.GERMAN, AppLanguage.resolveLocale(AppLanguageChoice.SYSTEM, listOf(Locale.GERMANY)))
        assertEquals(Locale.JAPANESE, AppLanguage.resolveLocale(AppLanguageChoice.SYSTEM, listOf(Locale.JAPAN)))
        assertEquals("pt-BR", AppLanguage.tagForLocale(AppLanguage.resolveLocale(AppLanguageChoice.SYSTEM, listOf(Locale.forLanguageTag("pt-PT")))))
        assertEquals(Locale.GERMAN, AppLanguage.resolveLocale(AppLanguageChoice.DE, listOf(Locale.KOREA)))
    }

    @Test
    fun decimalCommaDisplayAndParsingKeepCanonicalDotStorage() {
        assertTrue(LocaleFormat.usesDecimalComma(Locale.GERMANY))
        assertTrue(LocaleFormat.usesDecimalComma(Locale.forLanguageTag("es-ES")))
        assertTrue(LocaleFormat.usesDecimalComma(Locale.forLanguageTag("pt-BR")))
        assertFalse(LocaleFormat.usesDecimalComma(Locale.KOREA))
        assertFalse(LocaleFormat.usesDecimalComma(Locale.US))
        assertFalse(LocaleFormat.usesDecimalComma(Locale.JAPAN))

        assertEquals("62,5", LocaleFormat.formatWeight(62.5, Locale.GERMANY))
        assertEquals("62.5", LocaleFormat.formatWeight(62.5, Locale.US))
        assertEquals("60", LocaleFormat.formatWeight(60.0, Locale.GERMANY))

        assertEquals(62.5, LocaleFormat.parseDecimal("62,5")!!, 0.0001)
        assertEquals(62.5, LocaleFormat.parseDecimal("62.5")!!, 0.0001)
        assertEquals("62.5", LocaleFormat.canonicalDecimalString("62,5"))

        // Keypad edit accepts decimal comma and prevents a second separator
        var v = TextFieldValue("52", TextRange(2))
        v = SetValueEdit.type(v, ',')
        v = SetValueEdit.type(v, '5')
        assertEquals("52,5", v.text)
        assertEquals("52,5", SetValueEdit.type(v, ',').text)
        assertEquals("52,5", SetValueEdit.type(v, '.').text)
    }

    @Test
    fun datesWeekdaysAndUnitsFormatAcrossSupportedLocales() {
        val ym = YearMonth.of(2026, 10)
        assertEquals("2026년 10월", LocaleFormat.formatMonthTitle(ym, Locale.KOREA))
        assertEquals("2026年10月", LocaleFormat.formatMonthTitle(ym, Locale.JAPAN))
        assertTrue(LocaleFormat.formatMonthTitle(ym, Locale.US).contains("2026"))
        assertTrue(LocaleFormat.formatMonthTitle(ym, Locale.GERMANY).contains("2026"))

        val zdt = ZonedDateTime.of(2026, 10, 15, 18, 30, 0, 0, ZoneId.of("UTC"))
        for (loc in listOf(Locale.KOREA, Locale.US, Locale.JAPAN, Locale.GERMANY, Locale.forLanguageTag("es-ES"), Locale.forLanguageTag("pt-BR"), Locale.SIMPLIFIED_CHINESE, Locale.TRADITIONAL_CHINESE)) {
            assertEquals(7, LocaleFormat.weekdayShorts(loc).size)
            assertEquals(7, LocaleFormat.calendarWeekdaysSundayFirst(loc).size)
            assertTrue(LocaleFormat.formatFullDateTime(zdt, loc).isNotBlank())
            assertTrue(LocaleFormat.formatShortDateTime(zdt, loc).isNotBlank())
            assertTrue(LocaleFormat.formatFatigueDate(zdt, loc).isNotBlank())
            assertTrue(LocaleFormat.formatRecordDate(LocalDate.of(2026, 10, 15), loc).isNotBlank())
        }

        assertTrue(LocaleFormat.defaultWeightUnitIsPounds(Locale.US))
        assertFalse(LocaleFormat.defaultWeightUnitIsPounds(Locale.KOREA))
        assertFalse(LocaleFormat.defaultWeightUnitIsPounds(Locale.GERMANY))
        assertFalse(LocaleFormat.defaultWeightUnitIsPounds(Locale.JAPAN))
    }

    @Test
    fun heartbeatCarriesPhoneLanguageAndStaysBackwardCompatible() {
        val hb = WearSync.heartbeat("phone", compactRest = true, detectors = setOf("d1"), languageTag = "de")
        assertTrue(WearSync.supportsCompactRest(hb))
        assertEquals(setOf("d1"), WearSync.phoneDetectors(hb))
        assertEquals("de", WearSync.phoneLanguage(hb))

        val legacyHb = WearSync.heartbeat("phone", compactRest = true, detectors = setOf("d1"))
        assertTrue(WearSync.supportsCompactRest(legacyHb))
        assertEquals(setOf("d1"), WearSync.phoneDetectors(legacyHb))
        assertNull(WearSync.phoneLanguage(legacyHb))
    }

    @Test
    fun appLanguageChoicePersists() {
        val ctx = RuntimeEnvironment.getApplication()
        assertTrue(AppLanguage.choose(ctx, AppLanguageChoice.DE))
        assertEquals(AppLanguageChoice.DE, AppLanguage.choice(ctx))
        assertEquals("de", AppLanguage.effectiveTag(ctx))
        assertTrue(AppLanguage.choose(ctx, AppLanguageChoice.SYSTEM))
    }

    @Test
    fun chineseRegionsResolveToSimplifiedOrTraditional() {
        val app = RuntimeEnvironment.getApplication()
        val expected = mapOf(
            "zh" to "zh-Hans", "zh-CN" to "zh-Hans", "zh-SG" to "zh-Hans", "zh-MY" to "zh-Hans", "zh-US" to "zh-Hans",
            "zh-TW" to "zh-Hant", "zh-HK" to "zh-Hant", "zh-MO" to "zh-Hant",
            "zh-Hans-HK" to "zh-Hans", "zh-Hant-CN" to "zh-Hant",
        )
        for ((tag, want) in expected) {
            val locale = Locale.forLanguageTag(tag)
            assertEquals(tag, want, AppLanguage.tagForLocale(AppLanguage.resolveLocale(AppLanguageChoice.SYSTEM, listOf(locale))))
            // The text an activity actually shows on a phone set to this language.
            val config = android.content.res.Configuration(app.resources.configuration).apply { setLocales(android.os.LocaleList(locale)) }
            val context = AppLanguage.wrap(app.createConfigurationContext(config))
            assertEquals(tag, want, context.getString(R.string.i18n_active_lang))
            assertEquals(tag, if (want == "zh-Hant") "繁體中文" else "简体中文",
                context.getString(if (want == "zh-Hant") R.string.lang_chinese_traditional else R.string.lang_chinese_simplified))
        }
        assertEquals(AppLanguageChoice.ZH_HANT, AppLanguageChoice.fromTag("zh-HK"))
        assertEquals(AppLanguageChoice.ZH_HANS, AppLanguageChoice.fromTag("zh-SG"))
        assertEquals(AppLanguageChoice.ZH_HANT, AppLanguageChoice.fromTag("zh-Hant-TW"))
        assertEquals("zh-Hans", AppLanguage.tagForLocale(AppLanguageChoice.ZH_HANS.toLocale()!!))
        assertEquals("zh-Hant", AppLanguage.tagForLocale(AppLanguageChoice.ZH_HANT.toLocale()!!))
        assertEquals("2026年10月", LocaleFormat.formatMonthTitle(YearMonth.of(2026, 10), Locale.TRADITIONAL_CHINESE))
    }
}
