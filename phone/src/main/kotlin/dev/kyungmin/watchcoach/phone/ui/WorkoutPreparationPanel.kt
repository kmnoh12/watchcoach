package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyungmin.watchcoach.phone.R
import dev.kyungmin.watchcoach.phone.WorkoutWearingSelection

@Composable
internal fun WorkoutPreparationPanel(wearing: WorkoutWearingSelection?,
    connection: String, wearingReadFailed: Boolean, openWatchStore: (() -> Unit)? = null, openProfile: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 16.dp)) {
        WordText(stringResource(R.string.prep_panel_title), color = KColors.White, fontSize = 20.sp, fontWeight = FontWeight.Medium)
        if (openWatchStore != null) {
            Spacer(Modifier.height(4.dp))
            val borderAlpha = if (KTheme.palette.isDark) 0.35f else 0.25f
            Box(
                Modifier
                    .heightIn(min = 48.dp)
                    .pressable(openWatchStore)
                    .semantics(mergeDescendants = true) { role = Role.Button },
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    Modifier
                        .clip(KShape.Control)
                        .background(KColors.AccentWash)
                        .border(0.5.dp, KColors.Accent.copy(alpha = borderAlpha), KShape.Control)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KIcon(KIcon.Watch, KColors.Accent, size = 16.dp)
                    Spacer(Modifier.width(6.dp))
                    WordText(connection, color = KColors.Accent, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.width(4.dp))
                    KIcon(KIcon.Forward, KColors.Accent, size = 15.dp)
                }
            }
            Spacer(Modifier.height(2.dp))
        } else {
            Spacer(Modifier.height(10.dp))
            WordText(connection, color = KColors.Soft, fontSize = 14.sp)
            Spacer(Modifier.height(10.dp))
        }
        val summary = when {
            wearingReadFailed -> stringResource(R.string.prep_read_failed)
            wearing == null -> stringResource(R.string.store_wearing_unset)
            else -> "${stringResource(if (wearing.side == "LEFT") R.string.wearing_left else R.string.wearing_right)} · ${stringResource(if (wearing.placement == "OUTSIDE") R.string.wearing_outside else R.string.wearing_inside)}"
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            WordText(summary, color = KColors.Muted, fontSize = 14.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = tapAction(openProfile)) { Text(stringResource(R.string.prep_open_profile), color = KColors.Accent) }
        }
    }
}
