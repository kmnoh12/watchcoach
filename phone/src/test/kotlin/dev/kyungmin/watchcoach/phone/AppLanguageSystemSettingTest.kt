package dev.kyungmin.watchcoach.phone

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Android 13+: whichever language was picked last, in the app or in Android settings, wins. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ko-rKR")
class AppLanguageSystemSettingTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val system get() = context.getSystemService(LocaleManager::class.java)
    private val tags = listOf("ko", "en", "de", "es", "pt-BR")

    private fun androidSettings(tag: String) {
        system.applicationLocales = if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
    }

    @Test fun aLaterAndroidSettingsChoiceReplacesTheInAppOne() {
        for (tag in tags) {
            assertTrue(AppLanguage.choose(context, AppLanguageChoice.JA))
            androidSettings(tag)
            assertEquals(AppLanguageChoice.fromTag(tag), AppLanguage.choice(context))
            assertEquals(tag, AppLanguage.effectiveTag(context))
            // Android already localizes the resources; an app override would pin an older language.
            assertSame(context, AppLanguage.wrap(context))
        }
        androidSettings("")
        assertEquals(AppLanguageChoice.SYSTEM, AppLanguage.choice(context))
        assertEquals("ko", AppLanguage.effectiveTag(context))
        assertSame(context, AppLanguage.wrap(context))
    }

    @Test fun aChoiceSavedBeforeAndroid13MovesToTheSystemOnce() {
        for (tag in tags) {
            context.getSharedPreferences("app-language", Context.MODE_PRIVATE).edit().clear().putString("tag", tag).commit()
            androidSettings("")
            assertEquals(AppLanguageChoice.fromTag(tag), AppLanguage.choice(context))
            assertEquals(tag, system.applicationLocales.toLanguageTags())
            androidSettings("")
            assertEquals(AppLanguageChoice.SYSTEM, AppLanguage.choice(context))
        }
    }

    @Test fun theWatchIsToldOnlyWhenTheLanguageChanged() {
        assertTrue(AppLanguage.choose(context, AppLanguageChoice.SYSTEM))
        assertFalse(AppLanguage.languageChangedSinceLastCheck(context))
        for (tag in listOf("en", "de", "es", "pt-BR", "ko")) {
            androidSettings(tag)
            assertTrue(tag, AppLanguage.languageChangedSinceLastCheck(context))
            assertFalse(tag, AppLanguage.languageChangedSinceLastCheck(context))
        }
    }
}
