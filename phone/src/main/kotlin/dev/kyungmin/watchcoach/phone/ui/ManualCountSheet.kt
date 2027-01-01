package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.kyungmin.watchcoach.phone.R
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun ManualCountSheet(title: String, targets: List<Int>, setNumbers: List<Int>,
    /** Names the second side of a one-side set; null for a whole set or its first side. */
    sides: List<String?> = targets.map { null }, onSubmit: (List<Int>) -> Unit) {
    require(targets.isNotEmpty() && targets.size == setNumbers.size && targets.size == sides.size)
    var values by rememberSaveable(targets, setNumbers) { mutableStateOf(List(targets.size) { "" }) }
    val counts = values.map { it.toIntOrNull()?.takeIf { count -> count in 0..9_999 } }
    Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 22.dp, vertical = 12.dp)) {
        WordText(title, color = KColors.White, fontSize = 22.sp, fontWeight = FontWeight.Medium, style = wordStyle())
        WordText(if (sides.any { it != null }) stringResource(R.string.manual_count_hint_unilateral) else stringResource(R.string.manual_count_hint_zero), color = KColors.Muted,
            fontSize = 13.sp, style = wordStyle(), modifier = Modifier.padding(top = 8.dp, bottom = 12.dp))
        Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
            targets.forEachIndexed { index, target ->
                WordText(countLabel(R.plurals.manual_count_set_target, target, setNumbers[index], sides[index]?.let { " $it" }.orEmpty(), target), color = KColors.Soft, fontSize = 14.sp, style = wordStyle(),
                    modifier = Modifier.padding(top = 8.dp, bottom = 6.dp))
                BasicTextField(value = values[index], onValueChange = { value ->
                    if (value.length <= 4 && value.all { it in '0'..'9' }) values = values.toMutableList().apply { set(index, value) }
                }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    textStyle = TextStyle(color = KColors.White, fontSize = 24.sp), cursorBrush = SolidColor(KColors.Accent),
                    modifier = Modifier.testTag("actual-reps-$index").fillMaxWidth().background(KColors.SurfaceRaised, KShape.Control)
                        .padding(14.dp), decorationBox = { inner ->
                        Box { if (values[index].isEmpty()) Text(stringResource(R.string.manual_count_placeholder), color = KColors.Muted, fontSize = 24.sp); inner() }
                    })
            }
        }
        TextButton(onClick = tapAction { onSubmit(counts.map { requireNotNull(it) }) }, enabled = counts.all { it != null },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Text(stringResource(R.string.manual_count_submit_entered), color = if (counts.all { it != null }) KColors.Accent else KColors.Muted)
        }
        TextButton(onClick = tapAction { onSubmit(targets) }, modifier = Modifier.fillMaxWidth()) {
            Text(if (targets.size == 1) countLabel(R.plurals.manual_count_submit_target_one, targets.single()) else stringResource(R.string.manual_count_submit_target_all), color = KColors.Soft)
        }
    }
}
