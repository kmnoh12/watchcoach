package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.PluralsRes

/** These integer counts use singular only for 1, including Brazilian Portuguese. */
internal fun Context.countText(@PluralsRes id: Int, count: Int, vararg args: Any): String {
    val locale = LocaleFormat.activeLocale(this)
    val localized = if (resources.configuration.locales[0].language == locale.language) {
        resources
    } else {
        val config = Configuration(resources.configuration).apply { setLocale(locale) }
        createConfigurationContext(config).resources
    }
    val quantity = if (count == 1) 1 else 2
    return localized.getQuantityString(id, quantity, *args.ifEmpty { arrayOf(count) })
}
