package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import dev.kyungmin.watchcoach.phone.DisplayLabels

/** One line in Korean, as designed; the longer languages may wrap once instead of being cut off. */
@Composable
internal fun longTextLines(): Int = if (DisplayLabels.isKorean(LocalContext.current)) 1 else 2
