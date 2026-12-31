package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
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
@Composable
internal fun HomeHeader(ui: HomeUi, weeks: PagerState, watch: Boolean?, running: Boolean, openSettings: () -> Unit,
    startPadding: Dp = 16.dp, endPadding: Dp = 16.dp,
    watchAppMissing: Boolean = false, openWatchStore: (() -> Unit)? = null) {
    val gapPx = with(LocalDensity.current) { 8.dp.roundToPx() }
    val wrapGapPx = with(LocalDensity.current) { (if (openWatchStore != null) 0.dp else 4.dp).roundToPx() }
    Layout(
        modifier = Modifier.fillMaxWidth().padding(start = startPadding, end = endPadding),
        content = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.tab_home), color = KColors.White, fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
                if (watch != null || watchAppMissing) WatchState(watch == true, running, watchAppMissing, openWatchStore)
            }
            Row(verticalAlignment = Alignment.CenterVertically) { WeekCount(ui, weeks) }
            SettingsButton(openSettings)
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val right = measurables[1].measure(loose)
        val settings = measurables[2].measure(loose)
        val width = constraints.maxWidth
        val left = measurables[0].measure(loose.copy(maxWidth = (width - settings.width - gapPx).coerceAtLeast(0)))
        // The settings button keeps the top right corner; its touch area may reach past the short title row.
        fun Placeable.PlacementScope.placeSettings() = settings.placeRelative(width - settings.width, (left.height - settings.height) / 2)
        val beside = width - settings.width
        if (left.width + gapPx + right.width <= beside) {
            val height = maxOf(left.height, right.height)
            layout(width, height) {
                left.placeRelative(0, (height - left.height) / 2)
                right.placeRelative(beside - right.width, (height - right.height) / 2)
                placeSettings()
            }
        } else {
            val height = left.height + wrapGapPx + right.height
            layout(width, height) {
                left.placeRelative(0, 0)
                right.placeRelative((width - right.width).coerceAtLeast(0), left.height + wrapGapPx)
                placeSettings()
            }
        }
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
    if (openWatchStore != null) {
        val borderAlpha = if (KTheme.palette.isDark) 0.35f else 0.25f
        Box(
            Modifier
                .padding(start = 10.dp)
                .heightIn(min = 48.dp)
                .pressable(openWatchStore)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = spoken
                },
            contentAlignment = Alignment.Center,
        ) {
            Row(
                Modifier
                    .clip(KShape.Control)
                    .background(KColors.AccentWash)
                    .border(0.5.dp, KColors.Accent.copy(alpha = borderAlpha), KShape.Control)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KIcon(KIcon.Watch, KColors.Accent, size = 14.dp)
                Spacer(Modifier.width(4.dp))
                Text(label, color = KColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(2.dp))
                KIcon(KIcon.Forward, KColors.Accent, size = 13.dp)
            }
        }
    } else {
        Row(Modifier.padding(start = 14.dp)
            .semantics(mergeDescendants = true) { contentDescription = spoken },
            verticalAlignment = Alignment.CenterVertically) {
            KIcon(KIcon.Watch, KColors.Muted, size = 16.dp)
            Spacer(Modifier.width(4.dp))
            Text(label, color = KColors.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (connected) Box(Modifier.padding(start = 5.dp).size(6.dp).clip(CircleShape).background(KColors.Accent))
        }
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
