package dev.kyungmin.watchcoach.phone.ui

import androidx.annotation.PluralsRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import dev.kyungmin.watchcoach.phone.countText

@Composable
internal fun countLabel(@PluralsRes id: Int, count: Int, vararg args: Any): String {
    // Subscribe to configuration changes (including per-app locale).
    LocalConfiguration.current
    return LocalContext.current.countText(id, count, *args)
}
