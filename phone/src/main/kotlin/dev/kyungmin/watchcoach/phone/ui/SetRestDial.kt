package dev.kyungmin.watchcoach.phone.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.kyungmin.watchcoach.phone.R
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

const val MAX_SET_REST_SECONDS = 1800

private const val REST_SETTLE_MS = 220
private const val REST_GLIDE_DECAY_MS = 260f
private const val REST_MAX_FLICK_DP_PER_MS = 1.5f
private const val REST_MIN_GLIDE_DP_PER_MS = 0.05f
private const val REST_MOVE_SLOP_DP = 6f
private const val REST_MAX_DIGITS = 4
private val RestEaseOutCubic = CubicBezierEasing(0.33f, 1f, 0.68f, 1f)

/** Configuration for the per-set rest dial shown inside [SetSheet]. */
class SetRestConfig(
    val initialOverrideSeconds: Int?,
    val defaultSeconds: Int,
    val onCommit: (Int?) -> Boolean,
    val maxSeconds: Int = MAX_SET_REST_SECONDS,
    val key: Any = Unit,
)

internal class SetRestController(
    initialOverrideSeconds: Int?,
    val defaultSeconds: Int,
    val maxSeconds: Int,
    var commit: (Int?) -> Boolean,
) {
    var committedOverride by mutableStateOf(initialOverrideSeconds)
        private set

    val effectiveCommitted: Int
        get() = (committedOverride ?: defaultSeconds).coerceIn(0, maxSeconds)

    var previewSeconds by mutableIntStateOf(effectiveCommitted)
        internal set

    var hasUncommittedDial by mutableStateOf(false)
        internal set

    var keypadOpen by mutableStateOf(false)
        internal set

    var inputValue by mutableStateOf(TextFieldValue())
        internal set

    var resetRevision by mutableIntStateOf(0)
        private set

    private var discarded = false

    val isCustom: Boolean
        get() = committedOverride != null

    fun previewFromDial(seconds: Int) {
        if (discarded) return
        previewSeconds = seconds.coerceIn(0, maxSeconds)
        hasUncommittedDial = true
    }

    fun commitSeconds(seconds: Int): Boolean {
        if (discarded) return false
        val clamped = seconds.coerceIn(0, maxSeconds)
        hasUncommittedDial = false
        previewSeconds = clamped
        val base = defaultSeconds.coerceIn(0, maxSeconds)
        // Leaving an untouched default on the exact default value keeps exercise inheritance (null).
        if (committedOverride == null && clamped == base) return true
        if (committedOverride == clamped) return true
        return if (commit(clamped)) {
            committedOverride = clamped
            true
        } else {
            previewSeconds = effectiveCommitted
            false
        }
    }

    fun restoreDefault(): Boolean {
        if (discarded) return false
        hasUncommittedDial = false
        keypadOpen = false
        resetRevision++
        val base = defaultSeconds.coerceIn(0, maxSeconds)
        previewSeconds = base
        if (committedOverride == null) return true
        return if (commit(null)) {
            committedOverride = null
            true
        } else {
            previewSeconds = effectiveCommitted
            false
        }
    }

    fun openKeypad() {
        if (discarded) return
        val seed = previewSeconds.coerceIn(0, maxSeconds)
        inputValue = SetValueEdit.selectAll(seed.toString())
        keypadOpen = true
    }

    fun cancelKeypad() {
        keypadOpen = false
        if (hasUncommittedDial) {
            resetRevision++
            commitSeconds(previewSeconds)
        } else {
            previewSeconds = effectiveCommitted
        }
    }

    fun applyKeypad(): Boolean {
        val parsed = inputValue.text.toIntOrNull() ?: run {
            cancelKeypad()
            return false
        }
        keypadOpen = false
        return commitSeconds(parsed)
    }

    fun flushPending() {
        if (discarded) return
        if (keypadOpen) {
            val parsed = inputValue.text.toIntOrNull()
            keypadOpen = false
            if (parsed != null && parsed.coerceIn(0, maxSeconds) != effectiveCommitted) {
                commitSeconds(parsed)
            } else if (hasUncommittedDial) {
                commitSeconds(previewSeconds)
            } else {
                previewSeconds = effectiveCommitted
            }
            return
        }
        if (hasUncommittedDial) {
            resetRevision++
            commitSeconds(previewSeconds)
        }
    }

    fun discardPending() {
        discarded = true
        hasUncommittedDial = false
        keypadOpen = false
        resetRevision++
    }
}

internal fun formatRestClock(seconds: Int): String {
    val clean = seconds.coerceAtLeast(0)
    return String.format(Locale.US, "%d:%02d", clean / 60, clean % 60)
}

private fun formatRestReadout(context: android.content.Context, seconds: Int): String {
    val clean = seconds.coerceAtLeast(0)
    val mins = clean / 60
    val secs = clean % 60
    return if (mins > 0) context.getString(R.string.rest_readout_min_sec, mins, secs) else context.getString(R.string.unit_sec_format, secs)
}

@Composable
internal fun SetRestDialSection(controller: SetRestController) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp)
            .padding(top = 6.dp, bottom = 24.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.rest_after_set),
                fontSize = 14.sp,
                color = KColors.White,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                stringResource(R.string.rest_dial_reset),
                fontSize = 13.sp,
                color = if (controller.isCustom || controller.hasUncommittedDial) KColors.Accent else if (KTheme.palette.isDark) KColors.Accent.copy(alpha = 0.72f) else KColors.Accent,
                maxLines = 1,
                modifier = Modifier
                    .testTag("setRestReset")
                    .tapClickable { controller.restoreDefault() }
                    .padding(start = 10.dp, top = 4.dp, bottom = 4.dp),
            )
        }
        if (controller.keypadOpen) {
            SetRestNumericKeypad(controller)
        } else {
            SetRestBigReadout(controller.previewSeconds) { controller.openKeypad() }
            SetRestHorizontalDial(controller)
        }
    }
}

@Composable
private fun SetRestBigReadout(seconds: Int, onClick: () -> Unit) {
    val context = LocalContext.current
    val clean = seconds.coerceAtLeast(0)
    val mins = clean / 60
    val secs = clean % 60
    val parts = if (mins > 0) {
        listOf(mins.toString() to stringResource(R.string.unit_min_short), String.format(Locale.US, "%02d", secs) to stringResource(R.string.unit_sec_short))
    } else {
        listOf(secs.toString() to stringResource(R.string.unit_sec_short))
    }
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        val numberSize = if (maxWidth < 260.dp) 28.sp else 34.sp
        val unitSize = if (maxWidth < 260.dp) 15.sp else 18.sp
        Row(
            Modifier
                .clip(KShape.Control)
                .testTag("setRestValue")
                .semantics(mergeDescendants = true) {
                    contentDescription = context.getString(R.string.cd_rest_readout_input, formatRestReadout(context, clean))
                }
                .tapClickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            parts.forEachIndexed { index, (number, unit) ->
                Text(number, fontSize = numberSize, fontWeight = FontWeight.Bold, color = KColors.Accent, maxLines = 1)
                Text(
                    unit,
                    fontSize = unitSize,
                    color = KColors.Soft,
                    maxLines = 1,
                    modifier = Modifier.padding(
                        start = 3.dp,
                        end = if (index < parts.lastIndex) 7.dp else 0.dp,
                        top = 7.dp,
                    ),
                )
            }
        }
    }
}

@Composable
private fun SetRestHorizontalDial(controller: SetRestController) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 48)
    val maxSeconds = controller.maxSeconds
    val maxPos = maxSeconds.toFloat()
    val target = controller.previewSeconds.toFloat()
    var position by remember(controller) { mutableFloatStateOf(target) }
    var turning by remember(controller) { mutableStateOf(false) }
    var glide by remember(controller) { mutableStateOf<Job?>(null) }

    val labelStyle = TextStyle(color = KColors.Soft, fontSize = 12.sp, fontWeight = FontWeight.Normal)
    val currentStyle = TextStyle(color = KColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    val sampleLabel = remember(density.fontScale) { measurer.measure("00:00", currentStyle) }
    val dialHeight = with(density) { maxOf(67.dp, 42.dp + sampleLabel.size.height.toDp() + 9.dp) }

    LaunchedEffect(controller.resetRevision) {
        glide?.cancel()
        glide = null
        turning = false
    }

    LaunchedEffect(target, turning) {
        if (!turning && position != target) {
            animate(position, target, animationSpec = tween(REST_SETTLE_MS, easing = RestEaseOutCubic)) { now, _ ->
                position = now
            }
        }
    }

    fun publishPreview(sec: Int) {
        val clamped = sec.coerceIn(0, maxSeconds)
        if (clamped == controller.previewSeconds) return
        view.keyTick()
        controller.previewFromDial(clamped)
    }

    Box(
        Modifier
            .fillMaxWidth()
            .height(dialHeight)
            .clip(KShape.Panel)
            .background(KColors.SurfaceRaised)
            .testTag("setRestDial")
            .semantics { contentDescription = context.getString(R.string.cd_rest_dial, formatRestReadout(context, controller.previewSeconds)) },
    ) {
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(controller, maxSeconds) {
                    val slop = REST_MOVE_SLOP_DP.dp.toPx()
                    val tickBottomPx = 37.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val stepPx = (size.width / 72f).coerceAtLeast(4.dp.toPx())
                        val wasTurning = glide?.isActive == true
                        glide?.cancel()
                        glide = null
                        val velocity = VelocityTracker()
                        velocity.addPosition(down.uptimeMillis, down.position)
                        val startPosition = position
                        var horizontal = false
                        var verticalAbort = false
                        var lastAt = down.uptimeMillis
                        var up = down
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            up = change
                            if (!change.pressed) break
                            val dx = change.position.x - down.position.x
                            val dy = change.position.y - down.position.y
                            if (!horizontal) {
                                if (abs(dy) > slop && abs(dy) > abs(dx)) {
                                    verticalAbort = true
                                    break
                                }
                                if (abs(dx) > slop) {
                                    horizontal = true
                                    turning = true
                                }
                            }
                            if (horizontal) {
                                velocity.addPosition(change.uptimeMillis, change.position)
                                lastAt = change.uptimeMillis
                                change.consume()
                                val nextPos = (startPosition - dx / stepPx).coerceIn(0f, maxPos)
                                position = nextPos
                                publishPreview(nextPos.roundToInt())
                            }
                        }
                        if (verticalAbort) {
                            if (wasTurning) {
                                val stopped = position.roundToInt().coerceIn(0, maxSeconds)
                                turning = false
                                controller.commitSeconds(stopped)
                            }
                            return@awaitEachGesture
                        }
                        if (!horizontal && !wasTurning) {
                            val under = (startPosition + (up.position.x - size.width / 2f) / stepPx).coerceIn(0f, maxPos)
                            val onLabels = up.position.y >= tickBottomPx
                            val targetSec = if (onLabels) {
                                ((under / 15f).roundToInt() * 15).coerceIn(0, maxSeconds)
                            } else {
                                under.roundToInt().coerceIn(0, maxSeconds)
                            }
                            if (targetSec != controller.previewSeconds) view.keyTick()
                            turning = false
                            controller.commitSeconds(targetSec)
                        } else if (!horizontal && wasTurning) {
                            val stopped = position.roundToInt().coerceIn(0, maxSeconds)
                            turning = false
                            controller.commitSeconds(stopped)
                        } else {
                            val fastest = REST_MAX_FLICK_DP_PER_MS.dp.toPx()
                            val flick = if (up.uptimeMillis - lastAt > 80) 0f
                            else (velocity.calculateVelocity().x / 1000f).coerceIn(-fastest, fastest)
                            glide = scope.launch {
                                var speed = -flick / stepPx
                                val slowest = REST_MIN_GLIDE_DP_PER_MS.dp.toPx() / stepPx
                                var before = withFrameMillis { it }
                                while (abs(speed) >= slowest) {
                                    val now = withFrameMillis { it }
                                    val elapsed = (now - before).toFloat()
                                    before = now
                                    val nextPos = (position + speed * elapsed).coerceIn(0f, maxPos)
                                    position = nextPos
                                    speed = if (nextPos <= 0f || nextPos >= maxPos) 0f else speed * exp(-elapsed / REST_GLIDE_DECAY_MS)
                                    publishPreview(nextPos.roundToInt())
                                }
                                val finalSec = position.roundToInt().coerceIn(0, maxSeconds)
                                if (finalSec != controller.previewSeconds) publishPreview(finalSec)
                                turning = false
                                controller.commitSeconds(finalSec)
                            }
                        }
                    }
                },
        ) {
            val stepPx = (size.width / 72f).coerceAtLeast(4.dp.toPx())
            val mid = size.width / 2f
            val tickBottom = 37.dp.toPx()
            val strokeNormal = 1.dp.toPx()
            val strokeNeedle = 3.dp.toPx()
            val hMajor = 24.dp.toPx()
            val hMedium = 17.dp.toPx()
            val hMinor = 9.dp.toPx()
            val hNeedle = 29.dp.toPx()

            val snapped = position.roundToInt().coerceIn(0, maxSeconds)
            val currentMeasured = measurer.measure(formatRestClock(snapped), currentStyle)
            val labelBaseline = maxOf(56.dp.toPx(), tickBottom + currentMeasured.firstBaseline + 4.dp.toPx())

            val minLabelSpacing = sampleLabel.size.width + 8.dp.toPx()
            val labelStride = when {
                15 * stepPx >= minLabelSpacing -> 15
                30 * stepPx >= minLabelSpacing -> 30
                else -> 60
            }

            val visibleHalfSpan = ceil(mid / stepPx).toInt() + 2
            val startSec = (floor(position).toInt() - visibleHalfSpan).coerceAtLeast(0)
            val endSec = (ceil(position).toInt() + visibleHalfSpan).coerceAtMost(maxSeconds)

            for (sec in startSec..endSec) {
                val x = mid + (sec - position) * stepPx
                val h = when {
                    sec % 15 == 0 -> hMajor
                    sec % 5 == 0 -> hMedium
                    else -> hMinor
                }
                val ink = when {
                    sec % 15 == 0 -> KColors.Bone
                    sec % 5 == 0 -> KColors.Soft
                    else -> KColors.Faint
                }
                drawLine(
                    color = ink,
                    start = Offset(x, tickBottom),
                    end = Offset(x, tickBottom - h),
                    strokeWidth = strokeNormal,
                    cap = StrokeCap.Round,
                )
                if (sec % labelStride == 0) {
                    val measured = measurer.measure(formatRestClock(sec), labelStyle)
                    val clear = (measured.size.width + currentMeasured.size.width) / 2f + 4.dp.toPx()
                    if (abs(x - mid) > clear) {
                        drawText(
                            textLayoutResult = measured,
                            topLeft = Offset(x - measured.size.width / 2f, labelBaseline - measured.firstBaseline),
                        )
                    }
                }
            }

            drawLine(
                color = KColors.Accent,
                start = Offset(mid, tickBottom),
                end = Offset(mid, tickBottom - hNeedle),
                strokeWidth = strokeNeedle,
                cap = StrokeCap.Round,
            )
            drawText(
                textLayoutResult = currentMeasured,
                topLeft = Offset(mid - currentMeasured.size.width / 2f, labelBaseline - currentMeasured.firstBaseline),
            )
        }
    }
}

@Composable
private fun SetRestNumericKeypad(controller: SetRestController) {
    val context = LocalContext.current
    BackHandler(enabled = true) { controller.cancelKeypad() }
    val parsed = controller.inputValue.text.toIntOrNull()
    val hint = when {
        parsed == null -> stringResource(R.string.rest_keypad_hint_range, controller.maxSeconds)
        parsed > controller.maxSeconds -> stringResource(R.string.rest_keypad_hint_max, controller.maxSeconds, formatRestReadout(context, controller.maxSeconds))
        parsed >= 60 -> formatRestReadout(context, parsed)
        else -> stringResource(R.string.unit_sec_format, parsed)
    }

    fun onDigit(c: Char) {
        val next = SetValueEdit.type(controller.inputValue, c)
        if (next.text.length <= REST_MAX_DIGITS) controller.inputValue = next
    }

    fun onBackspace() {
        controller.inputValue = SetValueEdit.backspace(controller.inputValue)
    }

    Column(
        Modifier
            .fillMaxWidth()
            .testTag("setRestKeypad"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            Modifier.padding(top = 6.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val fieldWidth = (124f * LocalDensity.current.fontScale.coerceIn(1f, 1.45f)).dp
            SetValueField(
                value = controller.inputValue,
                onValueChange = { incoming ->
                    val accepted = SetValueEdit.accept(controller.inputValue, incoming, decimals = false)
                    if (accepted.text.length <= REST_MAX_DIGITS) controller.inputValue = accepted
                },
                look = SetValueLook.Hero,
                autoFocus = true,
                fontSize = 34.sp,
                modifier = Modifier
                    .width(fieldWidth)
                    .testTag("setRestSecondsField"),
            )
            Text(stringResource(R.string.unit_sec_short), fontSize = 18.sp, color = KColors.Soft, modifier = Modifier.padding(start = 2.dp, top = 7.dp))
        }
        Text(hint, fontSize = 12.sp, color = KColors.Muted, modifier = Modifier.padding(bottom = 10.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .clip(KShape.Panel)
                .background(KColors.SurfaceRaised)
                .padding(vertical = 4.dp, horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            RestPadRow {
                RestDigitKey("1") { onDigit('1') }
                RestDigitKey("2") { onDigit('2') }
                RestDigitKey("3") { onDigit('3') }
            }
            RestPadRow {
                RestDigitKey("4") { onDigit('4') }
                RestDigitKey("5") { onDigit('5') }
                RestDigitKey("6") { onDigit('6') }
            }
            RestPadRow {
                RestDigitKey("7") { onDigit('7') }
                RestDigitKey("8") { onDigit('8') }
                RestDigitKey("9") { onDigit('9') }
            }
            RestPadRow {
                Spacer(Modifier.weight(1f))
                RestDigitKey("0") { onDigit('0') }
                RestDigitKey("⌫", description = stringResource(R.string.cd_backspace)) { onBackspace() }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(KShape.Control)
                    .background(KColors.SurfaceRaised)
                    .tapClickable { controller.cancelKeypad() }
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.action_cancel), color = KColors.Soft, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
            val valid = parsed != null
            Box(
                Modifier
                    .weight(1.4f)
                    .heightIn(min = 44.dp)
                    .clip(KShape.Control)
                    .background(if (valid) KColors.AccentFill else KColors.Selected)
                    .tapClickable(enabled = valid) { controller.applyKeypad() }
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(R.string.action_apply),
                    color = if (valid) KColors.OnAccent else KColors.Muted,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun RestPadRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically, content = content)
}

@Composable
private fun RowScope.RestDigitKey(label: String, description: String? = null, onClick: () -> Unit) {
    Box(
        Modifier
            .weight(1f)
            .heightIn(min = 44.dp)
            .clip(KShape.Control)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .tapClickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = KColors.Bone,
            fontSize = if (label == "⌫") 20.sp else 22.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}
