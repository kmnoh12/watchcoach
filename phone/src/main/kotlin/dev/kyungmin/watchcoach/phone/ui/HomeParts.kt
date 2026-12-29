package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.kyungmin.watchcoach.phone.DisplayLabels
import dev.kyungmin.watchcoach.phone.ExercisePreviewView
import dev.kyungmin.watchcoach.phone.ExercisePreviews
import dev.kyungmin.watchcoach.phone.R
import dev.kyungmin.watchcoach.phone.muscleSummary
import kotlinx.coroutines.delay

/** Where a running workout is: what the home card shows under its name. */
class RunningNow(val exercise: String, val set: Int, val exerciseNumber: Int, val exerciseCount: Int)

/** "Home", the watch beside it, and how often this week. The watch is shown only once the phone has answered. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeHeader(ui: HomeUi, weeks: PagerState, watch: Boolean?, running: Boolean,
    startPadding: Dp = 16.dp, endPadding: Dp = 16.dp,
    watchAppMissing: Boolean = false, openWatchStore: (() -> Unit)? = null) {
    FlowRow(Modifier.fillMaxWidth().padding(start = startPadding, end = endPadding), horizontalArrangement = Arrangement.SpaceBetween) {
        Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.tab_home), color = KColors.White, fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Medium)
            if (watch != null || watchAppMissing) WatchState(watch == true, running, watchAppMissing, openWatchStore)
        }
        // Takes the rest of the line, or a line of its own at large text.
        Row(Modifier.weight(1f).align(Alignment.Bottom).padding(start = 8.dp), horizontalArrangement = Arrangement.End) { WeekCount(ui, weeks) }
    }
}

@Composable
private fun WatchState(connected: Boolean, running: Boolean, appMissing: Boolean, openWatchStore: (() -> Unit)?) {
    val label = stringResource(when {
        appMissing -> R.string.watch_app_missing
        !connected -> R.string.home_watch_off
        running -> R.string.home_watch_working
        else -> R.string.home_watch_on
    })
    val spoken = if (appMissing) label else stringResource(R.string.home_watch_cd, label)
    val action = if (openWatchStore != null) Modifier.pressable(openWatchStore) else Modifier
    Row(Modifier.padding(start = 14.dp).then(action)
        .semantics(mergeDescendants = true) { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically) {
        KIcon(KIcon.Watch, KColors.Muted, size = 16.dp)
        Spacer(Modifier.width(4.dp))
        Text(label, color = if (openWatchStore != null) KColors.Accent else KColors.Muted, fontSize = 12.sp)
        if (connected) Box(Modifier.padding(start = 5.dp).size(6.dp).clip(CircleShape).background(KColors.Accent))
    }
}

/** The card's text with its one mint button beside it, or under it when the screen is narrow for the text size. */
@Composable
private fun LeadRow(button: @Composable (Modifier) -> Unit, text: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth.value / LocalDensity.current.fontScale < 250f) Column {
            text()
            Spacer(Modifier.height(10.dp))
            button(Modifier.fillMaxWidth())
        } else Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).padding(end = 10.dp)) { text() }
            button(Modifier.widthIn(min = 108.dp).width(IntrinsicSize.Max))
        }
    }
}

@Composable
private fun LeadButton(label: String, spoken: String, modifier: Modifier, onClick: () -> Unit) {
    ActionButton(label, KColors.AccentFill, KColors.OnAccent, outlined = false,
        modifier = modifier.semantics { contentDescription = spoken }, onClick = onClick, icon = KIcon.Play)
}

/** The routine that has rested longest, with its exercises in pictures and the way to start it. */
@Composable
internal fun HomeStartCard(row: RoutineRowUi2, onClick: () -> Unit, onStart: () -> Unit, startPadding: Dp = 16.dp, endPadding: Dp = 16.dp) {
    val context = LocalContext.current
    val name = DisplayLabels.title(context, row.routine.name)
    val emptyExercises = stringResource(R.string.routine_empty_exercises)
    val count = countLabel(R.plurals.exercise_count, row.routine.exercises.size)
    val summary = row.routine.muscleSummary(emptyLabel = emptyExercises, formatPart = { DisplayLabels.bodyPart(context, it) })
    val days = row.daysAgo ?: 0
    Column(Modifier.padding(start = startPadding, end = endPadding).fillMaxWidth().testTag("homeStartCard")
        .kOutlinedCard(KShape.Control, KColors.OutlineQuiet).pressable(onClick).padding(12.dp)) {
        LeadRow({ modifier -> LeadButton(stringResource(R.string.home_start), stringResource(R.string.cd_start_routine, name), modifier, onStart) }) {
            Column {
                Text(
                    if (days > 0) countLabel(R.plurals.home_rest_days, days) else stringResource(R.string.stats_today),
                    color = KColors.Muted, fontSize = 11.sp,
                )
                Text(name, color = KColors.White, fontSize = 19.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.routine_summary_line, summary, count), color = KColors.Soft, fontSize = 12.sp,
                    maxLines = longTextLines(), overflow = TextOverflow.Ellipsis)
            }
        }
        val pictured = row.routine.exercises.map { it.exercise.id }.filter { ExercisePreviews.has(context, it) }
        if (pictured.isNotEmpty()) BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 10.dp)) {
            val gap = 8.dp
            val slots = 5
            val side = minOf((maxWidth - gap * (slots - 1)) / slots, 56.dp)
            val total = row.routine.exercises.size
            val shown = pictured.take(if (total > slots) slots - 1 else slots)
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                shown.forEach { id ->
                    key(id) {
                        AndroidView(factory = { ExercisePreviewView(it, id) },
                            modifier = Modifier.size(side).clip(KShape.Control))
                    }
                }
                if (total > shown.size) Box(Modifier.size(side).clip(KShape.Control).background(KColors.Viewer), contentAlignment = Alignment.Center) {
                    Text("+${total - shown.size}", color = KColors.OnViewer, fontSize = 13.sp, textAlign = TextAlign.Center, maxLines = 1)
                }
            }
        }
    }
}

/** A workout is already running: going back to it comes first. */
@Composable
internal fun HomeRunningCard(running: RunningUi, onContinue: () -> Unit, startPadding: Dp = 16.dp, endPadding: Dp = 16.dp) {
    val elapsed by produceState(running.elapsedSeconds(), running) {
        while (true) { value = running.elapsedSeconds(); delay(1_000) }
    }
    val name = DisplayLabels.title(LocalContext.current, running.routineName)
    val label = stringResource(R.string.home_continue)
    Box(Modifier.padding(start = startPadding, end = endPadding).fillMaxWidth().testTag("homeRunningCard")
        .kOutlinedCard(KShape.Control, KColors.OutlineQuiet).pressable(onContinue).padding(12.dp)) {
        LeadRow({ modifier -> LeadButton(label, "$label $name", modifier, onContinue) }) {
            Column {
                Text(stringResource(if (running.paused) R.string.home_paused_for else R.string.home_running_for,
                    "%02d:%02d".format(elapsed / 60, elapsed % 60)), color = KColors.Muted, fontSize = 11.sp)
                Text(name, color = KColors.White, fontSize = 19.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                running.now?.let { now ->
                    Text(stringResource(R.string.home_running_at, now.exercise, now.set, now.exerciseNumber, now.exerciseCount),
                        color = KColors.Soft, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Nothing has been trained from a routine yet: a free workout is the way in, watch or not. */
@Composable
internal fun HomeFirstStart(free: () -> Unit, add: () -> Unit, startPadding: Dp = 16.dp, endPadding: Dp = 16.dp) {
    Column(Modifier.padding(start = startPadding, end = endPadding).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ActionButton(stringResource(R.string.home_free_workout), KColors.AccentFill, KColors.OnAccent, outlined = false,
            modifier = Modifier.fillMaxWidth(), onClick = free, icon = KIcon.Play)
        ActionButton(stringResource(R.string.home_new_routine), KColors.SurfaceRaised, KColors.White, outlined = false,
            modifier = Modifier.fillMaxWidth(), onClick = add, icon = KIcon.Plus)
    }
}
