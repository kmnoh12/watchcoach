package dev.kyungmin.watchcoach.wear

import android.content.Context
import androidx.annotation.PluralsRes

/** Integer exercise quantities are singular only for exactly one. */
internal fun Context.countText(@PluralsRes id: Int, count: Int, vararg args: Any): String =
    resources.getQuantityString(id, if (count == 1) 1 else 2, *args.ifEmpty { arrayOf(count) })
