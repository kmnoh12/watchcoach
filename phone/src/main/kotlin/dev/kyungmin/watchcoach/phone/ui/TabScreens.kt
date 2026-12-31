package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import dev.kyungmin.watchcoach.phone.cardioDuration
import dev.kyungmin.watchcoach.phone.cardioMinutes
import dev.kyungmin.watchcoach.phone.cardioStats
import dev.kyungmin.watchcoach.phone.CardioStat
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.Role
import dev.kyungmin.watchcoach.phone.BuildConfig
import dev.kyungmin.watchcoach.phone.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import dev.kyungmin.watchcoach.phone.LocaleFormat
import dev.kyungmin.watchcoach.phone.DisplayLabels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import dev.kyungmin.watchcoach.phone.WorkoutRecord
import dev.kyungmin.watchcoach.updates.OtaAction
import dev.kyungmin.watchcoach.updates.OtaCard
import dev.kyungmin.watchcoach.updates.OtaMessages
import dev.kyungmin.watchcoach.updates.OtaNotice
import dev.kyungmin.watchcoach.updates.OtaRow
import dev.kyungmin.watchcoach.updates.OtaRowKind
import java.time.LocalDate
import java.time.YearMonth

/** The gear at the top right of every tab. The icon lines up with the page edge; the 48 dp touch area reaches past it. */
@Composable
internal fun SettingsButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.cd_settings)
    Box(modifier.offset(x = 12.dp).size(48.dp).clip(KShape.Control).semantics { contentDescription = label }
        .tapClickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        KIcon(KIcon.Settings, KColors.White, size = 24.dp)
    }
}

@Composable
private fun TabPage(
    title: String,
    right: String,
    openSettings: (() -> Unit)? = null,
    scroll: ScrollState? = rememberScrollState(), // null: the content scrolls itself
    panes: Boolean = false,
    back: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(KColors.Bg)
            .centeredContent(if (panes) 1200.dp else 600.dp)
            .then(if (scroll == null) Modifier else Modifier.verticalScroll(scroll))
            .padding(horizontal = if (panes) PaneEdge else 20.dp, vertical = 20.dp),
    ) {
        // In two columns the title and the month belong to the left column.
        Row(Modifier.fillMaxWidth(if (panes) 0.49f else 1f).heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
            if (back != null) {
                Box(Modifier.size(48.dp).tapClickable(onClick = back), contentAlignment = Alignment.Center) {
                    KIcon(KIcon.Back, KColors.White, size = 26.dp, contentDescription = stringResource(R.string.cd_back))
                }
            }
            Text(title, color = KColors.White, fontSize = 32.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            if (right.isNotEmpty()) Text(right, color = KColors.Muted, fontSize = 14.sp)
            if (openSettings != null) SettingsButton(openSettings, Modifier.padding(start = 4.dp))
        }
        content()
    }
}

@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
fun SectionCard(title: String, values: List<Pair<String, String>>, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        Text(title, color = KColors.Muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 6.dp))
        HairlineRule()
        values.forEach { (name, value) ->
            androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth().padding(vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(name, color = KColors.Soft, fontSize = 15.sp, modifier = Modifier.padding(end = 8.dp))
                Text(value, color = KColors.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            }
            HairlineRule()
        }
    }
}

@Composable
private fun HairlineRule() {
    Box(Modifier.fillMaxWidth().height(0.5.dp).background(KColors.Hairline))
}

@Composable
fun MetricGrid(metrics: List<Pair<String, String>>) {
    metrics.chunked(2).forEachIndexed { index, pair ->
        if (index > 0) HairlineRule()
        Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            pair.forEach { (value, title) ->
                Column(Modifier.weight(1f)) {
                    FitText(value, KColors.White, 30.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    Spacer(Modifier.height(2.dp))
                    Text(title, color = KColors.Muted, fontSize = 12.sp, style = hyphenatedStyle())
                }
            }
        }
    }
}

class RecordsActions(
    val openResult: () -> Unit,
    val openRecord: (WorkoutRecord) -> Unit,
    val monthChanged: (YearMonth) -> Unit,
    /** The three-dot menu of a record row: start from it, edit it, delete it. */
    val recordMenu: (WorkoutRecord) -> Unit = {},
    /** Delete the chosen rows after a confirmation; the flag is true when the user asked for every record of every month. */
    val deleteRecords: (List<WorkoutRecord>, Boolean) -> Unit = { _, _ -> },
    val openSettings: () -> Unit = {},
)

@Composable
fun RecordsScreen(
    records: List<WorkoutRecord>,
    initialMonth: YearMonth,
    lastResultTitle: String?,
    actions: RecordsActions,
) {
    val locale = LocaleFormat.activeLocale(LocalContext.current)
    var month by remember { mutableStateOf(initialMonth) }
    var selecting by remember { mutableStateOf(false) }
    // A selection belongs to the visible month and never includes hidden rows.
    var selected by remember(month, records) { mutableStateOf<Set<WorkoutRecord>>(emptySet()) }
    val monthRecords = remember(month, records) {
        val prefix = month.toString()
        records.filter { it.date.startsWith(prefix) }
    }
    androidx.activity.compose.BackHandler(selecting) { selecting = false; selected = emptySet() }
    val header: @Composable () -> Unit = {
        if (selecting) {
            val allChosen = monthRecords.isNotEmpty() && selected.containsAll(monthRecords)
            val selectionCount = selected.size.toString()
            val selectionLabel = stringResource(R.string.records_selected, selectionCount)
            val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
            var countShrink by remember(selectionLabel, fontScale) { mutableStateOf(1f) }
            @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
            androidx.compose.foundation.layout.FlowRow(
                Modifier.fillMaxWidth().heightIn(min = 76.dp).padding(top = 14.dp, bottom = 6.dp).testTag("records-header"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            ) {
                Row(
                    Modifier.align(Alignment.CenterVertically).padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.heightIn(min = 40.dp).testTag("select-all")
                        .semantics { this.selected = allChosen }
                        .tapClickable { selected = if (allChosen) emptySet() else monthRecords.toSet() },
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        RecordSelectionCircle(allChosen)
                        FitText(stringResource(R.string.filter_all), KColors.Soft, 11.5.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    }
                    Text(androidx.compose.ui.text.buildAnnotatedString {
                        append(selectionLabel)
                        val at = selectionLabel.indexOf(selectionCount)
                        if (at >= 0) addStyle(androidx.compose.ui.text.SpanStyle(color = KColors.Accent, fontWeight = FontWeight.Medium), at, at + selectionCount.length)
                    }, color = KColors.White, fontSize = 21.sp * countShrink, fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.4).sp, maxLines = 1, softWrap = false,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = RecordNumerals,
                        onTextLayout = { layout ->
                            val floor = 1f / fontScale
                            if (fontScale > 1.15f && countShrink > floor && (layout.hasVisualOverflow || layout.didOverflowWidth)) {
                                countShrink = maxOf(floor, countShrink - 0.05f)
                            }
                        })
                }
                Row(
                    Modifier.align(Alignment.CenterVertically),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.heightIn(min = 40.dp).tapClickable { selecting = false; selected = emptySet() }
                        .padding(horizontal = 4.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                        FitText(stringResource(R.string.action_cancel), KColors.Soft, 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    }
                    val canDelete = selected.isNotEmpty()
                    Row(Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(10.dp))
                        .background(KColors.DangerFill.copy(alpha = if (canDelete) 1f else 0.3f))
                        .tapClickable(enabled = canDelete) { actions.deleteRecords(selected.toList(), false) }
                        .padding(horizontal = 11.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        val ink = if (!canDelete) (if (KTheme.palette.isDark) KColors.Soft else KColors.Bone) else KColors.OnDangerDark
                        KIcon(KIcon.Trash, ink, size = 18.dp)
                        FitText(stringResource(R.string.action_delete), ink, 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().heightIn(min = 76.dp).padding(top = 14.dp).testTag("records-header"),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.records_title), color = KColors.White, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp,
                    modifier = Modifier.weight(1f))
                SettingsButton(actions.openSettings)
            }
        }
    }
    val dated = remember(records) { datedRecords(records) }
    val calendar: @Composable (dayHeight: Dp) -> Unit = { dayHeight ->
        val swipeStep = with(androidx.compose.ui.platform.LocalDensity.current) { 56.dp.toPx() }
        Column(Modifier.fillMaxWidth().testTag("records-calendar")
            .kPanel(if (KTheme.palette.isDark) RoundedCornerShape(14.dp) else KShape.Panel)
            .pointerInput(Unit) {
                var drag = 0f
                detectHorizontalDragGestures(
                    onDragStart = { drag = 0f }, onDragCancel = { drag = 0f },
                    onDragEnd = {
                        if (drag <= -swipeStep) { month = month.plusMonths(1); actions.monthChanged(month) }
                        else if (drag >= swipeStep) { month = month.minusMonths(1); actions.monthChanged(month) }
                        drag = 0f
                    },
                ) { _, delta -> drag += delta }
            }.padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MonthArrow(KIcon.Back) { month = month.minusMonths(1); actions.monthChanged(month) }
                AnimatedContent(targetState = month, modifier = Modifier.weight(1f),
                    transitionSpec = {
                        fadeIn(tween(Motion.UI_MS / 2, delayMillis = Motion.UI_MS / 2, easing = Motion.UiEasing)) togetherWith
                            fadeOut(tween(Motion.UI_MS / 2, easing = Motion.UiEasing))
                    }, label = "month") { m ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.Bottom) {
                        Text(stringResource(R.string.records_year, m.year), color = KColors.Muted, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                            style = RecordNumerals, modifier = Modifier.alignByBaseline())
                        Text(LocaleFormat.formatMonthShort(m.monthValue, locale), color = KColors.White, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.alignByBaseline())
                    }
                }
                MonthArrow(KIcon.Forward) { month = month.plusMonths(1); actions.monthChanged(month) }
            }
            Spacer(Modifier.height(4.dp))
            AnimatedContent(targetState = month, transitionSpec = {
                val dir = if (targetState > initialState) 1 else -1
                (slideInHorizontally(tween(Motion.UI_MS, easing = Motion.UiEasing)) { it / 3 * dir } +
                    fadeIn(tween(Motion.UI_MS, easing = Motion.UiEasing))) togetherWith
                    (slideOutHorizontally(tween(Motion.UI_MS, easing = Motion.UiEasing)) { -it / 3 * dir } +
                        fadeOut(tween(Motion.UI_MS / 2, easing = Motion.UiEasing)))
            }, label = "calendar") { m -> CalendarGrid(m, dated, dayHeight) }
        }
    }
    val monthLine: @Composable (Modifier) -> Unit = { monthLineModifier ->
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(monthLineModifier,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.records_for_month, LocaleFormat.formatMonthShort(month.monthValue, locale)), color = KColors.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("·", color = KColors.Faint)
                Text(countLabel(R.plurals.home_week_count, monthRecords.size), color = KColors.Soft, fontSize = 14.sp, fontWeight = FontWeight.Medium, style = RecordNumerals)
            }
        }
    }
    val list: @Composable () -> Unit = {
        if (monthRecords.isEmpty()) {
            Text(if (records.isEmpty()) stringResource(R.string.records_empty) else stringResource(R.string.records_month_empty), color = KColors.Muted, fontSize = 14.sp, modifier = Modifier.padding(vertical = 18.dp))
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            monthRecords.forEach { record ->
                RecordCard(record, selecting, record in selected, onMenu = { actions.recordMenu(record) },
                    onLongClick = { selecting = true; selected = selected + record }) {
                    if (selecting) selected = if (record in selected) selected - record else selected + record
                    else actions.openRecord(record)
                }
            }
        }
        Spacer(Modifier.height(100.dp))
    }
    // One scroll position for single column and one per pane, kept while the window changes shape.
    val columnScroll = rememberScrollState()
    val calendarScroll = rememberScrollState()
    val listScroll = rememberScrollState()
    var originY by remember { mutableIntStateOf(0) }
    BoxWithConstraints(Modifier.fillMaxSize().background(KColors.Bg).onGloballyPositioned { originY = it.positionInWindow().y.roundToInt() }) {
        val tabletop = rememberTabletop(maxHeight, originY)
        if (tabletop) {
            TabletopPanes(
                Modifier.fillMaxSize().centeredContent(1200.dp),
                top = {
                    BoxWithConstraints(Modifier.fillMaxSize().testTag("topPane")) {
                        val dayHeight = ((maxHeight - 156.dp) / 6).coerceIn(32.dp, 54.dp)
                        Column(Modifier.fillMaxSize().verticalScroll(calendarScroll).padding(horizontal = PaneEdge, vertical = 4.dp)) {
                            header()
                            calendar(dayHeight)
                        }
                    }
                },
                bottom = {
                    Column(Modifier.fillMaxSize().verticalScroll(listScroll).padding(horizontal = PaneEdge).testTag("bottomPane")) {
                        monthLine(Modifier.padding(start = 2.dp, top = 12.dp, bottom = 10.dp))
                        list()
                    }
                },
            )
        } else if (rememberTwoPanes(maxWidth, maxHeight + TabBarRoom)) {
            // Under the header and the calendar's own chrome, the six possible weeks share what is left.
            val dayHeight = ((maxHeight - 186.dp) / 6).coerceIn(40.dp, 64.dp)
            TwoPanes(
                Modifier.fillMaxSize().centeredContent(1200.dp),
                left = {
                    Column(Modifier.fillMaxSize().verticalScroll(calendarScroll).padding(start = PaneEdge, end = PaneInner, bottom = 12.dp)
                        .testTag("leftPane")) {
                        header()
                        calendar(dayHeight)
                    }
                },
                right = {
                    Column(Modifier.fillMaxSize().verticalScroll(listScroll).padding(start = PaneInner, end = PaneEdge)
                        .testTag("rightPane")) {
                        monthLine(Modifier.heightIn(min = 76.dp).padding(start = 2.dp, top = 14.dp))
                        list()
                    }
                },
            )
        } else {
            Column(Modifier.fillMaxSize().centeredContent().verticalScroll(columnScroll).padding(horizontal = 16.dp)) {
                header()
                calendar(40.dp)
                monthLine(Modifier.padding(start = 2.dp, top = 24.dp, bottom = 10.dp))
                list()
            }
        }
    }
}

// Tabular numerals are used only in the records.
private val RecordNumerals = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum")

@Composable
private fun RecordSelectionCircle(checked: Boolean) {
    Box(Modifier.size(26.dp).clip(CircleShape)
        .background(if (checked) KColors.AccentFill else Color.Transparent)
        .border(2.dp, if (checked) KColors.Accent else KColors.Muted, CircleShape), contentAlignment = Alignment.Center) {
        if (checked) KIcon(KIcon.Check, KColors.OnAccent, size = 15.dp)
    }
}

@Composable
private fun MonthArrow(icon: KIcon, onClick: () -> Unit) {
    val description = if (icon == KIcon.Back) stringResource(R.string.cd_prev_month) else stringResource(R.string.cd_next_month)
    Box(Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).background(KColors.SurfaceRaised)
        .semantics { contentDescription = description }
        .pressable(onClick), contentAlignment = Alignment.Center) {
        KIcon(icon, KColors.Soft, size = 17.dp)
    }
}

private data class DatedRecord(
    val date: LocalDate,
    val record: WorkoutRecord,
)

private fun datedRecords(records: List<WorkoutRecord>) = records.mapNotNull { record ->
    runCatching { LocalDate.parse(record.date) }.getOrNull()?.let { DatedRecord(it, record) }
}

internal fun calendarMonthRingProgress(month: YearMonth, records: List<WorkoutRecord>): Map<Int, Float> =
    monthProgress(month, datedRecords(records))

/**
 * Computes per-day ring progress (`0.4f..1.0f`) for [month] by comparing each workout against
 * same-routine sessions within its trailing 30-day window (`D - 30 days .. D`).
 */
private fun monthProgress(month: YearMonth, dated: List<DatedRecord>): Map<Int, Float> {
    if (dated.isEmpty()) return emptyMap()
    val byTitle = dated.filter { !it.record.cardioOnly }.groupBy { it.record.title }
    val dayProgress = mutableMapOf<Int, Float>()
    for (entry in dated) {
        if (entry.date.year != month.year || entry.date.monthValue != month.monthValue) continue
        val progress = if (entry.record.cardioOnly) 1f else recordRingProgress(entry, byTitle[entry.record.title].orEmpty())
        val day = entry.date.dayOfMonth
        val existing = dayProgress[day]
        if (existing == null || progress > existing) {
            dayProgress[day] = progress
        }
    }
    return dayProgress
}

internal fun recordRingProgress(target: WorkoutRecord, allRecords: List<WorkoutRecord>): Float {
    if (target.cardioOnly) return 1f
    val targetDate = runCatching { LocalDate.parse(target.date) }.getOrNull() ?: return 1.0f
    val sameRoutine = allRecords.mapNotNull { record ->
        if (record.cardioOnly || record.title != target.title) return@mapNotNull null
        runCatching { LocalDate.parse(record.date) }.getOrNull()?.let { DatedRecord(it, record) }
    }
    return recordRingProgress(DatedRecord(targetDate, target), sameRoutine)
}

private fun recordRingProgress(target: DatedRecord, sameRoutineRecords: List<DatedRecord>): Float {
    val windowStart = target.date.minusDays(30)
    val cohort = sameRoutineRecords.filter { !it.date.isBefore(windowStart) && !it.date.isAfter(target.date) }
    // Ensure target is always part of the normalization cohort even when passed outside allRecords.
    val evalCohort = cohort + target
    val rawMaxVol = evalCohort.maxOf { it.record.volumeKg.coerceAtLeast(0.0) }
    val maxMin = maxOf(1, evalCohort.maxOf { it.record.minutes.coerceIn(1, 120) })

    fun score(record: WorkoutRecord): Float {
        val clampedMinutes = record.minutes.coerceIn(1, 120)
        val minRatio = clampedMinutes.toFloat() / maxMin
        if (rawMaxVol == 0.0) return minRatio
        val volRatio = (record.volumeKg.coerceAtLeast(0.0) / rawMaxVol).toFloat()
        return 0.7f * volRatio + 0.3f * minRatio
    }

    val bestScore = evalCohort.maxOf { score(it.record) }
    val currentScore = score(target.record)
    val rawRatio = if (bestScore <= 0f) 1f else (currentScore / bestScore).coerceIn(0f, 1f)
    return if (rawRatio >= 0.99f) 1.0f else 0.4f + 0.6f * rawRatio
}

@Composable
private fun CalendarGrid(month: YearMonth, dated: List<DatedRecord>, dayHeight: Dp = 40.dp) {
    val dayProgress = remember(month, dated) { monthProgress(month, dated) }
    val today = LocalDate.now()
    val cells: List<Int?> = List(month.atDay(1).dayOfWeek.value % 7) { null } + (1..month.lengthOfMonth()).toList()
    val circleSize = minOf(36.dp, (dayHeight - 2.dp).coerceAtLeast(24.dp))
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth()) {
            LocaleFormat.calendarWeekdaysSundayFirst(LocaleFormat.activeLocale(LocalContext.current)).forEach {
                Text(it, color = KColors.Muted, fontSize = 11.sp, fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center, modifier = Modifier.weight(1f).padding(top = 6.dp, bottom = 5.dp))
            }
        }
        cells.chunked(7).forEach { week ->
            Row(Modifier.fillMaxWidth()) {
                for (i in 0 until 7) {
                    val day = week.getOrNull(i)
                    Box(Modifier.weight(1f).height(dayHeight), contentAlignment = Alignment.Center) {
                        if (day != null) {
                            val progress = dayProgress[day]
                            val isToday = month.atDay(day) == today
                            Box(
                                Modifier.size(circleSize).drawBehind {
                                    val ringRadius = minOf(15.dp.toPx(), (size.minDimension / 2f - 2.dp.toPx()).coerceAtLeast(4f))
                                    if (progress != null) {
                                        val strokeWidth = 2.6.dp.toPx()
                                        if (isToday) {
                                            drawCircle(color = KColors.RecordToday, radius = ringRadius)
                                        }
                                        drawCircle(
                                            color = KColors.RecordTrack,
                                            radius = ringRadius,
                                            style = Stroke(width = strokeWidth),
                                        )
                                        drawArc(
                                            color = KColors.Accent,
                                            startAngle = -90f,
                                            sweepAngle = 360f * progress,
                                            useCenter = false,
                                            topLeft = Offset(center.x - ringRadius, center.y - ringRadius),
                                            size = Size(ringRadius * 2f, ringRadius * 2f),
                                            style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
                                        )
                                    } else if (isToday) {
                                        drawCircle(color = KColors.AccentWash, radius = ringRadius)
                                    }
                                },
                                contentAlignment = Alignment.Center,
                            ) {
                                val textColor = when {
                                    progress != null && isToday -> KColors.Accent
                                    progress != null || isToday -> KColors.Bone
                                    else -> KColors.RecordDay
                                }
                                val fontSize = if (progress != null) 13.5.sp else 14.sp
                                val fontWeight = when {
                                    progress != null && isToday -> FontWeight.ExtraBold
                                    progress != null -> FontWeight.Bold
                                    else -> FontWeight.Normal
                                }
                                Text(
                                    day.toString(),
                                    color = textColor,
                                    fontSize = fontSize,
                                    fontWeight = fontWeight,
                                    style = RecordNumerals.copy(
                                        lineHeight = fontSize,
                                        platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
                                        lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                                            alignment = androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
                                            trim = androidx.compose.ui.text.style.LineHeightStyle.Trim.Both,
                                        ),
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecordCard(record: WorkoutRecord, selecting: Boolean, checked: Boolean, onMenu: () -> Unit, onLongClick: () -> Unit, onClick: () -> Unit) {
    val locale = LocaleFormat.activeLocale(LocalContext.current)
    val menuDescription = stringResource(R.string.cd_record_menu, dev.kyungmin.watchcoach.phone.DisplayLabels.title(androidx.compose.ui.platform.LocalContext.current, record.title))
    val date = LocalDate.parse(record.date)
    val shape = RoundedCornerShape(14.dp)
    Row(Modifier.fillMaxWidth().testTag("record-${record.sessionId ?: record.date}")
        .semantics { if (selecting) this.selected = checked }
        .pressableLong(onLongClick, onClick)
        // Fill and ring live inside the press-scale layer so they redraw together with it.
        .drawBehind {
            val radius = androidx.compose.ui.geometry.CornerRadius(14.dp.toPx())
            drawRoundRect(if (checked) KColors.Selected else KColors.Surface, cornerRadius = radius)
            if (!KTheme.palette.isDark && !checked) drawRect(KColors.Divider, androidx.compose.ui.geometry.Offset(0f, size.height - 1.dp.toPx()),
                androidx.compose.ui.geometry.Size(size.width, 1.dp.toPx()))
            if (checked) {
                val w = 1.5.dp.toPx()
                drawRoundRect(if (KTheme.palette.isDark) KColors.Accent else KColors.Muted, topLeft = androidx.compose.ui.geometry.Offset(w / 2, w / 2),
                    size = androidx.compose.ui.geometry.Size(size.width - w, size.height - w),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius.x - w / 2),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(w))
            }
        }
        .padding(start = 12.dp, end = if (selecting) 14.dp else 6.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (selecting) RecordSelectionCircle(checked)
        val veryLarge = veryLargeText()
        val stackVolume = veryLarge || (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f &&
            !dev.kyungmin.watchcoach.phone.DisplayLabels.isKorean(androidx.compose.ui.platform.LocalContext.current))
        val context = LocalContext.current
        val calories = record.cardio.sumOf { it.kcal }
        val primary = if (record.cardioOnly) record.cardio.cardioStats(context).firstOrNull { it.primary } else null
        val metric = primary ?: if (record.cardioOnly && calories > 0)
            CardioStat(calories.toString(), "kcal", context.getString(R.string.result_calories)) else null
        val volume: @Composable (Alignment.Horizontal) -> Unit = { side ->
            Column(horizontalAlignment = side, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(androidx.compose.ui.text.buildAnnotatedString {
                    val unit = statsUnit()
                    append(metric?.value ?: volumeText(kotlin.math.round(unit.fromKg(record.volumeKg)), record.volumeKnown, locale))
                    withStyle(androidx.compose.ui.text.SpanStyle(color = KColors.Muted, fontSize = 12.sp, fontWeight = FontWeight.Normal)) {
                        append(" ${metric?.unit ?: unit.label}")
                    }
                }, color = KColors.White, fontSize = 17.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.2).sp, style = RecordNumerals)
                Text(metric?.label ?: stringResource(R.string.stats_volume), color = KColors.Muted, fontSize = 12.sp)
            }
        }
        Column(Modifier.size(if (veryLarge) 60.dp else 48.dp, if (veryLarge) 84.dp else 52.dp).clip(RoundedCornerShape(10.dp)).background(KColors.RecordTile),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text("${date.dayOfMonth}", color = KColors.Accent, fontSize = 20.sp, fontWeight = FontWeight.Medium, style = RecordNumerals)
            Text(LocaleFormat.weekdayShorts(locale)[date.dayOfWeek.value - 1],
                color = KColors.RecordTileSoft, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(dev.kyungmin.watchcoach.phone.DisplayLabels.title(androidx.compose.ui.platform.LocalContext.current, record.title), color = KColors.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp,
                maxLines = if (stackVolume) 3 else longTextLines(), overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            val minutes = cardioMinutes(record.cardio.sumOf { it.elapsedMs })
            val subtitle = if (record.cardioOnly) {
                listOfNotNull(
                    context.cardioDuration(minutes).takeIf { minutes > 0 },
                    "$calories kcal".takeIf { primary != null && calories > 0 },
                ).joinToString(" · ")
            } else {
                val strength = countLabel(R.plurals.records_duration_sets, record.sets, record.minutes, record.sets)
                if (minutes > 0) "$strength · ${stringResource(R.string.cardio_home)} ${context.cardioDuration(minutes)}" else strength
            }
            if (subtitle.isNotEmpty()) {
                val mixed = !record.cardioOnly && record.cardio.isNotEmpty()
                var size by remember(subtitle, stackVolume) { mutableStateOf(13f) }
                Text(subtitle, color = KColors.Soft, fontSize = size.sp,
                    maxLines = if (record.cardio.isNotEmpty()) Int.MAX_VALUE else if (veryLarge) 3 else 2, style = RecordNumerals,
                    onTextLayout = { layout ->
                        if (mixed && !stackVolume && layout.lineCount > 1 && size > 11f) size -= 0.5f
                    })
            }
            if (stackVolume && (!record.cardioOnly || metric != null)) volume(Alignment.Start)
        }
        if (!stackVolume && (!record.cardioOnly || metric != null)) volume(Alignment.End)
        if (!selecting) Box(Modifier.size(30.dp, 40.dp).semantics { contentDescription = menuDescription }.pressable(onMenu),
            contentAlignment = Alignment.Center) { KIcon(KIcon.Dots, KColors.Muted, size = 20.dp) }
    }
}

class StatsUi(
    val monthLabel: String,
    val workouts: List<dev.kyungmin.watchcoach.core.WorkoutLog> = emptyList(),
    val history: List<dev.kyungmin.watchcoach.core.ExerciseLog> = emptyList(),
    val bodies: Map<String, String> = emptyMap(),
    val weights: Map<String, Map<String, Double>> = emptyMap(),
    val names: Map<String, String> = emptyMap(),
    val nowMs: Long = System.currentTimeMillis(),
    /**
     * The body figure view. The app hands in its one kept view so switching tabs never builds and destroys a WebView;
     * without one (previews, tests) the figure area stays empty rather than loading a second copy of the page.
     */
    val figure: ((android.content.Context) -> dev.kyungmin.watchcoach.phone.Exercise3DView)? = null,
)

@Composable
private fun StatsPanel(title: String, heading: @Composable (String) -> Unit = { Text(it, color = KColors.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold) },
    content: @Composable () -> Unit) {
    Spacer(Modifier.height(14.dp))
    Column(Modifier.fillMaxWidth().kPanel(KShape.Panel).padding(horizontal = 14.dp, vertical = 14.dp)) {
        heading(title)
        content()
    }
}

@Composable
fun StatsScreen(ui: StatsUi, openSettings: () -> Unit = {}) {
    val scroll = rememberScrollState()
    if (ui.workouts.isEmpty() && ui.history.isEmpty()) {
        TabPage(stringResource(R.string.stats_title), ui.monthLabel, openSettings, scroll = scroll) {
            Spacer(Modifier.height(12.dp))
            HairlineRule()
            Text(stringResource(R.string.records_empty), color = KColors.Muted, fontSize = 14.sp, modifier = Modifier.padding(vertical = 18.dp))
        }
        return
    }
    val locale = LocaleFormat.activeLocale(LocalContext.current)
    val today = remember(ui) { java.time.Instant.ofEpochMilli(ui.nowMs).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay() }
    var radarDays by remember { mutableStateOf(7) }
    var cumulativeDays by remember { mutableStateOf(0) }
    val week = remember(ui, today) { dev.kyungmin.watchcoach.core.StatsAnalytics.weekVolumes(ui.workouts, today) }
    val lastWeek = remember(ui, today) { dev.kyungmin.watchcoach.core.StatsAnalytics.weekVolumes(ui.workouts, today, true) }
    val current = remember(ui, today, radarDays) {
        dev.kyungmin.watchcoach.core.StatsAnalytics.volumeByGroup(ui.history, ui.bodies::get, ui.weights::get, today, radarDays)
    }
    val previous = remember(ui, today, radarDays) {
        dev.kyungmin.watchcoach.core.StatsAnalytics.volumeByGroup(ui.history, ui.bodies::get, ui.weights::get, today, radarDays, true)
    }
    val records = remember(ui) { dev.kyungmin.watchcoach.core.StatsAnalytics.records(ui.history, ui.nowMs) }
    val selected = remember(ui, today, cumulativeDays) {
        ui.workouts.filter { dev.kyungmin.watchcoach.core.StatsAnalytics.inPeriod(it.epochDay, today, cumulativeDays) }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // The stats tab has no spacer for the tab bar under it, so its height is the whole window.
        val panes = rememberTwoPanes(maxWidth, maxHeight)
        TabPage(stringResource(R.string.stats_title), ui.monthLabel, openSettings, scroll = scroll, panes = panes) {
            StatsColumns(panes, listOf(
                {
                    StatsPanel(stringResource(R.string.stats_week_volume)) {
                        StatsWeekSummary(week, lastWeek)
                        StatsWeekChart(week, lastWeek)
                        StatsLegend(stringResource(R.string.stats_this_week), stringResource(R.string.stats_last_week))
                    }
                },
                {
                    StatsPanel(stringResource(R.string.stats_fatigue), { FatigueHeading(it) }) { StatsFatigue(ui) }
                },
                {
                    StatsHeading(stringResource(R.string.stats_new_records))
                    StatsRecords(records, ui.names, today)
                },
                {
                    StatsHeading(stringResource(R.string.stats_body_volume), radarDays, { radarDays = it })
                    StatsRadarChart(current, previous, radarDays != 0)
                    StatsLegend(if (radarDays == 0) stringResource(R.string.stats_all_period) else stringResource(R.string.stats_current_period), if (radarDays == 0) null else stringResource(R.string.stats_previous_period))
                },
                {
                    StatsHeading(stringResource(R.string.stats_cumulative), cumulativeDays, { cumulativeDays = it })
                    val minutes = selected.sumOf { it.minutes.toLong() }
                    val totals = run {
                        listOf(
                            stringResource(R.string.stats_count_workouts, statsNumber(selected.size.toDouble(), locale)) to stringResource(R.string.stats_workouts),
                            stringResource(R.string.stats_count_minutes, statsNumber(minutes.toDouble(), locale)) to stringResource(R.string.stats_total_time),
                            countLabel(R.plurals.stats_count_sets, if (selected.sumOf { it.sets.toLong() } == 1L) 1 else 2, statsNumber(selected.sumOf { it.sets.toLong() }.toDouble(), locale)) to stringResource(R.string.stats_total_sets),
                            statsUnit().let { "${statsNumber(kotlin.math.round(it.fromKg(selected.sumOf { row -> row.volumeKg })), locale)}${it.label}" } to stringResource(R.string.stats_total_volume),
                        )
                    }
                    MetricGrid(totals)
                    HairlineRule()
                },
                {
                    val byRoutine = remember(selected) { dev.kyungmin.watchcoach.core.WorkoutStats.byTitle(selected) }
                    StatsHeading(stringResource(R.string.stats_routine_sets), trailing = if (cumulativeDays == 0) stringResource(R.string.filter_all) else countLabel(R.plurals.stats_recent_days, cumulativeDays))
                    if (byRoutine.isEmpty()) {
                        Text(stringResource(R.string.home_no_record), color = KColors.Muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 14.dp))
                    } else {
                        byRoutine.forEach { (title, sets) ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(DisplayLabels.title(LocalContext.current, title), color = KColors.Soft, fontSize = 15.sp, modifier = Modifier.weight(1f))
                                Text(countLabel(R.plurals.stats_count_sets, if (sets.toLong() == 1L) 1 else 2, statsNumber(sets.toDouble(), locale)), color = KColors.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                            }
                            HairlineRule()
                        }
                    }
                },
            ))
            Spacer(Modifier.height(94.dp))
        }
    }
}

/** Which column each statistics section takes in two columns; the list order is the single-column order. */
private val StatsLeft = setOf(0, 2, 3)

/**
 * The sections stay the same composables whether stacked or in two columns (only their places change), so the chosen
 * periods, the fatigue slider and the body figure survive folding and split resizing.
 */
@Composable
private fun StatsColumns(panes: Boolean, sections: List<@Composable () -> Unit>) {
    var originX by remember { mutableIntStateOf(0) }
    val hinge = FoldState.hinge?.takeIf { it.vertical }
    Layout(
        content = {
            sections.forEachIndexed { index, section ->
                Column(Modifier.testTag("statsSection-$index")) { section() }
            }
        },
        modifier = Modifier.fillMaxWidth().testTag(if (panes) "statsTwoColumns" else "statsSingleColumn")
            .onGloballyPositioned { originX = it.positionInWindow().x.roundToInt() },
    ) { measurables, constraints ->
        val width = constraints.maxWidth.coerceAtLeast(0)
        val (start, end) = if (panes) splitAt(width, originX, hinge, PaneInner.roundToPx() * 2) else width to 0
        val placed = measurables.mapIndexed { index, measurable ->
            val left = !panes || index in StatsLeft
            val columnWidth = (if (left) start else width - end).coerceAtLeast(0)
            measurable.measure(Constraints(minWidth = columnWidth, maxWidth = columnWidth)) to left
        }
        var leftY = 0
        var rightY = 0
        val spots = placed.map { (item, left) ->
            if (left) (item to (0 to leftY)).also { leftY += item.height }
            else (item to (end to rightY)).also { rightY += item.height }
        }
        layout(width, maxOf(leftY, rightY)) { spots.forEach { (item, at) -> item.place(at.first, at.second) } }
    }
}

class UpdateUi(val message: String, val readyToInstall: Boolean, val busy: Boolean = false, val card: OtaCard? = null) {
    /** The card to draw; a plain message (before the first check, or from older callers) becomes a card of the same shape. */
    fun asCard(context: android.content.Context): OtaCard = card ?: OtaCard(
        headline = message,
        phone = OtaRow(context.getString(R.string.menu_phone), if (busy) context.getString(R.string.menu_checking) else context.getString(R.string.menu_unchecked), if (busy) OtaRowKind.WORKING else OtaRowKind.IDLE),
        watch = OtaRow(context.getString(R.string.menu_watch), if (busy) context.getString(R.string.menu_checking) else context.getString(R.string.menu_unchecked), if (busy) OtaRowKind.WORKING else OtaRowKind.IDLE),
        action = if (busy) OtaAction.WORKING else if (readyToInstall) OtaAction.INSTALL else OtaAction.CHECK,
        actionLabel = if (busy) context.getString(R.string.menu_checking) else if (readyToInstall) context.getString(R.string.menu_install) else context.getString(R.string.menu_check_update))
}

internal class UpdateActions(
    val check: ((UpdateUi) -> Unit) -> Unit,
    val install: () -> String?,
    val observe: (((UpdateUi) -> Unit) -> (() -> Unit))? = null,
)

/** The self-update rows and their button. A store build has no self-update (the store updates the app). */
@Composable
internal fun UpdateSection(actions: UpdateActions) {
    val context = LocalContext.current
    var state by remember { mutableStateOf(UpdateUi("", false)) }
    DisposableEffect(actions.observe) {
        val unsubscribe = actions.observe?.invoke { state = it }
        onDispose { unsubscribe?.invoke() }
    }
    val card = state.asCard(context)
    UpdateCard(card) {
        when (card.action) {
            OtaAction.WORKING -> Unit
            OtaAction.INSTALL -> {
                // The button answers at once; the coordinator's own states replace this a moment later.
                state = UpdateUi(card.headline, true, true, card.copy(headline = context.getString(R.string.menu_updating), action = OtaAction.WORKING, actionLabel = context.getString(R.string.menu_installing)))
                val refusal = actions.install()
                if (OtaMessages.isRefusal(context, refusal))
                    state = UpdateUi(refusal!!, false, false, card.copy(headline = refusal, action = OtaAction.CHECK, actionLabel = context.getString(R.string.menu_check_update)))
            }
            else -> {
                state = UpdateUi(context.getString(R.string.menu_checking_update), false, busy = true)
                actions.check { result -> state = result }
            }
        }
    }
}

internal class MenuActions(
    val openSettings: () -> Unit = {},
    val update: UpdateActions? = null,
)

@Composable
internal fun MenuScreen(version: String, actions: MenuActions, notice: OtaNotice? = null,
    onNoticeShown: () -> Unit = {}) {
    TabPage(stringResource(R.string.menu_title), "", actions.openSettings) {
        Spacer(Modifier.height(20.dp))
        UpdatedBanner(notice, onNoticeShown)
        Spacer(Modifier.height(28.dp))
        SectionCard(stringResource(R.string.menu_app), listOf(stringResource(R.string.menu_version) to version))
        if (actions.update != null) {
            Spacer(Modifier.height(28.dp))
            UpdateSection(actions.update)
        }
    }
}

@Composable
internal fun StoreDocument(title: Int, close: () -> Unit) {
    val resources = LocalContext.current.resources
    if (title == R.string.store_licenses) {
        // Far too long for one Text: only the paragraphs on screen are laid out.
        val paragraphs = remember(resources) {
            listOf(R.raw.store_licenses, R.raw.play_services_licenses).flatMap { file ->
                resources.openRawResource(file).bufferedReader().use { it.readText() }.trimEnd().split("\n\n")
            }
        }
        TabPage(stringResource(title), "", scroll = null, back = close) {
            LazyColumn(Modifier.fillMaxSize().padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                items(paragraphs) { Text(it, color = KColors.Soft, fontSize = 16.sp, lineHeight = 25.sp) }
            }
        }
        return
    }
    val body = stringResource(if (title == R.string.store_privacy) R.string.store_privacy_text else R.string.store_health_text)
    TabPage(stringResource(title), "", back = close) {
        Spacer(Modifier.height(20.dp))
        Text(body, color = KColors.Soft, fontSize = 16.sp, lineHeight = 25.sp)
    }
}

/** Shown once, at the top of the menu, the first time the app opens after it was replaced by an update. */
@Composable
private fun UpdatedBanner(notice: OtaNotice?, onShown: () -> Unit) {
    var visible by remember { mutableStateOf(notice != null) }
    LaunchedEffect(notice) {
        if (notice == null) return@LaunchedEffect
        visible = true
        kotlinx.coroutines.delay(3_800)
        visible = false
        kotlinx.coroutines.delay(400)
        onShown()
    }
    AnimatedVisibility(visible && notice != null, enter = fadeIn(tween(260)) + expandVertically(tween(260)), exit = fadeOut(tween(260)) + shrinkVertically(tween(260))) {
        Column {
            Row(
                Modifier.fillMaxWidth().then(if (KTheme.palette.isDark) Modifier.clip(KShape.Control).background(KColors.AccentCard) else Modifier.kPanel(KShape.Control))
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KIcon(KIcon.Check, KColors.Accent, Modifier.padding(end = 12.dp), 22.dp)
                Column {
                    Text(stringResource(R.string.menu_updated_to, notice?.to.orEmpty()), color = KColors.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.menu_updated_from, notice?.from.orEmpty()), color = KColors.Muted, fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/** Two fixed rows (phone, watch) and one button whose label and colour change in place, so nothing moves while updating. */
@Composable
private fun UpdateCard(card: OtaCard, onClick: () -> Unit) {
    val idleBeforeCheck = card.action == OtaAction.CHECK &&
        card.phone.kind == OtaRowKind.IDLE &&
        (card.watch == null || card.watch?.kind == OtaRowKind.IDLE)
    val headline = if (idleBeforeCheck) "" else card.headline
    Column(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.menu_update), color = KColors.Muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 6.dp))
        HairlineRule()
        UpdateRow(card.phone)
        HairlineRule()
        UpdateRow(card.watch ?: OtaRow(stringResource(R.string.menu_watch), stringResource(R.string.menu_disconnected), OtaRowKind.IDLE))
        HairlineRule()
        if (headline.isNotBlank()) {
            Spacer(Modifier.height(14.dp))
            Box(Modifier.fillMaxWidth().heightIn(min = 22.dp)) {
                Crossfade(headline, animationSpec = tween(200), label = "updateHeadline") {
                    Text(it, color = KColors.Muted, fontSize = 14.sp, maxLines = if (veryLargeText()) 2 else 1)
                }
            }
            Spacer(Modifier.height(10.dp))
        } else {
            Spacer(Modifier.height(16.dp))
        }
        UpdateButton(card.action, card.actionLabel, onClick)
    }
}

@Composable
private fun UpdateRow(row: OtaRow) {
    val bar by animateFloatAsState(row.progress ?: 0f, tween(300), label = "updateProgress")
    val color by animateColorAsState(
        when (row.kind) {
            OtaRowKind.READY -> KColors.Accent
            OtaRowKind.FAIL -> KColors.Red
            OtaRowKind.IDLE -> KColors.Muted
            else -> KColors.White
        }, tween(240), label = "updateRowColor")
    Column(Modifier.fillMaxWidth().heightIn(min = 60.dp), verticalArrangement = Arrangement.Center) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(row.device, color = KColors.Soft, fontSize = 15.sp, modifier = Modifier.weight(1f))
            Crossfade(row.text, animationSpec = tween(200), label = "updateRowText") {
                Text(it, color = color, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
        }
        // The bar's slot is always there, so a row never gets taller when a progress bar appears.
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(if (row.progress != null) KColors.Hairline else Color.Transparent)) {
            if (row.progress != null) Box(Modifier.fillMaxWidth(bar).height(3.dp).background(KColors.Accent))
        }
    }
}

@Composable
private fun UpdateButton(action: OtaAction, label: String, onClick: () -> Unit) {
    val working = action == OtaAction.WORKING
    val fill by animateColorAsState(when (action) {
        OtaAction.INSTALL -> KColors.AccentFill
        OtaAction.WORKING -> KColors.SurfaceRaised
        else -> Color.Transparent
    }, tween(240), label = "updateButtonFill")
    val outlined = action == OtaAction.CHECK || action == OtaAction.RETRY
    Box(
        Modifier
            .testTag("updateAction")
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .clip(KShape.Control)
            .background(fill)
            .then(if (outlined) Modifier.border(0.5.dp, KColors.Outline, KShape.Control) else Modifier)
            .then(if (working) Modifier else Modifier.pressable(onClick))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AnimatedVisibility(working) {
                Row {
                    CircularProgressIndicator(Modifier.size(18.dp), color = KColors.Accent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                }
            }
            Crossfade(label, animationSpec = tween(200), label = "updateButtonLabel") {
                Text(it, color = if (action == OtaAction.INSTALL) KColors.OnAccent else KColors.White, fontSize = 16.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
            }
        }
    }
}


