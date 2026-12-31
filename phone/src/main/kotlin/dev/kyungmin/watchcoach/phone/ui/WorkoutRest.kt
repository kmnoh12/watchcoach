package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyungmin.watchcoach.phone.R
import java.util.Locale

/** Rest state derived from the model at a given clock time. */
data class RestClock(val resting: Boolean, val pausedRest: Boolean, val leftMs: Long, val totalMs: Long,
    /** Counting down to the first set instead of resting after one. */
    val preparing: Boolean = false) {
    val leftSeconds: Int get() = ((leftMs + 999L) / 1000L).toInt()
    val fraction: Float get() = if (totalMs <= 0L) 0f else (leftMs.toFloat() / totalMs).coerceIn(0f, 1f)

    companion object {
        fun of(model: WorkoutUiModel, now: Long): RestClock = when {
            model.restEndAtMs > 0L -> {
                val total = (model.restEndAtMs - model.restStartAtMs).coerceAtLeast(1L).coerceAtLeast(model.restTotalMs)
                RestClock(true, false, (model.restEndAtMs - now).coerceAtLeast(0L), total, model.preparing)
            }
            model.pausedRestRemainingMs > 0L -> {
                val total = (dev.kyungmin.watchcoach.core.StartCountdown.SECONDS.takeIf { model.preparing } ?: model.supersetRestSeconds ?: model.exercises.getOrNull(model.exerciseIndex)?.restSeconds ?: 0) * 1000L
                RestClock(false, true, model.pausedRestRemainingMs, maxOf(total, model.restTotalMs, model.pausedRestRemainingMs), model.preparing)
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
        Text(stringResource(if (rest.preparing) R.string.rest_start_prep else R.string.notif_break_rest), color = KColors.Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(
            stringResource(R.string.unit_sec_format, if (rest.resting || rest.pausedRest) rest.leftSeconds else idleSeconds),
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
    onSkip: () -> Unit,
    oneRow: Boolean = false,
    progress: () -> Float = { rest.fraction },
    /** "Next set 3 · 55kg × 10", under the running time. */
    next: String? = null,
) {
    val active = rest.resting || rest.pausedRest
    BoxWithConstraints {
    val barWidth = maxWidth
    val compact = barWidth < 330.dp || LocalDensity.current.fontScale > 1.15f
    // Large text on a narrow window: the ten-second buttons go under the time instead of squeezing it.
    val stacked = !oneRow && barWidth / LocalDensity.current.fontScale < 230.dp
    Column(
        Modifier.fillMaxWidth()
            .clip(KShape.Sheet).background(KColors.Surface)
            .animateContentSize(Motion.panel())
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
        val expandCd = stringResource(R.string.cd_expand_rest)
        Box(
            Modifier.fillMaxWidth()
                .semantics { contentDescription = expandCd }
                .tapClickable { onExpand() }
                .padding(top = 6.dp, bottom = 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.width(34.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(KColors.Faint))
        }
        if (active) {
            RunningRestControls(rest, next, oneRow, compact || barWidth < 380.dp, stacked, onExpand, onAdjust, onTogglePause, onSkip)
        } else {
            IdleRestControls(idleSeconds, paused, compact, stacked, onExpand, onAdjust, onTogglePause)
        }
    }
    }
}

/**
 * The bar outside a rest: only adjusts the next rest duration or pauses/resumes. Ending the workout stays in the
 * top-right menu so the rest bar never confuses rest actions with stopping the session.
 */
@Composable
private fun IdleRestControls(
    idleSeconds: Int,
    paused: Boolean,
    compact: Boolean,
    stacked: Boolean,
    onExpand: () -> Unit,
    onAdjust: (Int) -> Unit,
    onTogglePause: () -> Unit,
) {
    val pauseLabel = stringResource(if (paused) R.string.action_continue else R.string.notif_action_pause)
    val pauseIcon = if (paused) KIcon.Play else KIcon.Pause
    val time: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier.heightIn(min = 48.dp).tapClickable { onExpand() }, verticalArrangement = Arrangement.Center) {
            Text(stringResource(R.string.rest_after_set), color = KColors.Soft, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            Row(verticalAlignment = Alignment.Bottom) {
                FlipText(idleSeconds.toString(), 26.sp, KColors.White)
                Text(stringResource(R.string.unit_sec_spaced), color = KColors.White, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (stacked) time(Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (compact && !stacked) 8.dp else 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!stacked) time(Modifier.weight(1f))
            val adjust = if (stacked) Modifier.weight(1f) else Modifier
            if (compact && !stacked) {
                RoundButton(KIcon.Minus, KColors.SurfaceRaised, sizeDp = 44) { onAdjust(-10) }
                RoundButton(KIcon.Plus, KColors.SurfaceRaised, sizeDp = 44) { onAdjust(10) }
                RestAction(null, pauseLabel, pauseIcon, false, Modifier.width(44.dp), onTogglePause)
            } else {
                RestControl(stringResource(R.string.rest_minus_10s), stringResource(R.string.cd_rest_minus_10s), adjust, fill = KColors.SurfaceRaised) { onAdjust(-10) }
                RestControl(stringResource(R.string.rest_plus_10s), stringResource(R.string.cd_rest_plus_10s), adjust, fill = KColors.SurfaceRaised) { onAdjust(10) }
                RestAction(null, pauseLabel, pauseIcon, false, Modifier.width(48.dp), onTogglePause)
            }
        }
    }
}

/**
 * The bar while a rest (or the countdown before the first set) runs or is paused: every button says what it does, and
 * skipping stays skipping when the rest is paused instead of turning into "end the workout".
 */
@Composable
private fun RunningRestControls(rest: RestClock, next: String?, oneRow: Boolean, compact: Boolean, stacked: Boolean, onExpand: () -> Unit,
                                onAdjust: (Int) -> Unit, onTogglePause: () -> Unit, onSkip: () -> Unit) {
    val name = stringResource(when {
        rest.pausedRest -> if (rest.preparing) R.string.rest_prep_paused else R.string.rest_paused
        rest.preparing -> R.string.rest_start_prep
        else -> R.string.rest_in_progress
    })
    val pauseLabel = stringResource(if (rest.pausedRest) R.string.action_continue else R.string.notif_action_pause)
    val pauseIcon = if (rest.pausedRest) KIcon.Play else KIcon.Pause
    val skipLabel = stringResource(if (rest.preparing) R.string.rest_skip_prep else R.string.rest_skip)
    val time: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier.heightIn(min = 48.dp).tapClickable { onExpand() }, verticalArrangement = Arrangement.Center) {
            Text(name, color = if (rest.pausedRest) KColors.Soft else KColors.Accent, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            Row(verticalAlignment = Alignment.Bottom) {
                FlipText(rest.leftSeconds.toString(), 26.sp, KColors.White)
                Text(stringResource(R.string.unit_sec_spaced), color = KColors.White, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            }
            if (next != null) Text(next, color = KColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                maxLines = if (oneRow) 1 else 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
    val tightOneRow = oneRow && compact
    Column(Modifier.fillMaxWidth().padding(horizontal = if (tightOneRow) 12.dp else 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (stacked) time(Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (tightOneRow) 6.dp else 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!stacked) time(Modifier.weight(1f))
            val adjust = if (stacked) Modifier.weight(1f) else Modifier
            if (tightOneRow) {
                RoundButton(KIcon.Minus, KColors.SurfaceRaised, sizeDp = 40) { onAdjust(-10) }
                RoundButton(KIcon.Plus, KColors.SurfaceRaised, sizeDp = 40) { onAdjust(10) }
            } else {
                RestControl(stringResource(R.string.rest_minus_10s), stringResource(R.string.cd_rest_minus_10s), adjust, fill = KColors.SurfaceRaised) { onAdjust(-10) }
                RestControl(stringResource(R.string.rest_plus_10s), stringResource(R.string.cd_rest_plus_10s), adjust, fill = KColors.SurfaceRaised) { onAdjust(10) }
            }
            if (oneRow) {
                val actionWidth = if (tightOneRow) 44.dp else 48.dp
                RestAction(null, pauseLabel, pauseIcon, false, Modifier.width(actionWidth), onTogglePause)
                RestAction(null, skipLabel, KIcon.Skip, true, Modifier.width(actionWidth), onSkip)
            }
        }
        if (!oneRow) Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RestAction(pauseLabel, pauseLabel, pauseIcon, false, Modifier.weight(1f).fillMaxHeight(), onTogglePause)
            RestAction(skipLabel, skipLabel, KIcon.Skip, true, Modifier.weight(1.3f).fillMaxHeight(), onSkip)
        }
    }
}

/** Icon and label; [accent] is the lead action (outlined on dark, mint on light). Without a [label] only the icon shows, still spoken as [description]. */
@Composable
internal fun RestAction(label: String?, description: String, icon: KIcon, accent: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val ink = if (accent) KColors.OnChosen else KColors.White
    Row(modifier.heightIn(min = 48.dp).clip(KShape.Control).background(if (accent) KColors.Chosen else KColors.Selected)
        .then(if (accent && KTheme.palette.isDark) Modifier.border(1.dp, KColors.Accent, KShape.Control) else Modifier)
        .semantics { contentDescription = description }.tapClickable(onClick).padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        KIcon(icon, ink, size = 18.dp)
        if (label != null) {
            Spacer(Modifier.width(6.dp))
            FitText(label, ink, 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, maxLines = 2)
        }
    }
}

/** The existing ten-second controls, kept separate from the user's rest settings. */
@Composable
fun SetClockBar(remainingMs: Long, paused: Boolean, onAdjust: (Int) -> Unit, stopwatch: Boolean = false) {
    Row(Modifier.fillMaxWidth().background(KColors.Surface).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val seconds = (remainingMs + if (stopwatch) 0 else 999) / 1000
        Text(stringResource(R.string.set_clock_in_progress, "%d:%02d".format(Locale.US, seconds / 60, seconds % 60)), color = KColors.Sage,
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
    nextSetText: String? = null,
    completedSet: String? = null,
    topClearance: Dp? = null,
    /** Dim what shows above the sheet. Off in a side or tabletop pane where the 3D sits in another pane. */
    scrim: Boolean = true,
) {
    val active = rest.resting || rest.pausedRest
    val isPaused = paused || rest.pausedRest
    val title = stringResource(when {
        rest.pausedRest -> if (rest.preparing) R.string.rest_prep_paused else R.string.rest_paused
        rest.preparing -> R.string.rest_start_prep
        active -> R.string.rest_in_progress
        else -> R.string.rest_after_set
    })
    val pauseLabel = stringResource(if (isPaused) R.string.action_continue else R.string.notif_action_pause)
    val skipLabel = stringResource(if (rest.preparing) R.string.rest_skip_prep else R.string.rest_skip)
    BoxWithConstraints(Modifier.fillMaxSize().pullDownToClose(onClose)) {
    if (isLandscapeWorkout(maxWidth, maxHeight)) {
        // Wide and short: the ring on the left, the controls beside it, nothing to scroll.
        val ringSize = minOf(300.dp, (maxHeight - 48.dp).coerceAtLeast(100.dp))
        val ringFont = when {
            ringSize < 150.dp -> 36.sp
            ringSize < 210.dp -> 52.sp
            else -> 72.sp
        }
        val sidePad = if (maxWidth < 680.dp) 18.dp else 36.dp
        Row(
            Modifier.fillMaxSize().background(KColors.Surface).padding(horizontal = sidePad),
            horizontalArrangement = Arrangement.spacedBy(sidePad),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                RestRing({ if (active) progress() else 1f }, ringSize, 16.dp)
                FlipText((if (active) rest.leftSeconds else idleSeconds).toString(), ringFont, KColors.White)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, color = KColors.White, fontSize = 18.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Box(Modifier.size(48.dp).tapClickable { onClose() }, contentAlignment = Alignment.Center) {
                        KIcon(KIcon.Close, KColors.Muted, size = 22.dp, contentDescription = stringResource(R.string.cd_collapse_rest))
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    RoundButton(KIcon.Minus, KColors.SurfaceRaised, 52) { onAdjust(-10) }
                    RoundButton(KIcon.Plus, KColors.SurfaceRaised, 52) { onAdjust(10) }
                    RoundButton(if (isPaused) KIcon.Play else KIcon.Pause, KColors.SurfaceRaised, 52, contentDescription = pauseLabel) { onTogglePause() }
                    if (active) RoundButton(KIcon.Skip, KColors.SurfaceRaised, 52, contentDescription = skipLabel) { onSkip() }
                }
                Spacer(Modifier.height(20.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(30, 60, 90, 120, 150, 180).forEach { seconds ->
                        Text(
                            String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60),
                            color = if (seconds == idleSeconds) KColors.OnChosen else KColors.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(KShape.Control)
                                .then(if (seconds == idleSeconds && !KTheme.palette.isDark) Modifier.background(KColors.Chosen)
                                    else Modifier.border(1.dp, if (seconds == idleSeconds) KColors.Accent else KColors.Faint, KShape.Control))
                                .tapClickable { onPreset(seconds) }
                                // Narrower on a phone lying on its side, or the last preset ends up outside the window.
                                .padding(horizontal = if (this@BoxWithConstraints.maxWidth < 900.dp) 8.dp else 16.dp, vertical = 9.dp),
                        )
                    }
                }
            }
        }
    } else {
        val fontScale = LocalDensity.current.fontScale
        // On a low phone (including 640dp compact phones) the sheet covers more of the viewer so pause and skip stay visible.
        val sheetRoom = if (maxHeight <= 660.dp) 440.dp else 200.dp
        val topGap = (topClearance ?: (maxHeight * 0.4f)).coerceIn(0.dp, (maxHeight - sheetRoom).coerceAtLeast(0.dp))
        val sideAllowance = (190f * fontScale.coerceIn(1f, 1.45f)).dp
        val ringSize = minOf(194.dp, (maxWidth - sideAllowance).coerceAtLeast(100.dp))
        val baseTimerSp = when {
            ringSize >= 186.dp -> 40f
            ringSize >= 150.dp -> 34f
            ringSize >= 125.dp -> 26f
            else -> 22f
        }
        val timerFontSize = if (fontScale > 1.2f) (baseTimerSp * 1.2f / fontScale).sp else baseTimerSp.sp
        val presetFontSize = when {
            maxWidth < 310.dp -> 12.sp
            maxWidth < 350.dp -> 13.sp
            else -> 14.sp
        }
        val scrollPresets = fontScale > 1.15f || maxWidth < 330.dp
        Column(Modifier.fillMaxSize()) {
            // Keep the 3D viewer visible above the rest area and close on tap.
            Box(
                Modifier.fillMaxWidth().height(topGap)
                    .background(if (scrim) KColors.Scrim.copy(alpha = 0.3f) else Color.Transparent)
                    .tapClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClickLabel = stringResource(R.string.cd_collapse_rest),
                        onClick = onClose,
                    ),
            )
            // Opaque rest area below the 3D viewer so set headings and table headers behind never show through.
            Box(
                Modifier.fillMaxWidth().weight(1f)
                    .background(KColors.Bg)
                    .pointerInput(Unit) { awaitPointerEventScope { while (true) { awaitPointerEvent() } } },
            ) {
                BoxWithConstraints(
                    Modifier.fillMaxSize().padding(top = 8.dp)
                        .clip(KShape.Sheet).background(KColors.Surface),
                ) {
                    val sheetInnerMinHeight = (maxHeight - 20.dp).coerceAtLeast(0.dp)
                    Column(
                        Modifier.fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Column(
                            Modifier.fillMaxWidth().heightIn(min = sheetInnerMinHeight),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.width(38.dp).height(4.dp).clip(KShape.Control).background(KColors.Faint))
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        title,
                                        color = KColors.White,
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Box(Modifier.size(48.dp).tapClickable(onClose), contentAlignment = Alignment.Center) {
                                        KIcon(KIcon.Down, KColors.White, size = 22.dp, contentDescription = stringResource(R.string.cd_collapse_rest))
                                    }
                                }
                                if (active && completedSet != null) {
                                    Text(
                                        completedSet,
                                        color = KColors.White,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 14.sp,
                                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
                                            .clip(KShape.Control).background(KColors.SurfaceRaised).padding(12.dp),
                                    )
                                }
                            }
                            val secondsLeft = if (active) rest.leftSeconds else idleSeconds
                            val total = if (active) stringResource(R.string.rest_total_sec, ((rest.totalMs + 999) / 1000).toInt()) else null
                            val totalBelowRing = ringSize < 140.dp
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            ) {
                                RestControl(stringResource(R.string.rest_minus_10s), stringResource(R.string.cd_rest_minus_10s), Modifier.weight(1f)) { onAdjust(-10) }
                                Box(contentAlignment = Alignment.Center) {
                                    RestRing({ if (active) progress() else 1f }, ringSize, 10.dp)
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        FlipText(
                                            String.format(Locale.US, "%02d:%02d", secondsLeft / 60, secondsLeft % 60),
                                            timerFontSize,
                                            KColors.White,
                                        )
                                        if (total != null && !totalBelowRing) {
                                            FitText(total, KColors.Soft, 12.sp, Modifier.widthIn(max = ringSize - 20.dp))
                                        }
                                    }
                                }
                                RestControl(stringResource(R.string.rest_plus_10s), stringResource(R.string.cd_rest_plus_10s), Modifier.weight(1f)) { onAdjust(10) }
                            }
                            if (total != null && totalBelowRing) {
                                Text(total, color = KColors.Soft, fontSize = 12.sp, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                            }
                            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                                if (active && nextSetText != null) {
                                    Text(
                                        nextSetText,
                                        color = KColors.White,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp).clip(KShape.Control)
                                            .background(KColors.SurfaceRaised).padding(12.dp),
                                    )
                                }
                                val presets = listOf(30, 60, 90, 120, 150, 180)
                                Row(
                                    Modifier.fillMaxWidth()
                                        .then(if (scrollPresets) Modifier.horizontalScroll(rememberScrollState()) else Modifier)
                                        .padding(vertical = 14.dp),
                                    horizontalArrangement = Arrangement.spacedBy(if (scrollPresets) 6.dp else 5.dp),
                                ) {
                                    presets.forEach { seconds ->
                                        val selected = seconds == idleSeconds
                                        Box(
                                            Modifier
                                                .then(if (scrollPresets) Modifier.widthIn(min = 56.dp) else Modifier.weight(1f))
                                                .heightIn(min = 48.dp)
                                                .clip(KShape.Control)
                                                .background(if (selected) KColors.Chosen else KColors.SurfaceRaised)
                                                .border(1.dp, if (selected && KTheme.palette.isDark) KColors.Accent else Color.Transparent, KShape.Control)
                                                .tapClickable { onPreset(seconds) }
                                                .padding(horizontal = if (scrollPresets) 10.dp else 2.dp, vertical = 6.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60),
                                                fontSize = presetFontSize,
                                                color = if (selected) KColors.OnChosen else KColors.White,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                }
                                Row(
                                    Modifier.fillMaxWidth().padding(bottom = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    RestControl(pauseLabel, pauseLabel, Modifier.weight(1f), onClick = onTogglePause)
                                    if (active) {
                                        RestControl(skipLabel, skipLabel, Modifier.weight(1.3f), true, onClick = onSkip)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun RestControl(label: String, description: String, modifier: Modifier = Modifier,
                        primary: Boolean = false, fill: Color = KColors.Selected, onClick: () -> Unit) {
    Box(modifier.heightIn(min = 48.dp).clip(KShape.Control)
        .background(if (primary) KColors.AccentFill else fill)
        .semantics { contentDescription = description }.tapClickable(onClick).padding(horizontal = 11.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center) {
        FitText(label, if (primary) KColors.OnAccent else KColors.White, 15.sp,
            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, maxLines = 2)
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
        Text(stringResource(R.string.action_skip), color = KColors.Bg, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.tapClickable { onSkip() }.padding(8.dp))
    }
}

@Composable
fun RoundButton(
    icon: KIcon,
    fill: Color,
    sizeDp: Int = 38,
    enabled: Boolean = true,
    contentDescription: String? = null,
    onClick: () -> Unit,
) {
    Box(
        Modifier.size(sizeDp.dp).kButton(fill).tapClickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val descRes = when (icon) {
            KIcon.Minus -> R.string.cd_rest_minus_10s
            KIcon.Plus -> R.string.cd_rest_plus_10s
            KIcon.Play -> R.string.cd_resume_action
            KIcon.Pause -> R.string.notif_action_pause
            KIcon.Stop -> R.string.cd_stop_action
            KIcon.Skip -> R.string.rest_skip
            else -> null
        }
        KIcon(icon, KColors.White, size = (sizeDp * 0.52).dp, contentDescription = contentDescription ?: descRes?.let { stringResource(it) })
    }
}
