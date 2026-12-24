package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The set table's column widths: set, last time (only when there is a record), weight, reps, done. */
internal class SetColumns(val label: Float, val previous: Float, val weight: Float, val reps: Float, val done: Float)

private val PlainColumns = SetColumns(0.85f, 0f, 1.25f, 1.15f, 0.8f)
private val PreviousColumns = SetColumns(0.7f, 0.95f, 1.15f, 1.15f, 0.8f)

/** "Last time" gets its own column when there is one to show and the table is wide enough for the text size;
 * otherwise it stays small under the set number. */
internal fun setColumns(sets: List<SetUi>, width: androidx.compose.ui.unit.Dp, fontScale: Float): SetColumns =
    if (sets.any { it.previous != null } && width.value / fontScale >= 240f) PreviousColumns else PlainColumns

/** The same set last time; a dash when there was none. */
@Composable
internal fun PreviousCell(text: String?, modifier: Modifier) {
    Text(text ?: "-", color = KColors.Muted, fontSize = 11.sp, lineHeight = 13.sp, textAlign = TextAlign.Center, maxLines = 2, modifier = modifier)
}

/** A set the watch cannot count: one tap on this records it. The label steps aside for the check mark when it cannot fit. */
@Composable
internal fun ManualDoneButton(label: String, modifier: Modifier) {
    var fits by remember(label, androidx.compose.ui.platform.LocalDensity.current.fontScale) { mutableStateOf(true) }
    Box(modifier.padding(horizontal = 3.dp).clip(KShape.Control).background(KColors.AccentFill), contentAlignment = Alignment.Center) {
        if (fits) Text(label, color = KColors.OnAccent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
            onTextLayout = { if (it.didOverflowWidth) fits = false })
        else KIcon(KIcon.Check, KColors.OnAccent, size = 20.dp)
    }
}
