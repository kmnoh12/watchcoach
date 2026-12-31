package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.runtime.setValue
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.testTag
import kotlinx.coroutines.launch
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Indication
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import dev.kyungmin.watchcoach.phone.HomeWeeks
import dev.kyungmin.watchcoach.phone.LocaleFormat
import dev.kyungmin.watchcoach.phone.BuildConfig
import dev.kyungmin.watchcoach.phone.R
import dev.kyungmin.watchcoach.phone.WorkoutRoutine
import dev.kyungmin.watchcoach.phone.muscleSummary
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

internal enum class RootTab(val icon: KIcon, val title: Int) {
    HOME(KIcon.Home, R.string.tab_home),
    RECORDS(KIcon.Records, R.string.tab_records),
    STATS(KIcon.Stats, R.string.tab_stats),
    CALIBRATION(KIcon.Calibrate, R.string.tab_calibrate),
    MENU(KIcon.Menu, R.string.tab_menu),
}

internal val visibleTabs = RootTab.entries.filterNot { it == RootTab.CALIBRATION }

/** False on the first frame, true right after: lets values animate in when a screen opens. */
@Composable
fun rememberEntered(): Boolean {
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    return entered
}

/** A short tick for a tap; every tappable surface goes through this so the whole app feels the same. */
@Composable
fun rememberTapHaptic(): () -> Unit {
    val view = androidx.compose.ui.platform.LocalView.current
    return remember(view) { { view.performTapHaptic() } }
}

/** The same tick is used by Compose and classic Android controls. */
internal fun android.view.View.performTapHaptic() {
    if (isEnabled) performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
}

/**
 * A switch flip: Android 14+ has dedicated on/off haptics (Samsung maps them to its own switch feel);
 * older phones fall back to the common tap.
 */
internal fun android.view.View.performToggleHaptic(on: Boolean) {
    if (!isEnabled) return
    if (android.os.Build.VERSION.SDK_INT >= 34) performHapticFeedback(
        if (on) android.view.HapticFeedbackConstants.TOGGLE_ON else android.view.HapticFeedbackConstants.TOGGLE_OFF)
    else performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
}

@Composable
internal fun tapToggleChange(onChange: (Boolean) -> Unit): (Boolean) -> Unit {
    val view = androidx.compose.ui.platform.LocalView.current
    return { on -> view.performToggleHaptic(on); onChange(on) }
}

/** Wrap a Material callback, so disabled controls and programmatic updates stay silent. */
@Composable
internal fun tapAction(onClick: () -> Unit): () -> Unit {
    val tick = rememberTapHaptic()
    return { tick(); onClick() }
}

@Composable
internal fun <T> tapValueChange(onChange: (T) -> Unit): (T) -> Unit {
    val tick = rememberTapHaptic()
    return { value -> tick(); onChange(value) }
}

/** Plain clickable that also ticks, for surfaces that do not use the press shrink. */
@Composable
fun Modifier.tapClickable(onClick: () -> Unit): Modifier = tapClickable(enabled = true, onClick = onClick)

@Composable
fun Modifier.tapClickable(enabled: Boolean = true, onClickLabel: String? = null, role: Role? = null, onClick: () -> Unit): Modifier =
    this.clickable(enabled = enabled, onClickLabel = onClickLabel, role = role, onClick = tapAction(onClick))

@Composable
fun Modifier.tapClickable(interactionSource: MutableInteractionSource?, indication: Indication?, enabled: Boolean = true,
    onClickLabel: String? = null, role: Role? = null, onClick: () -> Unit): Modifier =
    this.clickable(interactionSource = interactionSource, indication = indication, enabled = enabled,
        onClickLabel = onClickLabel, role = role, onClick = tapAction(onClick))

@Composable
fun Modifier.tapToggleable(value: Boolean, interactionSource: MutableInteractionSource, indication: Indication?,
    enabled: Boolean = true, role: Role? = null, onValueChange: (Boolean) -> Unit): Modifier =
    this.toggleable(value, interactionSource, indication, enabled, role, tapToggleChange(onValueChange))

@Composable
fun Modifier.tapSelectable(selected: Boolean, enabled: Boolean = true, role: Role? = null, onClick: () -> Unit): Modifier =
    this.selectable(selected, enabled = enabled, role = role, onClick = tapAction(onClick))

/** Press feedback shared by every tappable surface: a small shrink on the UI curve. */
@Composable
fun Modifier.pressable(onClick: () -> Unit): Modifier = pressable(enabled = true, onClick = onClick)

@Composable
fun Modifier.pressable(enabled: Boolean, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, Motion.ui(), label = "press")
    return this.scale(scale).tapClickable(interactionSource = source, indication = null, enabled = enabled, onClick = onClick)
}

/** [pressable] that also reacts to a long press (a firmer haptic): used by lists that enter a selection mode. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.pressableLong(onLongClick: () -> Unit, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, Motion.ui(), label = "press")
    return this.scale(scale).tapCombinedClickable(interactionSource = source, indication = null,
        onLongClick = onLongClick, onClick = onClick)
}

/** Long-only titles keep their inert short tap silent. Long presses retain the firmer feedback. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.tapCombinedClickable(enabled: Boolean = true, onClickLabel: String? = null, role: Role? = null,
    onLongClickLabel: String? = null, onLongClick: (() -> Unit)? = null, onDoubleClick: (() -> Unit)? = null,
    hapticOnClick: Boolean = true, hapticOnLongClick: Boolean = true, onClick: () -> Unit): Modifier {
    val tick = rememberTapHaptic()
    val view = androidx.compose.ui.platform.LocalView.current
    return this.combinedClickable(enabled = enabled, onClickLabel = onClickLabel, role = role,
        onLongClickLabel = onLongClickLabel,
        onLongClick = onLongClick?.let { action ->
            {
                if (hapticOnLongClick) view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                action()
            }
        },
        onDoubleClick = onDoubleClick?.let { action ->
            { tick(); action() }
        },
        onClick = { if (hapticOnClick) tick(); onClick() })
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.tapCombinedClickable(interactionSource: MutableInteractionSource, indication: Indication?,
    onLongClick: () -> Unit, onClick: () -> Unit): Modifier {
    val view = androidx.compose.ui.platform.LocalView.current
    return this.combinedClickable(interactionSource = interactionSource, indication = indication,
        onLongClick = {
            view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            onLongClick()
        },
        onClick = tapAction(onClick))
}

/**
 * Tab bar that floats above the screen. Only the chosen tab shows its label and widens; press and slide to move
 * the highlight along with the finger, release to switch. The bar stays alive across tab changes, so it can animate.
 */
@Composable
fun FloatingTabBar(selected: Int, visible: Boolean, onSelect: (Int) -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(Motion.panel()) + slideInVertically(Motion.panel()) { it / 2 },
        exit = fadeOut(Motion.ui()) + slideOutVertically(Motion.ui()) { it / 2 },
    ) {
        TabBarBody(selected, onSelect)
    }
}

/**
 * The bar has the size of One UI's own bottom bar: the same distance between tabs and the same height for any number of
 * tabs, so only its width follows the count (247 dp for three, 324 dp for four). Narrower screens shrink the distance.
 */
private val TabPitch = 77.dp
private val TabThumbWidth = 85.dp
private val TabThumbHeight = 51.dp
private val TabBarInnerHeight = 51.5.dp // 59.5 dp with the 4 dp padding
private val TabBarPadding = 4.dp
private val TabBarSideMargin = 14.dp
private fun tabBarWidth(count: Int) = TabPitch * (count - 1) + TabThumbWidth + TabBarPadding * 2

@Composable
private fun TabBarBody(selected: Int, onSelect: (Int) -> Unit) {
    val count = visibleTabs.size
    val density = LocalDensity.current
    var preview by remember { mutableStateOf<Int?>(null) }
    val target = preview ?: selected
    // Spring motion: one spring for the pill (a small overshoot, the same whether pressed or released).
    val pillSpec = Motion.pillSettle<Float>()
    // Pressing the already selected button squashes it a little and it springs back.
    val pressScale by animateFloatAsState(if (preview != null && preview == selected) 0.94f else 1f, Motion.pressSquash(), label = "pillPress")
    // Each icon dips a little from its current size and comes back once when its tab is picked (no sudden shrink).
    val pops = remember { List(visibleTabs.size) { androidx.compose.animation.core.Animatable(1f) } }
    var lastTarget by remember { mutableIntStateOf(target) }
    LaunchedEffect(target) {
        if (target != lastTarget) {
            lastTarget = target
            pops[target].animateTo(1f, Motion.iconPop(), initialVelocity = -3.5f)
        }
    }
    // Concentric with the 6dp selected thumb inside a 4dp padding: 6 + 4 = 10 (KShape.Panel).
    val shape = KShape.Panel
    Box(
        Modifier
            .centeredContent(tabBarWidth(count) + TabBarSideMargin * 2)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(start = TabBarSideMargin, end = TabBarSideMargin, top = 12.dp, bottom = 9.dp)
            .then(if (!KTheme.palette.isDark) Modifier.lightCardShadow(shape) else Modifier)
            .clip(shape)
            .background(KColors.NavBar)
            .padding(TabBarPadding),
    ) {
        val measurer = rememberTextMeasurer()
        val labels = visibleTabs.map { stringResource(it.title) }
        val longestLabel = labels.maxOf { measurer.measure(it, TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold)).size.width }
        BoxWithConstraints(Modifier.fillMaxWidth().height(TabBarInnerHeight)) {
            val innerPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            // Selected button is 85 x 51 dp, independent of the phone's width. It only grows when the longest name
            // (a longer language, a larger system font) would not fit beside its icon, leaving 40 dp for each other tab.
            val maxThumb = with(density) { (innerPx - 24.dp.toPx() * (count - 1)).coerceAtLeast(innerPx / count) }
            val thumbWidth = with(density) {
                maxOf(TabThumbWidth.toPx(), minOf(longestLabel + 44.dp.toPx(), innerPx - 40.dp.toPx() * (count - 1)))
            }.coerceAtMost(maxThumb)
            val unit = ((innerPx - thumbWidth) / (count - 1)).coerceAtLeast(1f)
            val expansion = (thumbWidth / unit - 1f).coerceAtLeast(0f)
            // Animate only endpoint widths; skipped tabs never expand.
            val weights = visibleTabs.indices.map { index ->
                val weight by animateFloatAsState(
                    if (index == target) 1f + expansion else 1f, Motion.labelOpen(), label = "tabWeight$index",
                )
                weight
            }
            fun weight(i: Int) = weights[i]
            fun start(i: Int) = weights.take(i).sum() * unit
            val thumbLeft by animateFloatAsState(
                unit * target, pillSpec, label = "tabThumb",
            )

            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .offset { IntOffset(thumbLeft.roundToInt(), 0) }
                    .width(with(density) { thumbWidth.toDp() })
                    .height(TabThumbHeight)
                    .graphicsLayer { scaleX = pressScale; scaleY = pressScale }
                    .then(if (KTheme.palette.isDark) Modifier.shadow(3.dp, KShape.Control, ambientColor = Color.Black, spotColor = Color.Black) else Modifier)
                    .clip(KShape.Control).then(if (KTheme.palette.isDark) Modifier.background(Brush.linearGradient(listOf(KColors.NavPillTop, KColors.NavPillBottom))) else Modifier.background(KColors.NavPillTop)),
            )
            Row(Modifier.fillMaxSize()) {
                visibleTabs.forEachIndexed { index, tab ->
                    val icon = tab.icon
                    val titleRes = tab.title
                    val title = stringResource(titleRes)
                    val titleWidth = measurer.measure(title, TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold)).size.width
                    val labelScale = minOf(1f, (thumbWidth - with(density) { 44.dp.toPx() }) / titleWidth.coerceAtLeast(1))
                    val chosen = if (expansion != 0f) ((weight(index) - 1f) / expansion).coerceIn(0f, 1f) else if (index == target) 1f else 0f
                    val tint = lerp(KColors.Bone, KColors.OnAccent, chosen)
                    Row(
                        Modifier.weight(weight(index)).fillMaxHeight().testTag("nav-item-$index")
                            .graphicsLayer { if (index == selected) { scaleX = pressScale; scaleY = pressScale } },
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Center the drawn paths, not just their 24-unit canvas bounds.
                        val iconCenterCorrection = when (icon) {
                            KIcon.Stats -> (-22f / 24f).dp // path midpoint y=13
                            KIcon.Records -> (22f / 96f).dp // path midpoint y=11.75
                            else -> 0.dp
                        }
                        KIcon(icon, tint, modifier = Modifier.offset(y = iconCenterCorrection)
                            .graphicsLayer { pops[index].value.let { scaleX = it; scaleY = it } }, size = 22.dp,
                            filled = !KTheme.palette.isDark && index == target)
                        // The name opens with its tab: its width (and the gap before it) grows with the tab, so the icon
                        // slides aside smoothly instead of jumping when the text appears, and the name fades in as it opens.
                        Text(title, color = tint, fontSize = 14.sp * labelScale, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
                            modifier = Modifier
                                .layout { measurable, _ ->
                                    val natural = measurable.measure(androidx.compose.ui.unit.Constraints())
                                    val gap = (6.dp.toPx() * chosen).roundToInt()
                                    val width = (natural.width * chosen).roundToInt()
                                    layout(gap + width, natural.height) { natural.placeRelative(gap, 0) }
                                }
                                .clipToBounds()
                                .graphicsLayer { alpha = ((chosen - 0.3f) / 0.7f).coerceIn(0f, 1f) })
                    }
                }
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .testTag("nav-gesture")
                    .slidingSelection(
                        selected = selected,
                        indexAt = { x ->
                            visibleTabs.indices.firstOrNull { x < start(it) + weight(it) * unit } ?: count - 1
                        },
                        preview = { preview = it },
                        onSelect = onSelect,
                        strong = true,
                    ),
            )
        }
    }
}

class HomeActions(
    val openRoutine: (WorkoutRoutine) -> Unit,
    val routineMenu: (WorkoutRoutine) -> Unit,
    val freeWorkout: () -> Unit,
    val add: () -> Unit,
    val openRunning: () -> Unit,
    val openRunningList: () -> Unit,
    val togglePause: () -> Unit,
    val stop: () -> Unit,
    val startRoutine: (WorkoutRoutine) -> Unit,
    val openSettings: () -> Unit = {},
)

class RunningUi(val routineName: String, val detail: String, val paused: Boolean, val now: RunningNow? = null, val elapsedSeconds: () -> Long)

/** One weekday on the strip. [load] is null for a rest day, otherwise 0..TrainingLoad.MAX_SCORE. */
class WeekDayUi(val label: String, val load: Double?, val isToday: Boolean, val isFuture: Boolean)

/** One Monday-to-Sunday week: the header label, its seven days and how many workouts it holds. */
class WeekUi(val label: String, val days: List<WeekDayUi>, val count: Int)

private fun blankWeek(weeksAgo: Int) = WeekUi(
    if (weeksAgo == 1) HomeWeeks.KEY_LAST_WEEK else "${HomeWeeks.KEY_WEEKS_AGO_PREFIX}$weeksAgo",
    LocaleFormat.weekdayShorts(java.util.Locale.getDefault()).map { WeekDayUi(it, null, false, false) },
    0,
)

@Composable
private fun resolveWeekLabel(raw: String): String = when {
    raw == HomeWeeks.KEY_THIS_WEEK -> stringResource(R.string.home_this_week)
    raw == HomeWeeks.KEY_LAST_WEEK -> stringResource(R.string.home_last_week)
    raw.startsWith(HomeWeeks.KEY_WEEKS_AGO_PREFIX) -> {
        val n = raw.removePrefix(HomeWeeks.KEY_WEEKS_AGO_PREFIX).toIntOrNull() ?: 1
        countLabel(R.plurals.home_weeks_ago, n)
    }
    else -> raw
}

class RoutineRowUi2(val routine: WorkoutRoutine, val daysAgo: Int?)

class HomeUi(
    val week: List<WeekDayUi>,
    val weekCount: Int,
    val rows: List<RoutineRowUi2>,
    val longestRest: RoutineRowUi2?,
    /** How far back the week strip can be swiped. */
    val weeksBack: Int = 1,
    private val earlierWeek: (Int) -> WeekUi = ::blankWeek,
) {
    /** 0 is the current week, 1 last week, and so on. */
    fun week(weeksAgo: Int): WeekUi = if (weeksAgo == 0) WeekUi(HomeWeeks.KEY_THIS_WEEK, week, weekCount) else earlierWeek(weeksAgo)
}

@Composable
fun HomeScreen(ui: HomeUi, running: RunningUi?, actions: HomeActions, watch: Boolean? = null,
    watchAppMissing: Boolean = false, openWatchStore: (() -> Unit)? = null) {
    // Not saveable on purpose: a fresh home screen always starts on the current week.
    val weeks = remember(ui) { PagerState(currentPage = 0) { ui.weeksBack + 1 } }
    // One scroll position for single column and one per pane, kept while the window changes shape.
    val columnScroll = rememberScrollState()
    val leftScroll = rememberScrollState()
    val rightScroll = rememberScrollState()
    val leadCard: @Composable (Dp, Dp) -> Unit = { startPad, endPad ->
        val rested = ui.longestRest
        when {
            running != null -> HomeRunningCard(running, actions.openRunning, startPad, endPad)
            rested != null -> HomeStartCard(rested, onClick = { actions.openRoutine(rested.routine) }, onStart = { actions.startRoutine(rested.routine) }, startPad, endPad)
            else -> HomeFirstStart(actions.freeWorkout, actions.add, startPad, endPad)
        }
    }
    val bottomBar: @Composable (Dp, Dp) -> Unit = { startPad, endPad ->
        // The bar for a running workout fades in over the idle buttons (and back).
        AnimatedContent(
            targetState = running,
            transitionSpec = { fadeIn(Motion.ui()) togetherWith fadeOut(Motion.ui()) },
            label = "homeBottom",
        ) { current ->
            // Before any routine has been trained these two sit large at the top instead.
            if (current == null && ui.longestRest != null) {
                Box(Modifier.fillMaxWidth().padding(start = startPad, end = endPad, top = 10.dp, bottom = 12.dp), contentAlignment = Alignment.Center) {
                    ActionButton(stringResource(R.string.home_free_workout), KColors.SurfaceRaised, KColors.White, outlined = false,
                        modifier = Modifier.width(200.dp).height(47.dp), onClick = actions.freeWorkout)
                }
            } else if (current != null) {
                RunningBar(current, actions, startPad, endPad)
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(KColors.Bg)) {
        if (rememberTwoPanes(maxWidth, maxHeight + HomeTabBarRoom)) {
            TwoPanes(
                Modifier.fillMaxSize().centeredContent(1200.dp),
                left = {
                    Column(Modifier.fillMaxSize().testTag("leftPane")) {
                        Column(
                            Modifier
                                .weight(1f)
                                .verticalScroll(leftScroll)
                                .padding(top = 18.dp),
                        ) {
                            HomeHeader(ui, weeks, watch, running != null, actions.openSettings, PaneEdge, PaneInner, watchAppMissing, openWatchStore)
                            Spacer(Modifier.height(10.dp))
                            WeekStrip(ui, weeks, PaneEdge, PaneInner)
                            Spacer(Modifier.height(14.dp))
                            leadCard(PaneEdge, PaneInner)
                            Spacer(Modifier.height(12.dp))
                        }
                        bottomBar(PaneEdge, PaneInner)
                    }
                },
                right = {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .testTag("rightPane")
                            .verticalScroll(rightScroll)
                            .padding(top = 18.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = PaneInner, end = PaneEdge, top = 8.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(stringResource(R.string.home_my_routines), color = KColors.Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            if (running == null && ui.longestRest != null) NewRoutineButton(actions.add)
                        }
                        Box(Modifier.fillMaxWidth().padding(start = PaneInner, end = PaneEdge).height(1.5.dp).background(KColors.Divider))
                        ui.rows.forEach { row ->
                            RoutineRow(
                                row,
                                onClick = { actions.openRoutine(row.routine) },
                                onMenu = { actions.routineMenu(row.routine) },
                                onStart = if (running == null) ({ actions.startRoutine(row.routine) }) else null,
                                startPadding = PaneInner,
                                endPadding = PaneEdge,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                },
            )
        } else {
            Column(Modifier.fillMaxSize().centeredContent()) {
                Column(
                    Modifier
                        .weight(1f)
                        .verticalScroll(columnScroll)
                        .padding(top = 18.dp),
                ) {
                    HomeHeader(ui, weeks, watch, running != null, actions.openSettings,
                        watchAppMissing = watchAppMissing, openWatchStore = openWatchStore)
                    Spacer(Modifier.height(10.dp))
                    WeekStrip(ui, weeks)
                    Spacer(Modifier.height(14.dp))
                    leadCard(16.dp, 16.dp)
                    Spacer(Modifier.height(if (running == null && ui.longestRest != null) 6.dp else 14.dp))
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (running == null && ui.longestRest != null) 0.dp else 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.home_my_routines), color = KColors.Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        if (running == null && ui.longestRest != null) NewRoutineButton(actions.add)
                    }
                    Box(Modifier.fillMaxWidth().height(1.5.dp).background(KColors.Divider))
                    ui.rows.forEach { row ->
                        RoutineRow(row, onClick = { actions.openRoutine(row.routine) }, onMenu = { actions.routineMenu(row.routine) },
                            onStart = if (running == null) ({ actions.startRoutine(row.routine) }) else null)
                    }
                    Spacer(Modifier.height(12.dp))
                }
                bottomBar(16.dp, 16.dp)
            }
        }
    }
}

/** Adds a routine right where the routines are listed. */
@Composable
private fun NewRoutineButton(onClick: () -> Unit) {
    Row(Modifier.heightIn(min = 44.dp).pressable(onClick).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        KIcon(KIcon.Plus, KColors.Accent, size = 16.dp)
        Spacer(Modifier.width(4.dp))
        Text(stringResource(R.string.home_new_routine), color = KColors.Accent, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

/** Brighter than KColors.Hairline so the routine list rows read as separate rows on the near-black home. */

@Composable
internal fun WeekCount(ui: HomeUi, weeks: PagerState) {
    val page = weeks.currentPage
    val week = remember(ui, page) { ui.week(page) }
    val label = resolveWeekLabel(week.label)
    Text("$label ", color = KColors.Muted, fontSize = 13.sp, maxLines = 1, softWrap = false)
    Text(countLabel(R.plurals.home_week_count, week.count), color = KColors.Bone, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
}

/** Swipe right for earlier weeks, left to come back; every week uses the same bar scale. */
@Composable
private fun WeekStrip(ui: HomeUi, weeks: PagerState, startPadding: Dp = 16.dp, endPadding: Dp = 16.dp) {
    // Held by the strip, not by a week: bars grow in once with the screen and then just slide with the finger.
    val entered = rememberEntered()
    val scope = rememberCoroutineScope()
    // Read while composing, so what TalkBack hears is renewed when the visible week changes.
    val shown = weeks.currentPage
    val spoken = remember(ui, shown) { ui.week(shown) }
    val spokenLabel = resolveWeekLabel(spoken.label)
    val spokenCount = countLabel(R.plurals.home_week_count, spoken.count)
    val weekCd = stringResource(R.string.home_week_cd, spokenLabel, spokenCount)
    val prevWeekLabel = stringResource(R.string.home_prev_week)
    val nextWeekLabel = stringResource(R.string.home_next_week)
    val stripHeight = 31.dp + 15.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
    HorizontalPager(
        state = weeks,
        // Page 0 is this week and sits at the right end; older weeks come in from the left.
        reverseLayout = true,
        flingBehavior = PagerDefaults.flingBehavior(weeks, snapAnimationSpec = Motion.page()),
        modifier = Modifier.fillMaxWidth().height(stripHeight).clearAndSetSemantics {
            testTag = "week-strip"
            contentDescription = weekCd
            fun go(label: String, target: Int) = CustomAccessibilityAction(label) {
                scope.launch { weeks.animateScrollToPage(target, animationSpec = Motion.page()) }
                true
            }
            customActions = listOfNotNull(
                if (shown < ui.weeksBack) go(prevWeekLabel, shown + 1) else null,
                if (shown > 0) go(nextWeekLabel, shown - 1) else null,
            )
        },
    ) { page ->
        WeekBars(remember(ui, page) { ui.week(page) }.days, entered, startPadding, endPadding)
    }
}

@Composable
private fun WeekBars(week: List<WeekDayUi>, entered: Boolean, startPadding: Dp = 16.dp, endPadding: Dp = 16.dp) {
    val maxBar = 28.dp
    val minBar = 4.dp
    val stripHeight = 31.dp + 15.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
    Row(
        Modifier.fillMaxWidth().padding(start = startPadding, end = endPadding).height(stripHeight),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        week.forEach { day ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                val target = when {
                    day.load != null -> minBar + (maxBar - minBar) * (day.load / dev.kyungmin.watchcoach.core.TrainingLoad.MAX_SCORE).toFloat()
                    else -> minBar
                }
                val barHeight by animateDpAsState(if (entered) target else minBar, Motion.panel(), label = "bar")
                val color = when {
                    day.load != null -> if (KTheme.palette.isDark) KColors.Bone else KColors.Graphic
                    day.isToday -> if (KTheme.palette.isDark) KColors.Sage else KColors.Bone
                    day.isFuture -> if (KTheme.palette.isDark) KColors.Surface else KColors.SurfaceRaised
                    else -> KColors.SurfaceRaised
                }
                Box(Modifier.fillMaxWidth().height(barHeight).clip(androidx.compose.foundation.shape.RoundedCornerShape(3.dp)).background(color))
                Spacer(Modifier.height(3.dp))
                FitText(
                    day.label,
                    color = if (day.isToday) KColors.White else KColors.Muted,
                    fontSize = 10.sp,
                    fontWeight = if (day.isToday) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** [onStart] is null while a workout is running: only one can run at a time. */
@Composable
private fun RoutineRow(row: RoutineRowUi2, onClick: () -> Unit, onMenu: () -> Unit, onStart: (() -> Unit)?, startPadding: Dp = 16.dp, endPadding: Dp = 0.dp) {
    Column {
        Row(
            Modifier.fillMaxWidth().pressable(onClick).padding(start = startPadding, end = (endPadding - 12.dp).coerceAtLeast(0.dp), top = 11.dp, bottom = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val context = androidx.compose.ui.platform.LocalContext.current
            val emptyExercises = stringResource(R.string.routine_empty_exercises)
            val countText = countLabel(R.plurals.exercise_count, row.routine.exercises.size)
            val summary = row.routine.muscleSummary(emptyLabel = emptyExercises, formatPart = { dev.kyungmin.watchcoach.phone.DisplayLabels.bodyPart(context, it) })
            Column(Modifier.weight(1f)) {
                // A name typed in the app has no length limit; keep the row to two lines.
                Text(dev.kyungmin.watchcoach.phone.DisplayLabels.title(androidx.compose.ui.platform.LocalContext.current, row.routine.name), color = KColors.White, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                Text(stringResource(R.string.routine_summary_line, summary, countText), color = KColors.Soft, fontSize = 12.sp, maxLines = longTextLines(), overflow = TextOverflow.Ellipsis)
                // At the largest fonts the last-trained note moves under the name, which then gets the row's width.
                if (veryLargeText()) Text(
                    when (row.daysAgo) {
                        null -> stringResource(R.string.home_no_record)
                        0 -> stringResource(R.string.stats_today)
                        else -> "${row.daysAgo} " + countLabel(R.plurals.home_days_ago_unit, row.daysAgo)
                    },
                    color = KColors.Muted, fontSize = 12.sp,
                )
            }
            Spacer(Modifier.width(10.dp))
            if (veryLargeText()) Unit else when (row.daysAgo) {
                null -> Text(stringResource(R.string.home_no_record), color = KColors.Muted, fontSize = 12.sp)
                0 -> Text(stringResource(R.string.stats_today), color = KColors.Soft, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                else -> Column(horizontalAlignment = Alignment.End) {
                    Text("${row.daysAgo}", color = KColors.White, fontSize = 24.sp, fontWeight = FontWeight.Medium, letterSpacing = (-1).sp)
                    Text(countLabel(R.plurals.home_days_ago_unit, row.daysAgo), color = KColors.Muted, fontSize = 10.sp)
                }
            }
            onStart?.let { RoutineStartButton(dev.kyungmin.watchcoach.phone.DisplayLabels.title(androidx.compose.ui.platform.LocalContext.current, row.routine.name), onStart = it) }
            Box(Modifier.size(48.dp).tapClickable(onClick = onMenu), contentAlignment = Alignment.Center) {
                KIcon(KIcon.DotsVertical, KColors.Muted, size = 20.dp, contentDescription = stringResource(R.string.cd_item_menu, dev.kyungmin.watchcoach.phone.DisplayLabels.title(androidx.compose.ui.platform.LocalContext.current, row.routine.name)))
            }
        }
        Box(Modifier.fillMaxWidth().padding(start = if (endPadding > 0.dp) startPadding else 0.dp, end = endPadding).height(1.5.dp).background(KColors.Divider))
    }
}

@Composable
private fun RoutineStartButton(routineName: String, onStart: () -> Unit) {
    Box(Modifier.padding(start = 8.dp).size(48.dp).pressable(onStart), contentAlignment = Alignment.Center) {
        KIcon(KIcon.Play, KColors.White, size = 24.dp, filled = true, contentDescription = stringResource(R.string.cd_start_routine, routineName))
    }
}

@Composable
internal fun ActionButton(text: String, background: Color, content: Color, outlined: Boolean, modifier: Modifier, onClick: () -> Unit, icon: KIcon? = null) {
    // The scale sits outside clip/background so the fill, border and label shrink together as one piece.
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 0.92f else 1f,
        spring(dampingRatio = 0.45f, stiffness = 600f),
        label = "actionPress",
    )
    Box(
        modifier
            .height(52.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .kButton(background)
            .then(if (outlined) Modifier.border(0.5.dp, KColors.Outline, KShape.Control) else Modifier)
            .tapClickable(interactionSource = source, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        // The thin plus reads lighter than the label, so an icon+label pair is nudged slightly left to look centred.
        Row(Modifier.then(if (icon != null) Modifier.offset(x = (-1).dp) else Modifier), verticalAlignment = Alignment.CenterVertically) {
            icon?.let {
                KIcon(it, content, size = 20.dp, filled = it == KIcon.Play)
                Spacer(Modifier.width(6.dp))
            }
            // A label that does not fit (a longer language, a large system font) steps down, never below 14 dp of text.
            val fontScale = LocalDensity.current.fontScale
            var shrink by remember(text, fontScale) { mutableStateOf(1f) }
            Text(text, color = content, fontSize = 17.sp * shrink, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false,
                onTextLayout = { val floor = 14f / 17f / fontScale
                    if (it.didOverflowWidth && shrink > floor) shrink = maxOf(floor, shrink - 0.05f) })
        }
    }
}

@Composable
private fun RunningBar(running: RunningUi, actions: HomeActions, startPadding: Dp = 16.dp, endPadding: Dp = 16.dp) {
    val elapsed by produceState(running.elapsedSeconds(), running) {
        while (true) {
            value = running.elapsedSeconds()
            delay(1_000)
        }
    }
    Column(Modifier.pointerInput(Unit) {
        // Pulled up like a drawer: switch to the running routine's exercise list.
        var pulled = 0f
        detectVerticalDragGestures(
            onDragStart = { pulled = 0f },
            onVerticalDrag = { _, amount -> pulled += amount },
            onDragEnd = { if (pulled < -48f) actions.openRunningList() },
        )
    }) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(KColors.Accent))
        Box(Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.width(34.dp).height(4.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(2.dp)).background(KColors.Faint))
        }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 78.dp)
                .background(KColors.Bg)
                .padding(start = startPadding, end = endPadding, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).pressable(actions.openRunning)) {
                Text(dev.kyungmin.watchcoach.phone.DisplayLabels.title(androidx.compose.ui.platform.LocalContext.current, running.routineName), color = KColors.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(running.detail, color = KColors.Soft, fontSize = 12.sp, maxLines = 1)
                Text("%02d:%02d".format(elapsed / 60, elapsed % 60), color = KColors.Accent, fontSize = 22.sp, fontWeight = FontWeight.Medium)
            }
            Box(Modifier.size(64.dp).pressable(actions.togglePause), contentAlignment = Alignment.Center) {
                KIcon(if (running.paused) KIcon.Play else KIcon.Pause, KColors.White, size = 26.dp)
            }
            Box(Modifier.size(64.dp).pressable(actions.stop), contentAlignment = Alignment.Center) {
                KIcon(KIcon.Stop, KColors.White, size = 24.dp)
            }
        }
    }
}
