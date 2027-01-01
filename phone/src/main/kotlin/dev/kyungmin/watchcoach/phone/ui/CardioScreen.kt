package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyungmin.watchcoach.core.CardioSettings
import dev.kyungmin.watchcoach.phone.R
import dev.kyungmin.watchcoach.phone.cardioSpeedText
import dev.kyungmin.watchcoach.phone.cardioSpeedUnit
import dev.kyungmin.watchcoach.phone.cardioUsesMiles
import dev.kyungmin.watchcoach.phone.cardioTime
import dev.kyungmin.watchcoach.phone.primaryLabel
import dev.kyungmin.watchcoach.phone.primaryText
import dev.kyungmin.watchcoach.phone.secondaryText

@Composable
internal fun CardioControls(
    saved: CardioSettings,
    set: SetUi,
    preview: Boolean,
    paused: Boolean,
    resting: Boolean,
    current: Boolean,
    onAdjust: (CardioSettings) -> Unit,
    onPause: () -> Unit,
    onDone: () -> Unit,
    editing: SetField? = null,
    onType: (SetField) -> Unit = {},
    miles: Boolean = LocalContext.current.cardioUsesMiles(),
) {
    val context = LocalContext.current
    val canEdit = !set.completed
    // A held button only moves the number here; letting go saves it once, not once per step.
    var held by remember(saved.machine) { mutableStateOf<CardioSettings?>(null) }
    val values = held ?: saved
    fun step(second: Boolean, delta: Int): Boolean {
        if (!canEdit) return false
        val from = held ?: saved
        val to = from.adjust(second, delta, miles)
        held = to
        return to != from
    }
    fun save() {
        held?.let { if (canEdit) onAdjust(it) }
        held = null
    }
    val hold = values.treadmill && canEdit
    Column(Modifier.fillMaxWidth().kPanel(KShape.Panel).padding(horizontal = 12.dp, vertical = 6.dp)) {
        val primary = values.primaryLabel()
        // Later speeds are worked out from the one set here, so it has to be the machine's own.
        val setsStart = values.treadmill && !set.completed && (preview || resting || !current)
        if (values.adjustable) {
            val number = values.primaryText(context, miles)
            CardioField(stringResource(primary), if (values.treadmill) context.cardioSpeedText(number, miles) else number,
                canEdit && values != values.adjust(false, -1, miles),
                if (setsStart) stringResource(R.string.cardio_start_speed) to stringResource(R.string.cardio_match_machine) else null,
                editing == SetField.CARDIO_MAIN, if (canEdit) ({ onType(SetField.CARDIO_MAIN) }) else null,
                if (hold) StepHold(SPEED_FASTEST_MS) else null, ::save) { step(false, it) }
        }
        values.secondaryText(context)?.let {
            CardioField(stringResource(if (values.treadmill) R.string.cardio_grade else R.string.cardio_watts),
                if (values.treadmill) stringResource(R.string.cardio_grade_value, it) else "$it W",
                canEdit && values != values.adjust(true, -1), null,
                editing == SetField.CARDIO_SECOND, if (canEdit) ({ onType(SetField.CARDIO_SECOND) }) else null,
                if (hold) StepHold(GRADE_FASTEST_MS) else null, ::save) { step(true, it) }
        }
        if (preview || current && !resting || set.completed) {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!preview && !set.completed) {
                    val label = context.getString(if (paused) R.string.notif_action_resume else R.string.notif_action_pause)
                    RestAction(label, label, if (paused) KIcon.Play else KIcon.Pause, false, Modifier.weight(1f), onPause)
                }
                if (preview || !paused || set.completed) {
                    val label = context.getString(when {
                        preview -> R.string.cardio_start
                        set.completed -> R.string.col_done
                        else -> R.string.cardio_end
                    })
                    val description = if (set.completed) {
                        context.getString(R.string.cd_set_completed, context.getString(R.string.cardio_home))
                    } else label
                    RestAction(label, description, if (preview) KIcon.Play else KIcon.Check, accent = !set.completed, Modifier.weight(1f), onDone)
                }
            }
        }
    }
}

/** Words and rules for typing one of the machine's values. */
@Composable
internal fun CardioSettings.keypad(field: SetField, miles: Boolean): CardioKeypad {
    val second = field == SetField.CARDIO_SECOND
    val secondLabel = if (secondary == null) null else stringResource(if (treadmill) R.string.cardio_grade else R.string.cardio_watts)
    return CardioKeypad(
        label = if (second) secondLabel.orEmpty() else stringResource(primaryLabel()),
        unit = when {
            treadmill && second -> "%"
            treadmill -> LocalContext.current.cardioSpeedUnit(miles)
            second && secondary != null -> "W"
            else -> null
        },
        decimals = takesDecimals(second),
        next = secondLabel.takeIf { !second },
    )
}

/** How long this cardio has run, over the 3D card where a lift shows its rep count. */
@Composable
internal fun CardioClock(elapsedMs: () -> Long, modifier: Modifier = Modifier) {
    Text(cardioTime(elapsedMs()), modifier, color = KColors.OnViewerAccent, fontSize = 35.sp, lineHeight = 37.sp,
        fontWeight = FontWeight.Bold, maxLines = 1)
}

private const val SPEED_FASTEST_MS = 40L
/** A whole percent per step: any faster and the wanted grade slips past. */
private const val GRADE_FASTEST_MS = 80L

@Composable
private fun CardioField(label: String, value: String, canRemove: Boolean, emphasis: Pair<String, String>?,
                        editing: Boolean, onType: (() -> Unit)?, hold: StepHold?, save: () -> Unit, change: (Int) -> Boolean) {
    val korean = dev.kyungmin.watchcoach.phone.DisplayLabels.isKorean(LocalContext.current)
    Row(Modifier.fillMaxWidth().heightIn(min = 68.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp, top = 8.dp, bottom = 8.dp)) {
            if (emphasis == null) FitText(label, KColors.White, 16.sp)
            else FitText(emphasis.first, KColors.White, 16.sp, maxLines = if (korean) 1 else 2)
            emphasis?.let {
                val hint = it.second
                FitText(
                    if (korean) wholeWords(hint) else hint,
                    KColors.Accent,
                    12.sp,
                    modifier = if (korean) Modifier.semantics { this.text = AnnotatedString(hint) } else Modifier,
                    maxLines = 2,
                    lineHeight = 16.sp,
                )
            }
        }
        NumberStepper(value, "$label −", "$label +",
            Modifier.weight(1.4f), canRemove, { change(-1) }, { change(1) }, onType, editing, hold, save)
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(KColors.Hairline))
}
