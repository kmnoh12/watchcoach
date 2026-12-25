package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** A fold crossing the window, in window pixels. [start]..[end] is along x for a [vertical] hinge, else along y. */
data class Hinge(val vertical: Boolean, val halfOpen: Boolean, val start: Int, val end: Int)

/** The fold the window has right now, fed by MainActivity; null on anything that does not fold. */
object FoldState {
    var hinge by mutableStateOf<Hinge?>(null)

    /** Height the system keyboard currently takes beyond the navigation bar, so typing does not change the layout. */
    var keyboardPx by mutableIntStateOf(0)
}

/** Outer edge of a pane, and half of the space between two panes. */
internal val PaneEdge = 16.dp
internal val PaneInner = 7.dp

/** Floating tab bar room under tab screens, counted back so tab screens switch at the same window size as the workout. */
internal val TabBarRoom = 86.dp
internal val HomeTabBarRoom = 68.dp

private val PaneMinWidth = 660.dp
private val PaneMinHeight = 540.dp
/** Once in two panes, a window a little under the limit keeps them, so a divider resting on the limit does not flip them. */
private val PaneSlack = 24.dp

/** Minimum height for each half in tabletop posture so neither the upper view nor the lower controls are crushed. */
private val TabletopMinPane = 200.dp

/** Room for two panes. Only the size counts, never the device: an unfolded screen, a tablet, or a large enough split window. */
internal fun hasTwoPanes(width: Dp, height: Dp, showing: Boolean = false): Boolean {
    val slack = if (showing) PaneSlack else 0.dp
    return width >= PaneMinWidth - slack && height >= PaneMinHeight - slack
}

@Composable
internal fun rememberTwoPanes(width: Dp, height: Dp): Boolean {
    val showing = remember { booleanArrayOf(false) }
    val keyboard = with(LocalDensity.current) { FoldState.keyboardPx.toDp() }
    return hasTwoPanes(width, height + keyboard, showing[0]).also { showing[0] = it }
}

/**
 * True when a horizontal hinge is half-open and leaves at least [TabletopMinPane] both above and below the crease.
 * Works purely from window geometry and [FoldingFeature], never from device names.
 */
internal fun isTabletop(height: Dp, originY: Int, hinge: Hinge?, density: Density): Boolean {
    if (hinge == null || hinge.vertical || !hinge.halfOpen) return false
    val heightPx = with(density) { height.roundToPx() }
    val minPanePx = with(density) { TabletopMinPane.roundToPx() }
    val from = hinge.start - originY
    val to = hinge.end - originY
    return to >= from && from >= minPanePx && (heightPx - to) >= minPanePx
}

@Composable
internal fun rememberTabletop(height: Dp, originY: Int): Boolean {
    val density = LocalDensity.current
    return isTabletop(height, originY, FoldState.hinge, density)
}

/**
 * Where a row of [width] px starting at window x [originX] is cut: the end of the left part and the start of the right.
 * At the hinge when it runs through the middle part, else halves with [gap] between. Always clamped inside `0..width`.
 */
internal fun splitAt(width: Int, originX: Int, hinge: Hinge?, gap: Int): Pair<Int, Int> {
    val safeSpan = width.coerceAtLeast(0)
    val safeGap = gap.coerceIn(0, safeSpan)
    if (hinge != null) {
        val from = hinge.start - originX
        val to = hinge.end - originX
        // A hinge near an edge (a split window just overlapping it) would leave one side unusably thin.
        val widen = ((safeGap - (to - from)) / 2).coerceAtLeast(0)
        if (to >= from && from >= safeSpan * 0.3f && to <= safeSpan * 0.7f) {
            val start = (from - widen).coerceIn(0, safeSpan)
            val end = (to + widen).coerceIn(start, safeSpan)
            return start to end
        }
    }
    return (safeSpan - safeGap) / 2 to (safeSpan + safeGap) / 2
}

/**
 * Where a column of [height] px starting at window y [originY] is cut for a horizontal hinge:
 * the bottom of the top pane and the top of the bottom pane. Always clamped inside `0..height`.
 */
internal fun splitAtVertical(height: Int, originY: Int, hinge: Hinge?, gap: Int): Pair<Int, Int> {
    val safeSpan = height.coerceAtLeast(0)
    val safeGap = gap.coerceIn(0, safeSpan)
    if (hinge != null && !hinge.vertical) {
        val from = hinge.start - originY
        val to = hinge.end - originY
        val widen = ((safeGap - (to - from)) / 2).coerceAtLeast(0)
        if (to >= from && from >= safeSpan * 0.2f && to <= safeSpan * 0.8f) {
            val start = (from - widen).coerceIn(0, safeSpan)
            val end = (to + widen).coerceIn(start, safeSpan)
            return start to end
        }
    }
    return (safeSpan - safeGap) / 2 to (safeSpan + safeGap) / 2
}

/**
 * Two equal panes, or panes meeting at the hinge when a vertical hinge runs down the window.
 * [left] and [right] each get the full height and draw their own padding.
 */
@Composable
internal fun TwoPanes(modifier: Modifier, left: @Composable () -> Unit, right: @Composable () -> Unit) {
    var originX by remember { mutableIntStateOf(0) }
    val hinge = FoldState.hinge?.takeIf { it.vertical }
    Layout(
        contents = listOf(left, right),
        modifier = modifier.onGloballyPositioned { originX = it.positionInWindow().x.roundToInt() },
    ) { (first, second), constraints ->
        val width = constraints.maxWidth.coerceAtLeast(0)
        val height = constraints.maxHeight.coerceAtLeast(0)
        val (start, end) = splitAt(width, originX, hinge, 0)
        val a = first.map { it.measure(Constraints.fixed(start, height)) }
        val b = second.map { it.measure(Constraints.fixed((width - end).coerceAtLeast(0), height)) }
        layout(width, height) {
            a.forEach { it.place(0, 0) }
            b.forEach { it.place(end, 0) }
        }
    }
}

/**
 * Top and bottom panes separated at a horizontal hinge for tabletop (half-open) posture.
 * Nothing is laid out across the crease.
 */
@Composable
internal fun TabletopPanes(
    modifier: Modifier,
    top: @Composable () -> Unit,
    bottom: @Composable () -> Unit,
    gap: Dp = 0.dp,
) {
    var originY by remember { mutableIntStateOf(0) }
    val hinge = FoldState.hinge?.takeIf { !it.vertical }
    Layout(
        contents = listOf(top, bottom),
        modifier = modifier.onGloballyPositioned { originY = it.positionInWindow().y.roundToInt() },
    ) { (first, second), constraints ->
        val width = constraints.maxWidth.coerceAtLeast(0)
        val height = constraints.maxHeight.coerceAtLeast(0)
        val (topEnd, bottomStart) = splitAtVertical(height, originY, hinge, gap.roundToPx())
        val a = first.map { it.measure(Constraints.fixed(width, topEnd)) }
        val b = second.map { it.measure(Constraints.fixed(width, (height - bottomStart).coerceAtLeast(0))) }
        layout(width, height) {
            a.forEach { it.place(0, 0) }
            b.forEach { it.place(0, bottomStart) }
        }
    }
}
