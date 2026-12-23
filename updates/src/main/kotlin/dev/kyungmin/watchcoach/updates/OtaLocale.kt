package dev.kyungmin.watchcoach.updates

import android.content.Context

/**
 * Allows host apps (phone / wear) to wrap contexts with the active in-app language
 * on Android 10-12 where applicationContext does not inherit Activity locales.
 */
object OtaLocale {
    @Volatile
    var wrapper: (Context) -> Context = { it }

    fun wrap(context: Context): Context = wrapper(context)
}
