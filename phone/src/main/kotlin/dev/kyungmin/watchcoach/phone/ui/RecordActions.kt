package dev.kyungmin.watchcoach.phone.ui

import dev.kyungmin.watchcoach.core.WeightUnit
import dev.kyungmin.watchcoach.phone.RecordSetEdit
import dev.kyungmin.watchcoach.phone.DisplayLabels
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
private fun titleStyle() = if (DisplayLabels.isKorean(LocalContext.current)) wordStyle() else hyphenatedStyle()

/** One tappable action of the record menu; [destructive] draws it in red. */
class RecordMenuItem(val label: String, val destructive: Boolean = false)

/** Bottom sheet opened by the three dots of a record row. */
@Composable
fun RecordMenuSheet(title: String, items: List<RecordMenuItem>, onSelect: (Int) -> Unit) {
    Column(Modifier.padding(bottom = 16.dp)) {
        Text(wordText(title), color = KColors.White, fontSize = 20.sp, fontWeight = FontWeight.Medium, maxLines = 3,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = titleStyle(),
            modifier = Modifier.padding(start = 22.dp, end = 22.dp, bottom = 12.dp))
        items.forEachIndexed { index, item ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 3.dp).clip(KShape.Control)
                    .background(KColors.SurfaceRaised).pressable { onSelect(index) }.padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(item.label, color = if (item.destructive) (if (KTheme.palette.isDark) KColors.DangerFill else KColors.Red) else KColors.White, fontSize = 16.sp, fontWeight = FontWeight.Medium, style = wordStyle())
            }
        }
    }
}

/**
 * A completed set of a finished record, as typed text so a half-typed number is never rejected. [usePounds] shows and
 * takes the weight in pounds (the unit the workout was finished in); storage stays in kilograms.
 */
class RecordEditRow(
    val exerciseIndex: Int,
    val setIndex: Int,
    val exerciseName: String,
    val label: String,
    val showsWeight: Boolean,
    weight: String,
    reps: String,
    val usePounds: Boolean = false,
    /** The second row of a one-side set: the count of the side after the watch side. */
    val otherSide: Boolean = false,
) {
    var weight by mutableStateOfText(weight)
    var reps by mutableStateOfText(reps)
    private val shownWeight = weight
    private val shownReps = reps

    private val unit = if (usePounds) WeightUnit.LB else WeightUnit.KG
    val weightUnit: String get() = unit.label

    /**
     * The weight to save in kg. The sheet shows the stored value rounded the app's way (a 50 lb machine stack is
     * 22.6796 kg, shown as 50 lb, or 22.7 kg without pounds); an untouched field keeps the stored value so opening
     * and saving never shifts a record.
     */
    fun weightToSave(storedKg: Double?): Double? = when {
        !showsWeight -> null
        weight == shownWeight -> storedKg
        else -> dev.kyungmin.watchcoach.phone.LocaleFormat.parseDecimal(weight)?.let(unit::toKg)
    }

    /** Only the fields whose text the user changed; null when a changed field cannot be saved. */
    internal fun edit(): RecordSetEdit? {
        val weightChanged = showsWeight && weight != shownWeight
        val repsChanged = reps != shownReps
        val newWeight = if (weightChanged) weightToSave(null)?.takeIf { it.isFinite() && it >= 0.0 } else null
        val newReps = if (repsChanged) reps.toIntOrNull()?.takeIf { it in 0..9_999 } else null
        if (weightChanged && newWeight == null || repsChanged && newReps == null) return null
        return if (otherSide) RecordSetEdit(otherReps = newReps) else RecordSetEdit(newWeight, newReps)
    }
}

/** The edits to save, without untouched rows; null when any typed value is invalid. */
internal fun recordEdits(rows: List<RecordEditRow>): Map<Pair<Int, Int>, RecordSetEdit>? {
    val edits = LinkedHashMap<Pair<Int, Int>, RecordSetEdit>()
    for (row in rows) {
        val edit = row.edit() ?: return null
        if (edit == RecordSetEdit()) continue
        val key = row.exerciseIndex to row.setIndex
        edits[key] = edits[key]?.copy(otherReps = edit.otherReps) ?: edit
    }
    return edits
}

/** The weight text a record edit field starts with, in the unit that workout was finished in. */
internal fun recordEditWeightText(storedKg: Double, usePounds: Boolean): String =
    (if (usePounds) WeightUnit.LB else WeightUnit.KG).text(storedKg)

private fun mutableStateOfText(initial: String) = androidx.compose.runtime.mutableStateOf(initial)

@Composable
fun RecordEditSheet(title: String, rows: List<RecordEditRow>, note: String?, onSave: () -> Unit, onCancel: () -> Unit) {
    Column(Modifier.imePadding().heightIn(max = 560.dp)) {
        Text(title, color = KColors.White, fontSize = 20.sp, fontWeight = FontWeight.Medium, maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = titleStyle(),
            modifier = Modifier.padding(start = 22.dp, end = 22.dp, bottom = 8.dp))
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 22.dp)) {
            // One column for the set names, a little wider for a long one ("Aufwärmen"); the number fields keep their room.
            val measurer = rememberTextMeasurer()
            val labelStyle = LocalTextStyle.current.merge(TextStyle(fontSize = 14.sp))
            val longest = rows.maxOfOrNull { measurer.measure(it.label, labelStyle).size.width } ?: 0
            val labelWidth = with(LocalDensity.current) { (longest.toDp() + 4.dp).coerceIn(52.dp, 72.dp) }
            var last = -1
            rows.forEach { row ->
                if (row.exerciseIndex != last) {
                    last = row.exerciseIndex
                    Text(wordText(row.exerciseName), color = KColors.Soft, fontSize = 14.sp, fontWeight = FontWeight.Medium, style = wordStyle(),
                        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    FitText(row.label, KColors.Muted, 14.sp, Modifier.width(labelWidth), minScale = 0.7f)
                    if (row.showsWeight) {
                        RecordNumberField(row.weight, KeyboardType.Decimal, Modifier.weight(1f)) { row.weight = it }
                        Text(row.weightUnit, color = KColors.Muted, fontSize = 13.sp, modifier = Modifier.padding(start = 6.dp, end = 12.dp))
                    } else Spacer(Modifier.weight(1f))
                    RecordNumberField(row.reps, KeyboardType.Number, Modifier.weight(1f)) { row.reps = it }
                    Text(androidx.compose.ui.res.stringResource(dev.kyungmin.watchcoach.phone.R.string.cd_record_unit_reps), color = KColors.Muted, fontSize = 13.sp, modifier = Modifier.padding(start = 6.dp))
                }
            }
            if (note != null) Text(note, color = KColors.Muted, fontSize = 12.sp, style = wordStyle(), modifier = Modifier.padding(top = 14.dp))
        }
        Row(Modifier.fillMaxWidth().padding(22.dp, 14.dp, 22.dp, 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(KShape.Control).background(KColors.SurfaceRaised).pressable(onCancel).padding(horizontal = 8.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                FitText(androidx.compose.ui.res.stringResource(dev.kyungmin.watchcoach.phone.R.string.action_cancel), KColors.White, 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, textAlign = TextAlign.Center)
            }
            Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(KShape.Control).background(KColors.AccentFill).pressable(onSave).padding(horizontal = 8.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                FitText(androidx.compose.ui.res.stringResource(dev.kyungmin.watchcoach.phone.R.string.action_save), KColors.OnAccent, 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun RecordNumberField(value: String, type: KeyboardType, modifier: Modifier, onChange: (String) -> Unit) {
    BasicTextField(
        value = value,
        onValueChange = { incoming ->
            val separators = if (type == KeyboardType.Decimal) ".," else ""
            val clean = incoming.filter { it.isDigit() || it in separators }.take(7)
            if (clean.count { it in separators } <= 1) onChange(clean)
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = type),
        textStyle = TextStyle(color = KColors.White, fontSize = 16.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center),
        cursorBrush = SolidColor(KColors.Accent),
        modifier = modifier,
        decorationBox = { inner ->
            Box(Modifier.fillMaxWidth().clip(KShape.Control).background(KColors.SurfaceRaised).padding(vertical = 10.dp), contentAlignment = Alignment.Center) { inner() }
        },
    )
}
