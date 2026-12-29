package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import dev.kyungmin.watchcoach.phone.DisplayLabels
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.res.stringResource
import dev.kyungmin.watchcoach.phone.R
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

data class EditTarget(val exerciseIndex: Int, val setIndex: Int, val field: SetField)

/** What the keypad says while a cardio machine's value is typed; [next] is the field that follows, if any. */
data class CardioKeypad(val label: String, val unit: String?, val decimals: Boolean, val next: String?)

private const val PRESS_MIN_MS = 90L
private const val PRESSED_SCALE = 0.86f

/** Edits apply live. The dial and the number keys drive the same value; the footer walks weight, then reps, then finishes. */
@Composable
fun WorkoutKeypad(
    setName: String,
    field: SetField,
    seconds: Boolean,
    usePounds: Boolean,
    alreadyDone: Boolean,
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    onRulerPick: (String) -> Unit,
    onDigit: (Char) -> Unit,
    onBackspace: () -> Unit,
    onUnit: (Boolean) -> Unit,
    onClose: () -> Unit,
    onGo: () -> Unit,
    modifier: Modifier = Modifier,
    /** Side panel in a short landscape window: smaller keys and spacing so the whole pad fits without scrolling. */
    compact: Boolean = false,
    /** A window too low for the whole pad: keys and foot buttons come first, the ruler scrolls below them. */
    low: Boolean = false,
    keyHeight: Dp = 58.dp,
    cardio: CardioKeypad? = null,
) {
    val weight = field == SetField.WEIGHT
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // A very short landscape/tabletop side panel scrolls with keys first so digits and Close/Done are never clipped.
        val compactLow = compact && maxHeight < 330.dp
        val effectiveLow = low || compactLow
        val fillKeys = compact && !compactLow
        val effectiveKeyHeight = if (compactLow) minOf(keyHeight, 36.dp) else keyHeight
        Column(
            Modifier.fillMaxWidth()
                .then(if (fillKeys) Modifier.fillMaxHeight().clipToBounds() else Modifier)
                .then(if (compactLow) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .background(KColors.Bg)
                .padding(bottom = if (compact) 8.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 10.dp),
        ) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(KColors.Hairline))
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    val lines = if (cardio != null && !DisplayLabels.isKorean(LocalContext.current)) 2 else 1
                    FitText(setName, KColors.Bone, 15.sp, fontWeight = FontWeight.Medium, maxLines = lines)
                    FitText(cardio?.label ?: if (weight) stringResource(R.string.keypad_weight) else if (seconds) stringResource(R.string.col_time) else stringResource(R.string.keypad_reps), KColors.Soft, 14.sp)
                }
                // The switch already shows the unit. Keep its space clear even for a six-digit entry.
                Hero(value, if (cardio != null) cardio.unit else if (weight) null else if (seconds) stringResource(R.string.unit_sec_short) else countLabel(R.plurals.unit_reps_short, value.text.toIntOrNull() ?: 0), onValueChange, Modifier.weight(1.6f))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    if (weight) UnitSwitch(usePounds, onUnit, Modifier)
                }
            }
            if (!effectiveLow && cardio == null) SetValueRuler(value.text, weight, onRulerPick)
            NumberKeys(cardio?.decimals ?: weight, onDigit, onBackspace, fillKeys, effectiveKeyHeight, if (fillKeys) Modifier.weight(1f) else Modifier)
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FootButton(stringResource(R.string.action_close), KColors.SurfaceRaised, KColors.Bone, Modifier.weight(1f), onClose, compact)
                val go = when {
                    cardio != null -> cardio.next?.let { stringResource(R.string.keypad_next_field, it) } ?: stringResource(R.string.action_done)
                    weight -> stringResource(R.string.keypad_next_field, stringResource(if (seconds) R.string.col_time else R.string.keypad_reps))
                    alreadyDone -> stringResource(R.string.action_done)
                    else -> stringResource(R.string.keypad_finish_set, setName)
                }
                FootButton(go, KColors.AccentFill, KColors.OnAccent, Modifier.weight(2.4f), onGo, compact)
            }
            if (effectiveLow && cardio == null) SetValueRuler(value.text, weight, onRulerPick)
        }
    }
}

/** The big number stays centred under the needle; its unit hangs off the right edge of the digits. */
@Composable
private fun Hero(value: TextFieldValue, unit: String?, onValueChange: (TextFieldValue) -> Unit, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val gap = with(density) { 5.dp.roundToPx() }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val size = HeroFontSize * minOf(1f, 1.2f / density.fontScale)
        val style = TextStyle(fontSize = size, fontWeight = FontWeight.Bold)
        val naturalWidth = measurer.measure(value.text, style).size.width
        val heroSize = size * minOf(1f, (constraints.maxWidth - gap).toFloat() / (naturalWidth + 1))
        val digitsWidth = measurer.measure(value.text, style.copy(fontSize = heroSize)).size.width
        SetValueField(value, onValueChange, SetValueLook.Hero, autoFocus = true, fontSize = heroSize, modifier = Modifier.testTag("setValueHero"))
        if (unit != null) Text(
            unit,
            color = KColors.Muted,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.align(Alignment.BottomCenter).layout { measurable, constraints ->
                val text = measurable.measure(constraints)
                layout(text.width, text.height) {
                    text.place(digitsWidth / 2 + gap + text.width / 2, -gap)
                }
            },
        )
    }
}

@Composable
private fun UnitSwitch(usePounds: Boolean, onUnit: (Boolean) -> Unit, modifier: Modifier) {
    Row(modifier.clip(KShape.Control).background(KColors.SurfaceRaised)) {
        listOf("kg" to false, "lb" to true).forEach { (text, pounds) ->
            val selected = pounds == usePounds
            Text(
                text,
                color = if (selected) KColors.OnChosen else KColors.Muted,
                fontSize = 13.sp * minOf(1f, 1.2f / LocalDensity.current.fontScale),
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier
                    .clip(KShape.Control)
                    .background(if (selected) KColors.Chosen else Color.Transparent)
                    .tapClickable { if (!selected) onUnit(pounds) }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            )
        }
    }
}

@Composable
private fun NumberKeys(decimals: Boolean, onDigit: (Char) -> Unit, onBackspace: () -> Unit, compact: Boolean, keyHeight: Dp, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val sep = dev.kyungmin.watchcoach.phone.LocaleFormat.decimalSeparator(
        dev.kyungmin.watchcoach.phone.LocaleFormat.activeLocale(context),
    )
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        KeyRow(compact, keyHeight) { Key("1") { onDigit('1') }; Key("2") { onDigit('2') }; Key("3") { onDigit('3') } }
        KeyRow(compact, keyHeight) { Key("4") { onDigit('4') }; Key("5") { onDigit('5') }; Key("6") { onDigit('6') } }
        KeyRow(compact, keyHeight) { Key("7") { onDigit('7') }; Key("8") { onDigit('8') }; Key("9") { onDigit('9') } }
        KeyRow(compact, keyHeight) {
            if (decimals) Key(sep.toString()) { onDigit(sep) } else Box(Modifier.weight(1f))
            Key("0") { onDigit('0') }
            Key("⌫", repeat = true) { onBackspace() }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.KeyRow(compact: Boolean, height: Dp, content: @Composable RowScope.() -> Unit) {
    // Compact: the four rows share whatever height the side panel has left, so the footer sits on the bottom edge.
    Row(Modifier.fillMaxWidth().then(if (compact) Modifier.weight(1f) else Modifier.height(height)), content = content)
}

/** Sinks fast and turns sage, then springs back past its size and settles while the sage fades. */
@Composable
private fun RowScope.Key(label: String, repeat: Boolean = false, onPress: () -> Unit) {
    val scope = rememberCoroutineScope()
    val tick = rememberTapHaptic()
    val action = rememberUpdatedState(onPress)
    var pressed by remember { mutableStateOf(false) }
    val scale = remember { Animatable(1f) }
    val fill by animateColorAsState(
        if (pressed) KColors.AccentFill else KColors.AccentFill.copy(alpha = 0f),
        tween(if (pressed) 40 else 260),
        label = "key-fill",
    )
    val ink by animateColorAsState(if (pressed) KColors.OnAccent else KColors.Bone, tween(if (pressed) 40 else 260), label = "key-ink")
    Box(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .clip(KShape.Control)
            .background(fill)
            .pointerInput(repeat) {
                detectTapGestures(onPress = {
                    pressed = true
                    val pressedAt = System.currentTimeMillis()
                    scope.launch { scale.animateTo(PRESSED_SCALE, tween(70)) }
                    tick()
                    action.value()
                    // Holding a repeat key keeps stepping, like a hardware key.
                    val job = if (repeat) scope.launch {
                        delay(420)
                        while (true) {
                            action.value()
                            delay(70)
                        }
                    } else null
                    tryAwaitRelease()
                    job?.cancel()
                    scope.launch {
                        delay((PRESS_MIN_MS - (System.currentTimeMillis() - pressedAt)).coerceAtLeast(0))
                        pressed = false
                        scale.animateTo(1f, spring(dampingRatio = 0.42f, stiffness = Spring.StiffnessMedium))
                    }
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = ink, fontSize = if (label == "⌫") 27.sp else 31.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun FootButton(text: String, fill: Color, ink: Color, modifier: Modifier, onClick: () -> Unit, compact: Boolean = false) {
    Box(
        modifier.height(if (compact) 38.dp else 56.dp).clip(KShape.Control).background(fill).tapClickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        FitText(text, ink, 16.sp, Modifier.padding(horizontal = 4.dp), FontWeight.Bold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}
