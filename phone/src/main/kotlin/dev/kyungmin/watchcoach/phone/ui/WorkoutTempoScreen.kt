package dev.kyungmin.watchcoach.phone.ui

import dev.kyungmin.watchcoach.phone.R
import dev.kyungmin.watchcoach.phone.DisplayLabels
import dev.kyungmin.watchcoach.phone.LocaleFormat
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.WorkoutData

@Composable
fun WorkoutTempoScreen(id: String?, previous: WorkoutTempoSettings?, select: (String) -> Unit, back: () -> Unit,
    save: (WorkoutTempoSettings) -> Boolean) {
    val colors = kColorScheme(darkColorScheme(primary = KColors.Accent, background = KColors.Bg, surface = KColors.Surface,
        onSurface = KColors.White, onBackground = KColors.White, onPrimary = KColors.OnAccent))
    val context = androidx.compose.ui.platform.LocalContext.current
    MaterialTheme(colorScheme = colors) {
        Column(Modifier.fillMaxSize().background(KColors.Bg).centeredContent().safeDrawingPadding().imePadding()
            .verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(if (id == null) stringResource(R.string.tempo_title) else stringResource(R.string.tempo_exercise_title, WorkoutData.catalog.find { it.id == id }?.let { DisplayLabels.exerciseName(context, it) }.orEmpty()),
                color = KColors.White, fontSize = 26.sp)
            if (id == null || previous == null) {
                Text(stringResource(R.string.tempo_intro), color = KColors.Soft)
                WorkoutData.catalog.distinctBy { it.id }.filter {
                    ExerciseTrackingProfiles.resolve(it.id).mode != TrackingMode.MANUAL_REQUIRED
                }.forEach { exercise ->
                    Text(DisplayLabels.exerciseName(context, exercise), color = KColors.White, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .pressable { select(exercise.id) }.padding(vertical = 12.dp))
                    HorizontalDivider(color = KColors.Hairline, thickness = .5.dp)
                }
            } else key(id) {
                var enabled by rememberSaveable { mutableStateOf(previous.enabled) }
                var consecutive by rememberSaveable { mutableStateOf(previous.consecutiveRepetitions.toString()) }
                var interval by rememberSaveable { mutableStateOf((previous.minimumAlertIntervalMs / 1000.0).toString()) }
                var error by remember { mutableStateOf(false) }
                val ranges = linkedMapOf<WorkoutTempoMetric, Pair<String, String>>()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.tempo_alert), color = KColors.White, modifier = Modifier.weight(1f))
                    Checkbox(enabled, tapValueChange { enabled = it })
                }
                Text(stringResource(R.string.tempo_range_hint), color = KColors.Soft)
                WorkoutTempoMetric.entries.forEach { metric -> key(metric) {
                    var low by rememberSaveable { mutableStateOf(previous.targets[metric]?.let { (it.minimumMs/1000.0).toString() }.orEmpty()) }
                    var high by rememberSaveable { mutableStateOf(previous.targets[metric]?.let { (it.maximumMs/1000.0).toString() }.orEmpty()) }
                    ranges[metric] = low to high
                    Text(when (metric) { WorkoutTempoMetric.REPETITION -> stringResource(R.string.tempo_rep); WorkoutTempoMetric.CONCENTRIC -> stringResource(R.string.tempo_concentric); WorkoutTempoMetric.ECCENTRIC -> stringResource(R.string.tempo_eccentric) }, color = KColors.White)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SecondsField(low, { low = it }, stringResource(R.string.tempo_min), Modifier.weight(1f))
                        SecondsField(high, { high = it }, stringResource(R.string.tempo_max), Modifier.weight(1f))
                    }
                } }
                SecondsField(consecutive, { consecutive = it }, stringResource(R.string.tempo_consecutive))
                SecondsField(interval, { interval = it }, stringResource(R.string.tempo_interval))
                Text(stringResource(R.string.tempo_unconfirmed), color = KColors.Muted, fontSize = 13.sp)
                if (error) Text(stringResource(R.string.tempo_invalid), color = KColors.Red)
                Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(KShape.Control).background(KColors.AccentFill).pressable {
                    error = runCatching {
                        val targets = ranges.mapNotNull { (metric, pair) ->
                            val from = pair.first.trim(); val until = pair.second.trim()
                            if (from.isEmpty() && until.isEmpty()) null else {
                                fun ms(value: String): Long {
                                    val seconds = requireNotNull(LocaleFormat.parseDecimal(value)); require(seconds.isFinite() && seconds > 0 && seconds <= 120)
                                    return Math.round(seconds * 1000).also { require(it > 0) }
                                }
                                metric to WorkoutTempoRange(ms(from), ms(until))
                            }
                        }.toMap()
                        val seconds = requireNotNull(LocaleFormat.parseDecimal(interval)); require(seconds.isFinite() && seconds in 1.0..120.0)
                        check(save(WorkoutTempoSettings(id, enabled, targets, consecutive.toInt(), Math.round(seconds*1000))))
                    }.isFailure
                }.padding(horizontal = 12.dp, vertical = 10.dp), contentAlignment = Alignment.Center) { Text(stringResource(R.string.tempo_save), color = KColors.OnAccent, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
            }
            Text(if (id == null) stringResource(R.string.tempo_back_settings) else stringResource(R.string.tempo_exercises), color = KColors.Soft,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).pressable(back).padding(vertical = 12.dp))
        }
    }
}

@Composable
private fun SecondsField(value: String, change: (String) -> Unit, label: String, modifier: Modifier = Modifier.fillMaxWidth()) {
    OutlinedTextField(value, change, label = { Text(label) }, singleLine = true, modifier = modifier,
        shape = KShape.Control, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}
