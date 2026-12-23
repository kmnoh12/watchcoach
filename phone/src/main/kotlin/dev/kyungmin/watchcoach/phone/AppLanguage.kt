package dev.kyungmin.watchcoach.phone

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

enum class AppLanguageChoice(val tag: String) {
    SYSTEM(""),
    KO("ko"),
    EN("en"),
    JA("ja"),
    ES("es"),
    DE("de"),
    PT_BR("pt-BR");

    fun toLocale(): Locale? = when (this) {
        SYSTEM -> null
        KO -> Locale.KOREAN
        EN -> Locale.ENGLISH
        JA -> Locale.JAPANESE
        ES -> Locale.forLanguageTag("es")
        DE -> Locale.GERMAN
        PT_BR -> Locale.forLanguageTag("pt-BR")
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
                else -> SYSTEM
            }
        }
    }
}

/**
 * App-wide language selection:
 * - Android 13+ (API 33+): backed by system [LocaleManager] (syncs automatically with system "App languages").
 * - Android 10-12 (API 29-32): backed by SharedPreferences + [wrap] on activities, services, and notifications.
 * - Unsupported system languages always resolve to English.
 */
object AppLanguage {
    private const val PREFS = "app-language"
    private const val KEY_TAG = "tag"
    private val listeners = mutableSetOf<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        synchronized(listeners) { listeners += listener }
    }

    fun removeListener(listener: () -> Unit) {
        synchronized(listeners) { listeners -= listener }
    }

    fun choice(context: Context): AppLanguageChoice {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33) {
            val lm = context.getSystemService(LocaleManager::class.java)
            val appLocales = runCatching { lm?.applicationLocales }.getOrNull()
            if (appLocales != null && !appLocales.isEmpty) {
                return AppLanguageChoice.fromTag(appLocales[0].toLanguageTag())
            }
            // If LocaleManager says empty (system default), honor empty unless prefs hasn't been synced yet.
            if (lm != null) {
                val stored = prefs.getString(KEY_TAG, null)
                if (stored == null || stored.isEmpty()) return AppLanguageChoice.SYSTEM
            }
        }
        return AppLanguageChoice.fromTag(prefs.getString(KEY_TAG, ""))
    }

    fun choose(context: Context, choice: AppLanguageChoice): Boolean {
        val saved = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_TAG, choice.tag).commit()
        if (!saved) return false
        if (Build.VERSION.SDK_INT >= 33) {
            runCatching {
                val lm = context.getSystemService(LocaleManager::class.java)
                val list = if (choice == AppLanguageChoice.SYSTEM) LocaleList.getEmptyLocaleList()
                else LocaleList.forLanguageTags(choice.tag)
                lm?.applicationLocales = list
            }
        }
        val snapshot = synchronized(listeners) { listeners.toList() }
        snapshot.forEach { it() }
        return true
    }

    /** Resolves an explicit choice or system locale list into one of the 6 supported locales (unsupported -> en). */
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

    /** Canonical BCP-47 tag sent to the watch and 3D viewer: ko, en, ja, es, de, or pt-BR. */
    fun effectiveTag(context: Context): String = tagForLocale(effectiveLocale(context))

    fun tagForLocale(locale: Locale): String = when (locale.language.lowercase(Locale.ROOT)) {
        "ko" -> "ko"
        "ja" -> "ja"
        "es" -> "es"
        "de" -> "de"
        "pt" -> "pt-BR"
        else -> "en"
    }

    /** Wraps an Activity/Service/Receiver context so Android 10-12 (and explicit overrides) resolve matching resources. */
    fun wrap(base: Context): Context {
        val selected = runCatching {
            val prefs = base.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            AppLanguageChoice.fromTag(prefs.getString(KEY_TAG, ""))
        }.getOrDefault(AppLanguageChoice.SYSTEM)
        val systemLocales = base.resources?.configuration?.locales?.let { list -> (0 until list.size()).map { list[it] } }.orEmpty()
        LabText.korean = resolveLocale(selected, systemLocales).language == "ko"

        if (Build.VERSION.SDK_INT >= 33 && selected == AppLanguageChoice.SYSTEM) {
            return base
        }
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
    }
}
