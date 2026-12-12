package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/** Rest state derived from the model at a given clock time. */
data class RestClock(val resting: Boolean, val pausedRest: Boolean, val leftMs: Long, val totalMs: Long) {
    val leftSeconds: Int get() = ((leftMs + 999L) / 1000L).toInt()
    val fraction: Float get() = if (totalMs <= 0L) 0f else (leftMs.toFloat() / totalMs).coerceIn(0f, 1f)

    companion object {
        fun of(model: WorkoutUiModel, now: Long): RestClock = when {
            model.restEndAtMs > 0L -> {
                val total = (model.restEndAtMs - model.restStartAtMs).coerceAtLeast(1L)
                RestClock(true, false, (model.restEndAtMs - now).coerceAtLeast(0L), total)
            }
            model.pausedRestRemainingMs > 0L -> {
                val total = (model.exercises.getOrNull(model.exerciseIndex)?.restSeconds ?: 0) * 1000L
                RestClock(false, true, model.pausedRestRemainingMs, total.coerceAtLeast(model.pausedRestRemainingMs))
            }
            else -> RestClock(false, false, 0L, 0L)
        }
    }
}

/** Collapsed rest bar pinned above the keypad / bottom edge. Drag the handle up to expand. */
/** While the keypad is open the rest panel gives its height to the digits and stays a single line. */
@Composable
fun RestStrip(rest: RestClock, idleSeconds: Int, onExpand: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(KColors.Surface).tapClickable { onExpand() }.padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("휴식", color = KColors.Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(
            "${if (rest.resting || rest.pausedRest) rest.leftSeconds else idleSeconds}초",
            color = if (rest.resting) KColors.Sage else KColors.Soft,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
fun RestBar(
    rest: RestClock,
    idleSeconds: Int,
    paused: Boolean,
    onExpand: () -> Unit,
    onAdjust: (Int) -> Unit,
    onTogglePause: () -> Unit,
    onStop: () -> Unit,
    progress: () -> Float = { rest.fraction },
) {
    val active = rest.resting || rest.pausedRest
    Column(
        Modifier.fillMaxWidth().background(KColors.Surface)
            .pointerInput(Unit) {
                detectVerticalDragGestures { _, dragAmount -> if (dragAmount < -12f) onExpand() }
            },
    ) {
        // Thin progress line + grab handle.
        Box(Modifier.fillMaxWidth().height(3.dp).background(KColors.SurfaceRaised)) {
            if (active) Box(Modifier.fillMaxSize().drawBehind {
                drawRect(KColors.Sage, size = size.copy(width = size.width * progress()))
            })
        }
        Box(Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.width(34.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(KColors.Faint)
                .semantics { contentDescription = "휴식 펼치기" }.tapClickable { onExpand() })
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).tapClickable { onExpand() }) {
                Text("휴식 시간", color = KColors.Muted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                Row(verticalAlignment = Alignment.Bottom) {
                    FlipText((if (active) rest.leftSeconds else idleSeconds).toString(), 26.sp, KColors.White)
                    Text(" 초", color = KColors.White, fontSize = 18.sp, fontWeight = FontWeight.Medium)
                }
            }
            RoundButton(KIcon.Minus, KColors.SurfaceRaised) { onAdjust(-10) }
            Spacer(Modifier.width(10.dp))
            RoundButton(KIcon.Plus, KColors.SurfaceRaised) { onAdjust(10) }
            Spacer(Modifier.width(10.dp))
            RoundButton(if (paused) KIcon.Play else KIcon.Pause, Color.Transparent) { onTogglePause() }
            Spacer(Modifier.width(6.dp))
            RoundButton(KIcon.Stop, Color.Transparent) { onStop() }
        }
    }
}

/** The existing ten-second controls, kept separate from the user's rest settings. */
@Composable
fun SetClockBar(remainingMs: Long, paused: Boolean, onAdjust: (Int) -> Unit, stopwatch: Boolean = false) {
    Row(Modifier.fillMaxWidth().background(KColors.Surface).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val seconds = (remainingMs + if (stopwatch) 0 else 999) / 1000
        Text("세트 진행 중  %d:%02d".format(seconds / 60, seconds % 60), color = KColors.Sage,
            fontSize = 16.sp, modifier = Modifier.weight(1f))
        if (!stopwatch) {
            RoundButton(KIcon.Minus, KColors.SurfaceRaised, enabled = !paused) { onAdjust(-10) }
            Spacer(Modifier.width(10.dp))
            RoundButton(KIcon.Plus, KColors.SurfaceRaised, enabled = !paused) { onAdjust(10) }
        }
    }
}

/** Expanded rest panel: big gradient ring, controls and presets. */
@Composable
fun ExpandedRestPanel(
    rest: RestClock,
    idleSeconds: Int,
    paused: Boolean,
    onClose: () -> Unit,
    onAdjust: (Int) -> Unit,
    onPreset: (Int) -> Unit,
    onTogglePause: () -> Unit,
    onSkip: () -> Unit,
    progress: () -> Float = { rest.fraction },
) {
    val active = rest.resting || rest.pausedRest
    BoxWithConstraints(Modifier.fillMaxSize().background(KColors.Bg).pullDownToClose(onClose)) {
    if (isLandscapeWorkout(maxWidth, maxHeight)) {
        // Wide and short: the ring on the left, the controls beside it, nothing to scroll.
        val ringSize = minOf(300.dp, maxHeight - 48.dp)
        Row(
            Modifier.fillMaxSize().padding(horizontal = 36.dp),
            horizontalArrangement = Arrangement.spacedBy(36.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                RestRing({ if (active) progress() else 1f }, ringSize, 16.dp)
                FlipText((if (active) rest.leftSeconds else idleSeconds).toString(), 72.sp, KColors.White)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("휴식", color = KColors.White, fontSize = 18.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Box(Modifier.tapClickable { onClose() }.padding(8.dp)) { KIcon(KIcon.Close, KColors.Muted, size = 22.dp) }
                }
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    RoundButton(KIcon.Minus, KColors.SurfaceRaised, 52) { onAdjust(-10) }
                    RoundButton(KIcon.Plus, KColors.SurfaceRaised, 52) { onAdjust(10) }
                    RoundButton(if (paused) KIcon.Play else KIcon.Pause, KColors.SurfaceRaised, 52) { onTogglePause() }
                    if (rest.resting) RoundButton(KIcon.Skip, KColors.SurfaceRaised, 52) { onSkip() }
                }
                Spacer(Modifier.height(20.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(30, 60, 90, 120, 150, 180).forEach { seconds ->
                        Text(
                            String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60),
                            color = if (seconds == idleSeconds) KColors.Accent else KColors.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(KShape.Control)
                                .border(1.dp, if (seconds == idleSeconds) KColors.Accent else KColors.Faint, KShape.Control)
                                .tapClickable { onPreset(seconds) }
                                .padding(horizontal = 16.dp, vertical = 9.dp),
                        )
                    }
                }
            }
        }
    } else {
    BoxWithConstraints(Modifier.fillMaxSize().centeredContent()) {
        val ringSize = minOf(260.dp, maxWidth - 40.dp)
        val controlSpacing = minOf(18.dp, ((maxWidth - 40.dp - 208.dp) / 3f).coerceAtLeast(0.dp))
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).background(KColors.Bg)
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.pointerInput(onClose) {
                detectVerticalDragGestures { _, dragAmount -> if (dragAmount > 18f) onClose() }
            }.padding(top = 10.dp).width(34.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(KColors.Faint))
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("휴식", color = KColors.White, fontSize = 18.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                Box(Modifier.tapClickable { onClose() }.padding(8.dp)) { KIcon(KIcon.Close, KColors.Muted, size = 22.dp) }
            }
            Spacer(Modifier.height(28.dp))
            Box(contentAlignment = Alignment.Center) {
                RestRing({ if (active) progress() else 1f }, ringSize, 16.dp)
                Row(verticalAlignment = Alignment.Bottom) {
                    FlipText((if (active) rest.leftSeconds else idleSeconds).toString(), 72.sp, KColors.White)
                }
            }
            Spacer(Modifier.height(26.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(controlSpacing)) {
                RoundButton(KIcon.Minus, KColors.SurfaceRaised, 52) { onAdjust(-10) }
                RoundButton(KIcon.Plus, KColors.SurfaceRaised, 52) { onAdjust(10) }
                RoundButton(if (paused) KIcon.Play else KIcon.Pause, KColors.SurfaceRaised, 52) { onTogglePause() }
                if (rest.resting) RoundButton(KIcon.Skip, KColors.SurfaceRaised, 52) { onSkip() }
            }
            Spacer(Modifier.height(24.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(30, 60, 90, 120, 150, 180).forEach { seconds ->
                    Text(
                        String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60),
                        color = if (seconds == idleSeconds) KColors.Accent else KColors.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(KShape.Control)
                            .border(1.dp, if (seconds == idleSeconds) KColors.Accent else KColors.Faint, KShape.Control)
                            .tapClickable { onPreset(seconds) }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    )
                }
            }
        }
}
    }
    }
}

/**
 * A downward drag anywhere on the panel closes it, like the grab handle does. Scrolling content
 * scrolls first and only hands over the leftover pull once it is at the top; areas that do not
 * scroll (the landscape ring, empty space) close it directly. Taps never move, so buttons keep working.
 */
@Composable
private fun Modifier.pullDownToClose(onClose: () -> Unit): Modifier {
    val close = rememberUpdatedState(onClose)
    val density = LocalDensity.current
    val closeDistance = with(density) { 24.dp.toPx() }
    val closeVelocity = with(density) { 600.dp.toPx() }
    val tracker = remember {
        object : NestedScrollConnection {
            var pulled = 0f
            var closed = false

            fun pull(dy: Float) {
                pulled = if (dy > 0f) pulled + dy else 0f
                if (!closed && pulled > closeDistance) { closed = true; close.value() }
            }

            fun end(velocity: Float) {
                if (!closed && pulled > 0f && velocity > closeVelocity) close.value()
                pulled = 0f
                closed = false
            }

            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // Scrolling back up (content moving) cancels a pull that has not reached the distance yet.
                if (available.y < 0f) pulled = 0f
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f) {
                    pull(available.y)
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                end(available.y)
                return Velocity.Zero
            }
        }
    }
    return nestedScroll(tracker).draggable(
        orientation = Orientation.Vertical,
        state = rememberDraggableState { delta -> tracker.pull(delta) },
        onDragStopped = { velocity -> tracker.end(velocity) },
    )
}

/** Banner that drops in during the last seconds of rest: what's next, a 0.1s countdown and skip. */
@Composable
fun NextSetBanner(text: String, leftMs: Long, onSkip: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(12.dp)
            .clip(KShape.Control)
            .background(KColors.White)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(text, color = KColors.Bg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
            Text(
                String.format(Locale.US, "%.1f", leftMs / 1000.0),
                color = KColors.Bg,
                fontSize = 22.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        Text("건너뛰기", color = KColors.Bg, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.tapClickable { onSkip() }.padding(8.dp))
    }
}

@Composable
fun RoundButton(icon: KIcon, fill: Color, sizeDp: Int = 38, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.size(sizeDp.dp).clip(KShape.Control).background(fill).tapClickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        KIcon(icon, KColors.White, size = (sizeDp * 0.52).dp, contentDescription = when (icon) {
            KIcon.Minus -> "10초 줄이기"
            KIcon.Plus -> "10초 늘리기"
            KIcon.Play -> "다시 시작"
            KIcon.Pause -> "일시정지"
            KIcon.Stop -> "정지"
            KIcon.Skip -> "휴식 건너뛰기"
            else -> null
        })
    }
}
