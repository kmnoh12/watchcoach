package dev.kyungmin.watchcoach.phone.ui

import android.content.Context
import dev.kyungmin.watchcoach.phone.R
import dev.kyungmin.watchcoach.phone.countText
import androidx.compose.ui.graphics.toArgb
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyungmin.watchcoach.core.HeartZone
import kotlin.math.abs

/** One status line of the watch panel. Observable text and color; [tag] tells connection text from live telemetry. */
class LiveLine(text: String, var tag: String?) {
    private var line by mutableStateOf(text)
    private var argb by mutableStateOf<Int?>(null)
    /** Aqua for a live or connected line, soft neutral otherwise, both readable on the charcoal stage. */
    val color: Color get() {
        val palette = KTheme.viewerPalette
        val accent = if (palette.stageAccent == Color.Unspecified) palette.accent else palette.stageAccent
        val quiet = if (palette.stageSoft == Color.Unspecified) palette.soft else palette.stageSoft
        val set = argb ?: return accent
        return if (set == KPalette.Dark.accent.toArgb()) accent else quiet
    }
    /** Smaller text after the live count, e.g. "/10회". */
    var suffix by mutableStateOf("")
        private set
    var heartRate by mutableIntStateOf(0)
        private set
    /** (exercise index, set index) the live count was read for. */
    var countSet by mutableStateOf<Pair<Int, Int>?>(null)
        private set

    /** Plain status text replaces whatever live count the line was showing. */
    var text: String
        get() = line
        set(value) {
            line = value
            suffix = ""
            heartRate = 0
            countSet = null
        }

    fun show(live: LivePanelText) {
        line = live.title
        suffix = live.suffix
        heartRate = live.heartRate
        countSet = live.set
    }

    fun setTextColor(argb: Int) {
        this.argb = argb
    }
}

/** The panel carries only what the set rows don't: the live count and the heart rate. */
data class LivePanelText(
    val title: String,
    val suffix: String,
    val detail: String,
    val heartRate: Int,
    val set: Pair<Int, Int>? = null,
) {
    companion object {
        fun of(context: Context, phase: String, reps: Int, targetReps: Int, heartRate: Int): LivePanelText = when (phase) {
            "POSITIONING" -> LivePanelText(context.getString(R.string.live_preparing), "", context.getString(R.string.live_wrist_steady), 0)
            "PREPARING" -> LivePanelText(context.getString(R.string.live_preparing), "", context.getString(R.string.live_hold_steady), 0)
            "START_DIRECTION_WAITING" -> LivePanelText(context.getString(R.string.live_check_direction), "", context.getString(R.string.live_hold_or_start), 0)
            "RESTING" -> LivePanelText(context.getString(R.string.rest_in_progress), "", "", heartRate)
            "SET_COMPLETE" -> LivePanelText("$reps", context.countText(R.plurals.live_reps_done_suffix, reps), "", heartRate)
            else -> LivePanelText("$reps", context.countText(R.plurals.live_reps_target_suffix, targetReps), "", heartRate)
        }
    }
}

/**
 * The watch's last count stays in the line until the next message, so it is drawn only while the set it was read for
 * is still open on the exercise page being shown: not after that set, during a rest or on another page.
 */
fun liveCountVisible(countSet: Pair<Int, Int>?, pageIndex: Int, resting: Boolean, setCompleted: Boolean?): Boolean =
    !resting && countSet?.first == pageIndex && setCompleted == false

/** Paused before the first rep: the watch says "ready", so the phone must not show a running 0 either. */
fun readyWhilePaused(live: LiveLine, paused: Boolean): Boolean = paused && live.suffix.isNotEmpty() && live.text == "0"

/** Sits over the exercise viewer: readable from a distance while the phone lies beside you. */
@Composable
fun LivePanel(
    title: LiveLine,
    telemetry: LiveLine,
    modifier: Modifier = Modifier,
    showCount: Boolean = true,
    manualReps: Int? = null,
    otherSide: String? = null,
    paused: Boolean = false,
) {
    Column(modifier, horizontalAlignment = Alignment.End) {
        val ready = showCount && readyWhilePaused(title, paused)
        val counting = title.suffix.isNotEmpty()
        // Which way this set is recorded: counted by the watch, or by hand. At the largest fonts these lines would run
        // into the exercise name, and the set row already says it.
        val roomForMode = androidx.compose.ui.platform.LocalDensity.current.fontScale <= 1.3f
        if (otherSide != null) {
            Text(otherSide, color = KColors.OnViewer, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold)
        } else if (!roomForMode) Unit else if (manualReps != null && !(counting && showCount)) {
            Text(stringResource(R.string.workout_manual_log), color = KColors.OnViewerSoft, fontSize = 11.sp, lineHeight = 14.sp)
            Text(countLabel(R.plurals.count_reps, manualReps), color = KColors.OnViewer, fontSize = 24.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
        } else if (counting && showCount) Text(if (paused) stringResource(R.string.notif_state_paused) else "● " + stringResource(R.string.workout_auto_counting), color = KColors.OnViewerSoft, fontSize = 11.sp, lineHeight = 14.sp)
        if (ready) Text(stringResource(R.string.camera_beta_ready), color = title.color, fontSize = 24.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        else if (title.text.isNotEmpty() && (!counting || showCount)) Row(verticalAlignment = Alignment.Bottom) {
            val veryLarge = veryLargeText()
            Text(
                // At the largest fonts the status wraps only after a "·", never inside "세트 3".
                if (veryLarge && !counting) title.text.split(" · ").joinToString("\u00A0· ") { wholeWords(it).replace(' ', '\u00A0') } else title.text,
                color = title.color,
                fontSize = if (counting) 35.sp else 12.sp,
                lineHeight = if (counting) 37.sp else 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = if (!counting && veryLargeText()) 3 else 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = if (veryLargeText()) androidx.compose.ui.text.style.TextAlign.End else null,
                modifier = if (veryLarge && !counting) Modifier.semantics { this.text = AnnotatedString(title.text) } else Modifier,
            )
            if (counting) {
                Text(title.suffix, color = KColors.OnViewer, fontSize = 14.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
        }
        if (telemetry.text.isNotEmpty()) {
            Text(telemetry.text, color = telemetry.color, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium,
                maxLines = if (veryLargeText()) 2 else 1, overflow = TextOverflow.Ellipsis, textAlign = if (veryLargeText()) androidx.compose.ui.text.style.TextAlign.End else null)
        }
        if (title.heartRate in VALID_HEART_RATE) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BeatingHeart(title.heartRate)
                Spacer(Modifier.width(5.dp))
                Text(title.heartRate.toString(), color = KColors.OnViewer, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

private val VALID_HEART_RATE = 20..240

/** The watch's heart: filled in its zone colour, with a double beat at the measured rate. */
@Composable
private fun BeatingHeart(bpm: Int) {
    var periodMs by remember { mutableIntStateOf(beatPeriodMs(bpm)) }
    // A beat or two of drift in the reading must not restart the animation.
    LaunchedEffect(bpm) { if (abs(beatPeriodMs(bpm) - periodMs) >= 40) periodMs = beatPeriodMs(bpm) }
    val color = Color(HeartZone.color(bpm))
    key(periodMs) {
        val scale by rememberInfiniteTransition(label = "heart").animateFloat(
            initialValue = 1f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                keyframes {
                    durationMillis = periodMs
                    1.22f at (periodMs * 14 / 100)
                    1f at (periodMs * 28 / 100)
                    1.12f at (periodMs * 42 / 100)
                    1f at (periodMs * 56 / 100)
                },
            ),
            label = "beat",
        )
        Canvas(Modifier.size(16.dp).graphicsLayer { scaleX = scale; scaleY = scale }) {
            drawPath(heartPath(size.minDimension / 24f), color)
        }
    }
}

private fun beatPeriodMs(bpm: Int) = (60_000 / bpm).coerceIn(300, 1_500)

/** Material "favorite" on a 24 unit grid, the same outline the watch draws. */
private fun heartPath(unit: Float) = Path().apply {
    moveTo(12f * unit, 21.35f * unit)
    lineTo(10.55f * unit, 20.03f * unit)
    cubicTo(5.4f * unit, 15.36f * unit, 2f * unit, 12.28f * unit, 2f * unit, 8.5f * unit)
    cubicTo(2f * unit, 5.42f * unit, 4.42f * unit, 3f * unit, 7.5f * unit, 3f * unit)
    cubicTo(9.24f * unit, 3f * unit, 10.91f * unit, 3.81f * unit, 12f * unit, 5.09f * unit)
    cubicTo(13.09f * unit, 3.81f * unit, 14.76f * unit, 3f * unit, 16.5f * unit, 3f * unit)
    cubicTo(19.58f * unit, 3f * unit, 22f * unit, 5.42f * unit, 22f * unit, 8.5f * unit)
    cubicTo(22f * unit, 12.28f * unit, 18.6f * unit, 15.36f * unit, 13.45f * unit, 20.04f * unit)
    close()
}
