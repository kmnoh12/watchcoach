package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.ui.text.style.TextOverflow
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import kotlinx.coroutines.delay
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.compose.animation.core.animateFloatAsState
import dev.kyungmin.watchcoach.phone.AppLanguage
import dev.kyungmin.watchcoach.phone.LocaleFormat
import dev.kyungmin.watchcoach.phone.R
import kotlin.math.abs

/** One exercise row. [key] stays stable while the row is dragged around. */
class RoutineRowUi(
    val key: Int,
    val name: String,
    val subtitle: String,
    val thumbnail: () -> View,
    /** Completed / planned sets, only while this routine is being performed. */
    val doneSets: Int? = null,
    val plannedSets: Int = 0,
)

class RoutineDetailActions(
    val back: () -> Unit,
    val open: (index: Int) -> Unit,
    val info: (index: Int) -> Unit,
    val menu: (index: Int) -> Unit,
    /** Called for every single-step swap while dragging. */
    val move: (from: Int, to: Int) -> Unit,
    val moveFinished: () -> Unit,
    val primary: () -> Unit,
    val addExercise: () -> Unit,
    /** One entry per gap between two rows: linked, open, or null where nothing can be linked. */
    val chains: () -> List<Boolean?> = { emptyList() },
    /** Links or unlinks the rows around gap [index]; returns the old positions in their new order, null if refused. */
    val toggleChain: (index: Int) -> List<Int>? = { null },
)

/** Larger system text needs taller rows, or the second line is cut. */
private fun rowScale(fontScale: Float, korean: Boolean) =
    // Above 1.5 the name and the sets line both wrap; the longer languages need one line more.
    if (!korean && fontScale > 1.15f) fontScale.coerceAtMost(2f) * 1.4f
    else if (fontScale > 1.5f) fontScale.coerceAtMost(2f) * 1.1f else fontScale.coerceIn(1f, 1.35f)
private val RowHeight = 66.dp
private val RowStride = 74.dp
/** Middle of the gap between two pictures, measured from the top of the lower row. */
private val ChainCenter = (-4).dp
/** Wide enough for a finger, and so much lower that it takes no more of the two pictures than a 40 dp square. */
private val ChainTouchWidth = 48.dp
private val ChainTouchHeight = 35.dp

@Composable
fun RoutineDetailScreen(
    title: String,
    rows: List<RoutineRowUi>,
    primaryLabel: String?,
    primaryIcon: KIcon,
    showHandle: Boolean,
    actions: RoutineDetailActions,
    preparationContent: (@Composable () -> Unit)? = null,
    addFilled: Boolean = false,
    /** Pencil next to the title; null hides it. */
    onRename: (() -> Unit)? = null,
    /** Running workout clock shown at the right of the title row; null when no workout runs. */
    elapsedSeconds: (() -> Long)? = null,
    paused: Boolean = false,
    /** Three-dot menu at the far right of the title row while a workout runs; null hides it. */
    onMore: ((startSupersetSetup: () -> Unit) -> Unit)? = null,
) {
    val list = remember { mutableStateListOf<RoutineRowUi>().apply { addAll(rows) } }
    var chains by remember { mutableStateOf(actions.chains()) }
    var settingSupersets by remember { mutableStateOf(false) }
    val menu = remember { OverlayState() }
    BackHandler(settingSupersets) { settingSupersets = false }
    var draggedKey by remember { mutableStateOf<Int?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var moved by remember { mutableStateOf(false) }
    val rowHeight = RowHeight * rowScale(LocalDensity.current.fontScale, dev.kyungmin.watchcoach.phone.DisplayLabels.isKorean(androidx.compose.ui.platform.LocalContext.current))
    val rowStride = RowStride * rowScale(LocalDensity.current.fontScale, dev.kyungmin.watchcoach.phone.DisplayLabels.isKorean(androidx.compose.ui.platform.LocalContext.current))
    val stridePx = with(LocalDensity.current) { rowStride.toPx() }
    val haptic = LocalHapticFeedback.current

    Box(Modifier.fillMaxSize().background(KColors.Bg).centeredContent()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 110.dp),
        ) {
            item(key = "top") {
                Column {
                    Row(Modifier.fillMaxWidth().heightIn(min = 58.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(54.dp, 58.dp).pressable { if (settingSupersets) settingSupersets = false else actions.back() }, contentAlignment = Alignment.Center) {
                            KIcon(KIcon.Back, KColors.White, size = 28.dp, contentDescription = stringResource(R.string.cd_back))
                        }
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            // Longer languages: two smaller lines inside the same header height.
                            Text(title, color = KColors.White, fontSize = if (dev.kyungmin.watchcoach.phone.DisplayLabels.isKorean(androidx.compose.ui.platform.LocalContext.current)) 28.sp else 22.sp,
                                lineHeight = if (dev.kyungmin.watchcoach.phone.DisplayLabels.isKorean(androidx.compose.ui.platform.LocalContext.current)) androidx.compose.ui.unit.TextUnit.Unspecified else 25.sp, fontWeight = FontWeight.Medium, maxLines = longTextLines(),
                                overflow = TextOverflow.Ellipsis, modifier = if (onRename != null) Modifier.weight(1f, fill = false) else Modifier)
                            if (onRename != null) {
                                Box(Modifier.size(44.dp, 58.dp).pressable(onRename), contentAlignment = Alignment.Center) {
                                    KIcon(KIcon.Edit, KColors.Muted, size = 20.dp, contentDescription = stringResource(R.string.cd_rename_routine))
                                }
                            }
                        }
                        if (elapsedSeconds != null) {
                            val elapsed by produceState(elapsedSeconds(), elapsedSeconds, paused) {
                                while (true) {
                                    value = elapsedSeconds()
                                    if (paused) break
                                    delay(1_000)
                                }
                            }
                            Text(
                                "%02d:%02d".format(elapsed / 60, elapsed % 60),
                                color = if (paused) KColors.Muted else KColors.Accent,
                                fontSize = 20.sp, fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(end = 4.dp),
                            )
                        }
                        if (settingSupersets) {
                            Box(Modifier.size(50.dp, 58.dp).pressable { settingSupersets = false }, contentAlignment = Alignment.Center) {
                                Text(stringResource(R.string.action_done), color = KColors.Accent, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                            }
                        } else if (onMore != null || list.isNotEmpty()) {
                            val supersetLabel = stringResource(R.string.routine_superset_setup)
                            Box(Modifier.size(44.dp, 58.dp).pressable {
                                if (onMore != null) onMore { settingSupersets = true }
                                else menu.show(Overlay(true) { dismiss ->
                                    Column(Modifier.padding(bottom = 16.dp)) {
                                        SheetOptionRow(KIcon.Link, supersetLabel) { dismiss(); settingSupersets = true }
                                    }
                                })
                            }, contentAlignment = Alignment.Center) {
                                KIcon(KIcon.Dots, KColors.Muted, size = 24.dp, contentDescription = stringResource(R.string.cd_workout_menu))
                            }
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    preparationContent?.invoke()
                    Spacer(Modifier.height(10.dp))
                }
            }
            if (list.isEmpty()) {
                item(key = "empty") {
                    Column(Modifier.fillMaxWidth()) {
                        Box(Modifier.fillMaxWidth().height(0.5.dp).background(KColors.Hairline))
                        Text(
                            stringResource(R.string.routine_empty_exercises),
                            color = KColors.Muted,
                            fontSize = 14.sp,
                            modifier = Modifier.padding(vertical = 18.dp),
                        )
                    }
                }
            }
            itemsIndexed(list, key = { _, row -> row.key }) { index, row ->
                val dragging = draggedKey == row.key
                val above = chains.getOrNull(index - 1)
                val linkedAbove = above == true
                val linkedBelow = chains.getOrNull(index) == true
                val lift by animateFloatAsState(if (dragging) 1.03f else 1f, Motion.ui(), label = "lift")
                Box(
                    Modifier
                        .then(if (dragging) Modifier.zIndex(1f) else Modifier.animateItem(placementSpec = Motion.panel()))
                        .fillMaxWidth()
                        .height(rowStride)
                        .graphicsLayer { if (dragging) translationY = dragOffset }
                        .scale(lift)
                        .alpha(if (dragging) 0.85f else 1f)
                        .drawBehind { if (!dragging) drawSupersetPanel(linkedAbove, linkedBelow, rowHeight) }
                        .drawBehind { if (!dragging && !linkedBelow) drawLine(KColors.Hairline, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1f) },
                ) {
                    ExerciseRow(
                        row = row,
                        showHandle = showHandle,
                        onOpen = { actions.open(list.indexOfFirst { it.key == row.key }) },
                        onInfo = { actions.info(list.indexOfFirst { it.key == row.key }) },
                        onMenu = { actions.menu(list.indexOfFirst { it.key == row.key }) },
                        modifier = Modifier.pointerInput(row.key) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    draggedKey = row.key
                                    dragOffset = 0f
                                    moved = false
                                },
                                onDrag = { change, amount ->
                                    change.consume()
                                    dragOffset += amount.y
                                    val from = list.indexOfFirst { it.key == row.key }
                                    val step = when {
                                        dragOffset > stridePx / 2 -> 1
                                        dragOffset < -stridePx / 2 -> -1
                                        else -> 0
                                    }
                                    val to = from + step
                                    if (step != 0 && to in list.indices) {
                                        list.add(to, list.removeAt(from))
                                        actions.move(from, to)
                                        chains = actions.chains()
                                        dragOffset -= step * stridePx
                                        moved = true
                                    } else if (step != 0 && abs(dragOffset) > stridePx) {
                                        dragOffset = if (step > 0) stridePx else -stridePx
                                    }
                                },
                                onDragEnd = {
                                    draggedKey = null
                                    dragOffset = 0f
                                    if (moved) { actions.moveFinished(); chains = actions.chains() }
                                    moved = false
                                },
                                onDragCancel = {
                                    draggedKey = null
                                    dragOffset = 0f
                                    if (moved) { actions.moveFinished(); chains = actions.chains() }
                                    moved = false
                                },
                            )
                        },
                    )
                    if (settingSupersets && above != null && draggedKey == null) {
                        Chain(
                            linked = above,
                            description = stringResource(
                                if (above) R.string.cd_superset_unlink_pair else R.string.cd_superset_link_pair,
                                list[index - 1].name,
                                row.name,
                            ),
                            modifier = Modifier.align(Alignment.TopStart).offset(x = 33.dp - ChainTouchWidth / 2, y = ChainCenter - ChainTouchHeight / 2),
                        ) {
                            val at = list.indexOfFirst { it.key == row.key } - 1
                            actions.toggleChain(at)?.let { order ->
                                val before = list.toList()
                                order.forEachIndexed { slot, old -> if (list[slot] !== before[old]) list[slot] = before[old] }
                            }
                            chains = actions.chains()
                        }
                    }
                }
            }
        }
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(KColors.Bg)
                .drawBehind { drawLine(KColors.Hairline, Offset(0f, 0f), Offset(size.width, 0f), strokeWidth = 1f) }
                .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 18.dp),
        ) {
            if (primaryLabel != null) {
                RoutineButton(primaryLabel, primaryIcon, KColors.AccentFill, KColors.OnAccent, Modifier.weight(1f), actions.primary)
                Spacer(Modifier.width(12.dp))
            }
            RoutineButton(
                stringResource(R.string.routine_add_exercise),
                KIcon.Plus,
                if (addFilled) KColors.AccentFill else Color.Transparent,
                if (addFilled) KColors.OnAccent else KColors.White,
                Modifier.weight(1f),
                actions.addExercise,
            )
        }
        OverlayHost(menu)
    }
}

/** The one-tap link between two neighbouring exercises, sitting between their pictures. */
@Composable
private fun Chain(linked: Boolean, description: String, modifier: Modifier, onTap: () -> Unit) {
    // Holding a row starts a drag, so a hold that lands on the chain must not link anything when it is let go.
    Box(modifier.size(ChainTouchWidth, ChainTouchHeight).tapCombinedClickable(onLongClick = {}, hapticOnLongClick = false, onClick = onTap),
        contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(24.dp).clip(KShape.Control).background(if (linked && KTheme.palette.isDark) KColors.AccentWash else KColors.SurfaceRaised)
                .border(1.dp, if (linked && KTheme.palette.isDark) KColors.Accent else KColors.Bg, KShape.Control),
            contentAlignment = Alignment.Center,
        ) {
            KIcon(KIcon.Link, if (linked) KColors.Accent else KColors.Soft, size = 16.dp, contentDescription = description)
        }
    }
}

/** One panel behind the rows of a superset: square where it runs on to the next row. */
private fun DrawScope.drawSupersetPanel(linkedAbove: Boolean, linkedBelow: Boolean, rowHeight: Dp) {
    if (!linkedAbove && !linkedBelow) return
    val radius = 10.dp.toPx()
    val top = if (linkedAbove) -radius else 0f
    val bottom = if (linkedBelow) size.height + radius else rowHeight.toPx()
    clipRect(top = 0f, bottom = size.height, left = 0f, right = size.width) {
        drawRoundRect(if (KTheme.palette.isDark) KColors.Surface else KColors.SurfaceRaised, Offset(0f, top), Size(size.width, bottom - top), CornerRadius(radius))
    }
}

@Composable
private fun ExerciseRow(
    row: RoutineRowUi,
    showHandle: Boolean,
    onOpen: () -> Unit,
    onInfo: () -> Unit,
    onMenu: () -> Unit,
    modifier: Modifier,
) {
    val fontScale = LocalDensity.current.fontScale
    val korean = dev.kyungmin.watchcoach.phone.DisplayLabels.isKorean(androidx.compose.ui.platform.LocalContext.current)
    val veryLarge = fontScale > 1.5f || (!korean && fontScale > 1.15f)
    Row(
        modifier
            .fillMaxWidth()
            .height(RowHeight * rowScale(fontScale, korean))
            .pressable(onOpen)
            // Large text gives up the inner margin so both lines under the name fit.
            .padding(horizontal = 4.dp, vertical = if (LocalDensity.current.fontScale > 1.15f) 0.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val entered = rememberEntered()
        val fade by animateFloatAsState(if (entered) 1f else 0f, Motion.ui(), label = "thumb")
        AndroidView(factory = { row.thumbnail() }, modifier = Modifier.size(58.dp).alpha(fade))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            // Tighten a wrapped name to leave room for the sets line in the same row.
            var wrapped by remember(row.name) { mutableStateOf(false) }
            Text(row.name, color = KColors.White, fontSize = 15.sp, lineHeight = if (wrapped || veryLarge) 18.sp else androidx.compose.ui.unit.TextUnit.Unspecified, fontWeight = FontWeight.Medium,
                style = LocalTextStyle.current.copy(lineBreak = WholeWords),
                maxLines = if (veryLarge && !korean) 3 else 2, overflow = TextOverflow.Ellipsis, onTextLayout = { wrapped = it.lineCount > 1 })
            if (!wrapped) Spacer(Modifier.height(2.dp))
            // At a large system font the taller row has room for two tight lines, so sets and reps are not lost.
            val twoTight = LocalDensity.current.fontScale > 1.15f && LocalDensity.current.fontScale <= 1.5f
            Text(row.subtitle, color = KColors.Muted, fontSize = 12.sp,
                lineHeight = if (twoTight || veryLarge) 15.sp else if (wrapped) 16.sp else androidx.compose.ui.unit.TextUnit.Unspecified,
                maxLines = if (veryLarge) 3 else if (twoTight) 2 else if (wrapped) 1 else longTextLines(), overflow = TextOverflow.Ellipsis)
        }
        if (row.doneSets != null) {
            val finished = row.plannedSets > 0 && row.doneSets >= row.plannedSets
            Text(
                "${row.doneSets}/${row.plannedSets}",
                color = if (finished) KColors.Accent else if (row.doneSets > 0) KColors.White else KColors.Muted,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(end = 4.dp),
            )
        }
        val buttons = @Composable {
            Box(Modifier.size(38.dp, 48.dp).tapClickable(onInfo), contentAlignment = Alignment.Center) {
                KIcon(KIcon.Info, KColors.Muted, size = 20.dp, contentDescription = stringResource(R.string.cd_item_info, row.name))
            }
            Box(Modifier.size(40.dp, 48.dp).tapClickable(onMenu), contentAlignment = Alignment.Center) {
                KIcon(KIcon.Dots, if (showHandle) KColors.Accent else KColors.Muted, size = 22.dp, contentDescription = stringResource(R.string.cd_item_menu, row.name))
            }
        }
        // Stacked at the largest fonts, so the name and the sets line get their width.
        if (veryLarge) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) { buttons() }
        } else buttons()
    }
}

@Composable
internal fun RoutineButton(
    text: String,
    icon: KIcon,
    background: Color,
    content: Color,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .height(66.dp)
            .clip(KShape.Control)
            .background(background)
            .then(if (background == Color.Transparent) Modifier.border(0.5.dp, KColors.Outline, KShape.Control) else Modifier)
            .pressable(onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            KIcon(icon, content, size = 20.dp)
            Spacer(Modifier.width(8.dp))
            FitText(text, content, 17.sp, Modifier.weight(1f, fill = false), FontWeight.Medium, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

/** Title of the free-workout screen: today's date and the part of the day, e.g. "12월 1일, 오후 운동". */
internal fun freeWorkoutTitle(context: android.content.Context, now: java.time.LocalDateTime): String {
    val ctx = AppLanguage.wrap(context)
    val part = ctx.getString(
        when (now.hour) {
            in 5..10 -> R.string.free_workout_morning
            in 11..16 -> R.string.free_workout_afternoon
            in 17..20 -> R.string.free_workout_evening
            else -> R.string.free_workout_night
        },
    )
    val date = LocaleFormat.formatMonthDay(now.toLocalDate(), LocaleFormat.activeLocale(ctx))
    return ctx.getString(R.string.free_workout_title, date, part)
}
