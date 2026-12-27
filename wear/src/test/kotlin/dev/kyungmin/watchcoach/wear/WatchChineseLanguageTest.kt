package dev.kyungmin.watchcoach.wear

import android.content.res.Configuration
import android.os.LocaleList
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchChineseLanguageTest {
    @Test
    fun chineseRegionsResolveToSimplifiedOrTraditional() {
        val app = RuntimeEnvironment.getApplication()
        val expected = mapOf(
            "zh-CN" to "zh-Hans", "zh-SG" to "zh-Hans", "zh-MY" to "zh-Hans",
            "zh-TW" to "zh-Hant", "zh-HK" to "zh-Hant", "zh-MO" to "zh-Hant",
        )
        for ((tag, want) in expected) {
            assertEquals(tag, want, WatchLanguage.normalizeSupported(tag))
            val config = Configuration(app.resources.configuration).apply { setLocales(LocaleList(Locale.forLanguageTag(tag))) }
            assertEquals(tag, want, WatchLanguage.wrap(app.createConfigurationContext(config)).getString(R.string.i18n_active_lang))
        }
    }
}
