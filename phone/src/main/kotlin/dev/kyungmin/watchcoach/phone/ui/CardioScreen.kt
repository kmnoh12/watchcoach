package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyungmin.watchcoach.core.CardioSettings
import dev.kyungmin.watchcoach.phone.R
import dev.kyungmin.watchcoach.phone.cardioTime
import dev.kyungmin.watchcoach.phone.primaryLabel

@Composable
internal fun CardioControls(
    values: CardioSettings,
    set: SetUi,
    preview: Boolean,
    paused: Boolean,
    resting: Boolean,
    current: Boolean,
    editing: Boolean,
    onAdjust: (CardioSettings) -> Unit,
    onTime: () -> Unit,
    onPause: () -> Unit,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val canEdit = !set.completed
    Column(Modifier.fillMaxWidth().kPanel(KShape.Panel).padding(horizontal = 12.dp, vertical = 6.dp)) {
        val primary = values.primaryLabel()
        // Later speeds are worked out from the one set here, so it has to be the machine's own.
        val setsStart = values.treadmill && !set.completed && (preview || resting || !current)
        CardioField(stringResource(primary), if (values.treadmill) stringResource(R.string.cardio_speed_value, values.primary) else values.primary,
            canEdit && values != values.adjust(false, -1),
            if (setsStart) stringResource(R.string.cardio_start_speed) to stringResource(R.string.cardio_match_machine) else null) { if (canEdit) onAdjust(values.adjust(false, it)) }
        values.secondary?.let {
            CardioField(stringResource(if (values.treadmill) R.string.cardio_grade else R.string.cardio_watts),
                if (values.treadmill) stringResource(R.string.cardio_grade_value, it) else it,
                canEdit && values != values.adjust(true, -1)) { delta ->
                if (canEdit) onAdjust(values.adjust(true, delta))
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.col_time_sec), color = KColors.White, modifier = Modifier.weight(1f))
            val time = set.reps?.let { cardioTime(it * 1000L) } ?: "—"
            Text(time, color = if (editing) KColors.Accent else KColors.White, fontSize = 20.sp,
                modifier = Modifier.tapClickable(enabled = canEdit, onClick = onTime).padding(8.dp))
        }
        if (preview || current && !resting || set.completed) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!preview && !set.completed) {
                    val label = context.getString(if (paused) R.string.notif_action_resume else R.string.notif_action_pause)
                    RestAction(label, label, if (paused) KIcon.Play else KIcon.Pause, false, Modifier.weight(1f), onPause)
                }
                if (preview || !paused || set.completed) {
                    val label = context.getString(if (preview) R.string.cardio_start else R.string.cardio_end)
                    RestAction(label, label, if (preview) KIcon.Play else KIcon.Check, true, Modifier.weight(1f), onDone)
                }
            }
        }
    }
}

@Composable
private fun CardioField(label: String, value: String, canRemove: Boolean, emphasis: Pair<String, String>? = null, change: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 68.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(emphasis?.first ?: label, fontSize = 16.sp, color = KColors.White)
            emphasis?.let { Text(it.second, fontSize = 12.sp, lineHeight = 16.sp, color = KColors.Accent) }
        }
        NumberStepper(value, "$label −", "$label +",
            Modifier.weight(1.4f), canRemove, { change(-1) }, { change(1) })
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(KColors.Hairline))
}
