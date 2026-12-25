package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The workout on an unfolded screen: 3D with the exercise figures on the left, the set table and everything that is
 * touched on the right. The rest panel and the next-set banner stay inside the right pane.
 */
@Composable
internal fun ColumnScope.WorkoutPanes(
    viewer: @Composable BoxScope.(height: Dp) -> Unit,
    stats: @Composable () -> Unit,
    table: @Composable () -> Unit,
    controls: @Composable (paneHeight: Dp) -> Unit,
    overlays: @Composable BoxScope.() -> Unit,
) {
    TwoPanes(
        Modifier.weight(1f).fillMaxWidth(),
        left = {
            BoxWithConstraints(Modifier.fillMaxSize().testTag("leftPane").padding(start = PaneEdge, end = PaneInner, bottom = 12.dp)) {
                val paneWidth = maxWidth
                val paneHeight = maxHeight
                // Keep a tall narrow left pane from stretching the 3D camera into a skinny slit that clips wide barbells.
                val viewerCap = maxOf(220.dp, paneWidth * 1.15f)
                val statsCap = (paneHeight * 0.38f).coerceAtLeast(120.dp)
                Column(Modifier.fillMaxSize()) {
                    BoxWithConstraints(
                        Modifier.weight(1f, fill = false).fillMaxWidth().heightIn(max = viewerCap).clip(KShape.Panel),
                    ) {
                        val viewerHeight = maxHeight
                        Box(Modifier.fillMaxSize()) { viewer(viewerHeight) }
                    }
                    Spacer(Modifier.height(10.dp))
                    Column(Modifier.heightIn(max = statsCap).verticalScroll(rememberScrollState())) { stats() }
                }
            }
        },
        right = {
            BoxWithConstraints(Modifier.fillMaxSize().testTag("rightPane")) {
                val paneHeight = maxHeight
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) { table() }
                    controls(paneHeight)
                }
                overlays()
            }
        },
    )
}

/**
 * The workout in tabletop (half-open horizontal hinge) posture:
 * top half holds the title bar and 3D viewer angled toward the user;
 * bottom half holds the set table, rest bar, keypad and rest overlays below the crease.
 */
@Composable
internal fun WorkoutTabletop(
    editingOpen: Boolean,
    topBar: @Composable () -> Unit,
    viewer: @Composable BoxScope.(height: Dp) -> Unit,
    table: @Composable (wideBottom: Boolean, bottomHeight: Dp) -> Unit,
    bars: @Composable (wideBottom: Boolean, bottomHeight: Dp) -> Unit,
    wideSideKeypad: @Composable (bottomWidth: Dp, bottomHeight: Dp) -> Unit,
    narrowBottomKeypad: @Composable (bottomHeight: Dp, full: Boolean) -> Unit,
    overlays: @Composable BoxScope.() -> Unit,
) {
    TabletopPanes(
        Modifier.fillMaxSize(),
        top = {
            Column(Modifier.fillMaxSize().testTag("topPane").padding(bottom = 8.dp)) {
                topBar()
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(horizontal = PaneEdge).clip(KShape.Panel)) {
                    viewer(maxHeight)
                }
            }
        },
        bottom = {
            BoxWithConstraints(Modifier.fillMaxSize().testTag("bottomPane").padding(top = 8.dp)) {
                val bottomWidth = maxWidth
                val bottomHeight = maxHeight
                val wideBottom = bottomWidth >= 600.dp
                if (wideBottom) {
                    Row(Modifier.fillMaxSize()) {
                        Column(Modifier.weight(1f).fillMaxHeight()) {
                            Box(Modifier.weight(1f).fillMaxWidth()) { table(true, bottomHeight) }
                            bars(true, bottomHeight)
                        }
                        wideSideKeypad(bottomWidth, bottomHeight)
                    }
                } else {
                    val keypadFull = editingOpen && bottomHeight < 520.dp
                    Column(Modifier.fillMaxSize()) {
                        if (!keypadFull) {
                            Box(Modifier.weight(1f).fillMaxWidth()) { table(false, bottomHeight) }
                            bars(false, bottomHeight)
                        }
                        narrowBottomKeypad(bottomHeight, keypadFull)
                    }
                }
                overlays()
            }
        },
    )
}
