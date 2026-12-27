package dev.kyungmin.watchcoach.wear

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import java.util.Locale

/**
 * Watch language policy: follow the phone's app language when known (synced via heartbeat),
 * otherwise follow the watch's own system language (unsupported languages fall back to English).
 */
object WatchLanguage {
    private const val PREFS = "watch-language"
    private const val KEY_PHONE_TAG = "phone_tag"
    const val ACTION_LANGUAGE_CHANGED = "dev.kyungmin.watchcoach.wear.LANGUAGE_CHANGED"

    fun savedPhoneTag(context: Context): String? =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PHONE_TAG, null)?.takeIf { it.isNotBlank() }

    /** Saves phone's effective language tag; returns true if the tag changed. */
    fun updatePhoneTag(context: Context, tag: String?): Boolean {
        val clean = normalizeSupported(tag) ?: return false
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val prev = prefs.getString(KEY_PHONE_TAG, null)
        if (prev == clean) return false
        prefs.edit().putString(KEY_PHONE_TAG, clean).apply()
        return true
    }

    fun resolveLocale(context: Context): Locale {
        savedPhoneTag(context)?.let { return localeForTag(it) }
        val cfg = context.resources?.configuration
        if (cfg != null) {
            val list = cfg.locales
            for (i in 0 until list.size()) {
                normalizeSupported(list[i].toLanguageTag())?.let { return localeForTag(it) }
            }
        }
        return normalizeSupported(Locale.getDefault().toLanguageTag())?.let(::localeForTag) ?: Locale.ENGLISH
    }

    fun wrap(base: Context): Context {
        val tag = runCatching {
            base.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PHONE_TAG, null)
        }.getOrNull()?.takeIf { it.isNotBlank() }
        val target = if (tag != null) localeForTag(tag) else {
            val list = base.resources?.configuration?.locales
            var found: Locale? = null
            if (list != null) {
                for (i in 0 until list.size()) {
                    val norm = normalizeSupported(list[i].toLanguageTag())
                    if (norm != null) { found = localeForTag(norm); break }
                }
            }
            found ?: Locale.ENGLISH
        }
        watchDecimalComma = target.language in setOf("de", "es", "pt")
        val current = base.resources?.configuration?.locales?.takeIf { !it.isEmpty }?.get(0)
        // A Chinese locale without a script (zh-MY) can be matched to the wrong one by Android, so it is replaced.
        if (current != null && !(current.language == "zh" && current.script.isEmpty()) &&
            normalizeSupported(current.toLanguageTag()) == normalizeSupported(target.toLanguageTag())) {
            return base
        }
        val config = Configuration(base.resources.configuration)
        config.setLocales(LocaleList(target))
        return base.createConfigurationContext(config)
    }

    internal fun normalizeSupported(tag: String?): String? {
        val clean = tag?.trim().orEmpty()
        if (clean.isEmpty()) return null
        return when (clean.substringBefore('-').substringBefore('_').lowercase(Locale.ROOT)) {
            "ko" -> "ko"
            "en" -> "en"
            "ja" -> "ja"
            "es" -> "es"
            "de" -> "de"
            "pt" -> "pt-BR"
            "zh" -> chineseTag(Locale.forLanguageTag(clean.replace('_', '-')))
            else -> null
        }
    }

    /** Same rule as the phone: script first, then Taiwan, Hong Kong and Macau read Traditional. */
    private fun chineseTag(locale: Locale): String = when {
        locale.script.equals("Hant", ignoreCase = true) -> "zh-Hant"
        locale.script.equals("Hans", ignoreCase = true) -> "zh-Hans"
        locale.country.uppercase(Locale.ROOT) in setOf("TW", "HK", "MO") -> "zh-Hant"
        else -> "zh-Hans"
    }

    private fun localeForTag(tag: String): Locale = when (tag) {
        "ko" -> Locale.KOREAN
        "ja" -> Locale.JAPANESE
        "es" -> Locale.forLanguageTag("es")
        "de" -> Locale.GERMAN
        "pt-BR" -> Locale.forLanguageTag("pt-BR")
        "zh-Hans", "zh-Hant" -> Locale.forLanguageTag(tag)
        else -> Locale.ENGLISH
    }
}
