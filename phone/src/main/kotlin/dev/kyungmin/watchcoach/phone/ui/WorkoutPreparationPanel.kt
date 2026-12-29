package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyungmin.watchcoach.phone.R
import dev.kyungmin.watchcoach.phone.WorkoutWearingSelection

@Composable
internal fun WorkoutPreparationPanel(wearing: WorkoutWearingSelection?,
    connection: String, wearingReadFailed: Boolean, openWatchStore: (() -> Unit)? = null, openProfile: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.prep_panel_title), color = KColors.White, fontSize = 20.sp, fontWeight = FontWeight.Medium)
        val action = if (openWatchStore != null) Modifier.pressable(openWatchStore) else Modifier
        Text(connection, modifier = action, color = if (openWatchStore != null) KColors.Accent else KColors.Soft, fontSize = 14.sp)
        val summary = when {
            wearingReadFailed -> stringResource(R.string.prep_read_failed)
            wearing == null -> stringResource(R.string.store_wearing_unset)
            else -> "${stringResource(if (wearing.side == "LEFT") R.string.wearing_left else R.string.wearing_right)} · ${stringResource(if (wearing.placement == "OUTSIDE") R.string.wearing_outside else R.string.wearing_inside)}"
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(summary, color = KColors.Muted, fontSize = 14.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = tapAction(openProfile)) { Text(stringResource(R.string.prep_open_profile), color = KColors.Accent) }
        }
    }
}
