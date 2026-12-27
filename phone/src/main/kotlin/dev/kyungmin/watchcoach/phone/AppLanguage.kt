package dev.kyungmin.watchcoach.phone

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * "zh-Hant" or "zh-Hans" for a Chinese locale: the script decides when it is given; otherwise Taiwan, Hong Kong and
 * Macau read Traditional and everyone else (mainland, Singapore, Malaysia, overseas) reads Simplified.
 */
internal fun chineseTag(locale: Locale): String = when {
    locale.script.equals("Hant", ignoreCase = true) -> "zh-Hant"
    locale.script.equals("Hans", ignoreCase = true) -> "zh-Hans"
    locale.country.uppercase(Locale.ROOT) in setOf("TW", "HK", "MO") -> "zh-Hant"
    else -> "zh-Hans"
}

enum class AppLanguageChoice(val tag: String) {
    SYSTEM(""),
    KO("ko"),
    EN("en"),
    JA("ja"),
    ES("es"),
    DE("de"),
    PT_BR("pt-BR"),
    ZH_HANS("zh-Hans"),
    ZH_HANT("zh-Hant");

    fun toLocale(): Locale? = when (this) {
        SYSTEM -> null
        KO -> Locale.KOREAN
        EN -> Locale.ENGLISH
        JA -> Locale.JAPANESE
        ES -> Locale.forLanguageTag("es")
        DE -> Locale.GERMAN
        PT_BR -> Locale.forLanguageTag("pt-BR")
        ZH_HANS, ZH_HANT -> Locale.forLanguageTag(tag)
    }

    companion object {
        fun fromTag(tag: String?): AppLanguageChoice {
            val clean = tag?.trim().orEmpty()
            if (clean.isEmpty()) return SYSTEM
            entries.firstOrNull { it.tag.equals(clean, ignoreCase = true) }?.let { return it }
            val primary = clean.substringBefore('-').substringBefore('_').lowercase(Locale.ROOT)
            return when (primary) {
                "ko" -> KO
                "en" -> EN
                "ja" -> JA
                "es" -> ES
                "de" -> DE
                "pt" -> PT_BR
                "zh" -> if (chineseTag(Locale.forLanguageTag(clean.replace('_', '-'))) == ZH_HANT.tag) ZH_HANT else ZH_HANS
                else -> SYSTEM
            }
        }
    }
}

/**
 * App-wide language selection:
 * - Android 13+ (API 33+): system [LocaleManager] is the only source of truth, so a choice made in Android's
 *   "App languages" replaces an earlier in-app one; Android localizes the resources itself.
 * - Android 10-12 (API 29-32): backed by SharedPreferences + [wrap] on activities, services, and notifications.
 * - Unsupported system languages always resolve to English.
 */
object AppLanguage {
    private const val PREFS = "app-language"
    private const val KEY_TAG = "tag"
    /** Set once the saved tag has been handed to [LocaleManager]; from then on it is never read on Android 13+. */
    private const val KEY_SYSTEM_OWNS = "system-owns"
    private const val KEY_CHECKED_TAG = "checked-tag"
    private val listeners = mutableSetOf<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        synchronized(listeners) { listeners += listener }
    }

    fun removeListener(listener: () -> Unit) {
        synchronized(listeners) { listeners -= listener }
    }

    fun choice(context: Context): AppLanguageChoice {
        val prefs = prefs(context)
        val saved = AppLanguageChoice.fromTag(prefs.getString(KEY_TAG, ""))
        if (Build.VERSION.SDK_INT < 33) return saved
        val lm = context.getSystemService(LocaleManager::class.java) ?: return saved
        val appLocales = runCatching { lm.applicationLocales }.getOrNull() ?: return saved
        if (!prefs.getBoolean(KEY_SYSTEM_OWNS, false)) {
            // A choice saved on Android 12 or earlier moves to the system once, unless one is already there.
            val migrate = appLocales.isEmpty && saved != AppLanguageChoice.SYSTEM
            if (migrate && runCatching { lm.applicationLocales = LocaleList.forLanguageTags(saved.tag) }.isFailure) return saved
            prefs.edit().putBoolean(KEY_SYSTEM_OWNS, true).apply()
            if (migrate) return saved
        }
        return if (appLocales.isEmpty) AppLanguageChoice.SYSTEM else AppLanguageChoice.fromTag(appLocales[0].toLanguageTag())
    }

    fun choose(context: Context, choice: AppLanguageChoice): Boolean {
        val saved = prefs(context).edit().putString(KEY_TAG, choice.tag).commit()
        if (!saved) return false
        if (Build.VERSION.SDK_INT >= 33) {
            runCatching {
                val lm = context.getSystemService(LocaleManager::class.java)
                val list = if (choice == AppLanguageChoice.SYSTEM) LocaleList.getEmptyLocaleList()
                else LocaleList.forLanguageTags(choice.tag)
                lm?.applicationLocales = list
                if (lm != null) prefs(context).edit().putBoolean(KEY_SYSTEM_OWNS, true).apply()
            }
        }
        val snapshot = synchronized(listeners) { listeners.toList() }
        snapshot.forEach { it() }
        return true
    }

    private fun prefs(context: Context) =
        (context.applicationContext ?: context).getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** True when the language differs from the last call, e.g. changed in Android settings; the watch needs telling. */
    fun languageChangedSinceLastCheck(context: Context): Boolean {
        val tag = effectiveTag(context)
        val previous = prefs(context).getString(KEY_CHECKED_TAG, null)
        if (previous == tag) return false
        prefs(context).edit().putString(KEY_CHECKED_TAG, tag).apply()
        return previous != null
    }

    /** Resolves an explicit choice or system locale list into one of the 8 supported locales (unsupported -> en). */
    fun resolveLocale(choice: AppLanguageChoice, systemLocales: List<Locale>): Locale {
        choice.toLocale()?.let { return it }
        for (loc in systemLocales) {
            when (loc.language.lowercase(Locale.ROOT)) {
                "ko" -> return Locale.KOREAN
                "en" -> return Locale.ENGLISH
                "ja" -> return Locale.JAPANESE
                "es" -> return Locale.forLanguageTag("es")
                "de" -> return Locale.GERMAN
                "pt" -> return Locale.forLanguageTag("pt-BR")
                "zh" -> return Locale.forLanguageTag(chineseTag(loc))
            }
        }
        return Locale.ENGLISH
    }

    fun effectiveLocale(context: Context): Locale {
        val cfg = context.resources?.configuration
        val sys = buildList {
            if (cfg != null) {
                val locales = cfg.locales
                for (i in 0 until locales.size()) add(locales[i])
            }
            add(Locale.getDefault())
        }
        return resolveLocale(choice(context), sys)
    }

    /** Canonical BCP-47 tag sent to the watch and 3D viewer: ko, en, ja, es, de, pt-BR, zh-Hans, or zh-Hant. */
    fun effectiveTag(context: Context): String = tagForLocale(effectiveLocale(context))

    fun tagForLocale(locale: Locale): String = when (locale.language.lowercase(Locale.ROOT)) {
        "ko" -> "ko"
        "ja" -> "ja"
        "es" -> "es"
        "de" -> "de"
        "pt" -> "pt-BR"
        "zh" -> chineseTag(locale)
        else -> "en"
    }

    /** Wraps an Activity/Service/Receiver context so Android 10-12 resolves matching resources. */
    fun wrap(base: Context): Context {
        val selected = runCatching { choice(base) }.getOrDefault(AppLanguageChoice.SYSTEM)
        val systemLocales = base.resources?.configuration?.locales?.let { list -> (0 until list.size()).map { list[it] } }.orEmpty()
        LabText.korean = resolveLocale(selected, systemLocales).language == "ko"

        // A Chinese locale without a script (zh-MY) can be matched to the wrong one by Android, so name the script.
        val own = base.resources?.configuration?.locales?.takeIf { !it.isEmpty }?.get(0)
        if (selected == AppLanguageChoice.SYSTEM && own != null && own.language == "zh" && own.script.isEmpty()) {
            val config = Configuration(base.resources.configuration)
            config.setLocales(LocaleList(Locale.Builder().setLocale(own).setScript(chineseTag(own).substringAfter('-')).build()))
            return base.createConfigurationContext(config)
        }

        // Android 13+ applies the app language itself; an override here would pin a service to an older choice.
        if (Build.VERSION.SDK_INT >= 33) return base
        val target = resolveLocale(selected, systemLocales)
        val current = base.resources?.configuration?.locales?.takeIf { !it.isEmpty }?.get(0)
        if (current != null && tagForLocale(current) == tagForLocale(target) && current.language == target.language) {
            return base
        }
        val config = Configuration(base.resources.configuration)
        config.setLocales(LocaleList(target))
        return base.createConfigurationContext(config)
    }

    fun displayLabel(context: Context, choice: AppLanguageChoice): String = when (choice) {
        AppLanguageChoice.SYSTEM -> context.getString(R.string.lang_system)
        AppLanguageChoice.KO -> context.getString(R.string.lang_korean)
        AppLanguageChoice.EN -> context.getString(R.string.lang_english)
        AppLanguageChoice.JA -> context.getString(R.string.lang_japanese)
        AppLanguageChoice.ES -> context.getString(R.string.lang_spanish)
        AppLanguageChoice.DE -> context.getString(R.string.lang_german)
        AppLanguageChoice.PT_BR -> context.getString(R.string.lang_portuguese_br)
        AppLanguageChoice.ZH_HANS -> context.getString(R.string.lang_chinese_simplified)
        AppLanguageChoice.ZH_HANT -> context.getString(R.string.lang_chinese_traditional)
    }
}
