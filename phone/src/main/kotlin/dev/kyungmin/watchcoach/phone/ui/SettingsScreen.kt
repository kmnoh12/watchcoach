package dev.kyungmin.watchcoach.phone.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import dev.kyungmin.watchcoach.phone.BuildConfig
import dev.kyungmin.watchcoach.phone.R
import dev.kyungmin.watchcoach.phone.ThemeChoice
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyungmin.watchcoach.core.ProgressionSettings
import dev.kyungmin.watchcoach.core.ProgressionSpeed
import dev.kyungmin.watchcoach.phone.RestMuscleGroup
import kotlin.math.roundToInt

class SettingsActions(val back: () -> Unit, val profile: () -> Unit = {}, val tempo: () -> Unit = {}, val posture: () -> Unit = {},
    val diagnostics: () -> Unit = {}, val sensorLogs: () -> Unit = {},
    val backupExport: () -> Unit = {}, val backupImport: () -> Unit = {})

@Composable
internal fun SettingsScreen(
    actions: SettingsActions,
    progression: ProgressionSettings = ProgressionSettings(),
    oneArmOnly: Boolean = false,
    onOneArmOnlyChange: (Boolean) -> Boolean = { true },
    manualAutoFinish: Boolean = true,
    onManualAutoFinishChange: (Boolean) -> Boolean = { true },
    restSeconds: Map<RestMuscleGroup, Int> = emptyMap(),
    onRestClick: (RestMuscleGroup) -> Unit = {},
    theme: ThemeChoice = ThemeChoice.DARK,
    onThemeChange: (ThemeChoice) -> Boolean = { true },
    pounds: Boolean = false,
    onPoundsChange: (Boolean) -> Unit = {},
    languageLabel: String? = null,
    onLanguageClick: (() -> Unit)? = null,
    version: String = BuildConfig.VERSION_NAME,
    /** Null in a store build. */
    update: UpdateActions? = null,
    /** Each change callback returns whether the setting was saved; a refused save leaves the control where it was. */
    onProgressionChange: (ProgressionSettings) -> Boolean = { true },
) {
    MaterialTheme(colorScheme = kColorScheme(darkColorScheme(primary = KColors.Accent, onPrimary = KColors.OnAccent,
        background = KColors.Bg, surface = KColors.Surface, onSurface = KColors.White, outline = KColors.Hairline))) {
        // Kept out here so the page is still at the bottom after a document is closed.
        val scroll = rememberScrollState()
        var document by rememberSaveable { mutableStateOf<Int?>(null) }
        document?.let { title ->
            BackHandler { document = null }
            Box(Modifier.fillMaxSize().background(KColors.Bg).safeDrawingPadding()) { StoreDocument(title) { document = null } }
            return@MaterialTheme
        }
        Column(Modifier.fillMaxSize().background(KColors.Bg).centeredContent().safeDrawingPadding().verticalScroll(scroll).padding(20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.offset(x = (-12).dp).size(48.dp).clip(KShape.Control)
                    .tapClickable(role = Role.Button, onClick = actions.back), contentAlignment = Alignment.Center) {
                    KIcon(KIcon.Back, KColors.White, size = 24.dp, contentDescription = stringResource(R.string.cd_back))
                }
                FitText(stringResource(R.string.cd_settings), KColors.White, 28.sp, Modifier.weight(1f), FontWeight.Medium)
            }
            Spacer(Modifier.height(28.dp))
            ThemeSection(theme, onThemeChange)
            Spacer(Modifier.height(16.dp))
            var poundUnit by rememberSaveable { mutableStateOf(pounds) }
            WeightUnitSection(poundUnit) { poundUnit = it; onPoundsChange(it) }
            if (languageLabel != null && onLanguageClick != null) {
                Spacer(Modifier.height(16.dp))
                LanguageRow(languageLabel, onLanguageClick)
            }
            Spacer(Modifier.height(16.dp))
            ProgressionSection(progression, poundUnit, onProgressionChange)
            Spacer(Modifier.height(16.dp))
            DefaultRestSection(restSeconds, onRestClick)
            Spacer(Modifier.height(16.dp))
            OneArmSection(oneArmOnly, onOneArmOnlyChange)
            Spacer(Modifier.height(16.dp))
            ManualAutoFinishSection(manualAutoFinish, onManualAutoFinishChange)
            dev.kyungmin.watchcoach.phone.HealthSwitch()
            Spacer(Modifier.height(24.dp))
            OutlinedButton(onClick = tapAction(actions.profile), modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp), shape = KShape.Control) {
                Text(stringResource(R.string.settings_profile_wearing), color = KColors.White, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            SettingsNote(stringResource(R.string.settings_profile_hint))
            Spacer(Modifier.height(24.dp))
            OutlinedButton(onClick = tapAction(actions.backupExport), modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp), shape = KShape.Control) {
                Text(stringResource(R.string.backup_export), color = KColors.White, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = tapAction(actions.backupImport), modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp), shape = KShape.Control) {
                Text(stringResource(R.string.backup_import), color = KColors.White, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            if (!BuildConfig.STORE_BUILD) {
                Spacer(Modifier.height(24.dp))
                OutlinedButton(onClick = tapAction(actions.diagnostics), modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp), shape = KShape.Control) {
                    Text(stringResource(R.string.settings_error_export), color = KColors.White, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
                SettingsNote(stringResource(R.string.settings_error_export_note))
                Spacer(Modifier.height(24.dp))
                OutlinedButton(onClick = tapAction(actions.sensorLogs), modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp), shape = KShape.Control) {
                    Text(stringResource(R.string.settings_sensor_export), color = KColors.White, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
                SettingsNote(stringResource(R.string.settings_sensor_export_note))
            }
            if (update != null) {
                Spacer(Modifier.height(32.dp))
                UpdateSection(update)
            }
            Spacer(Modifier.height(32.dp))
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.menu_version), color = KColors.Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text(version, color = KColors.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
            for (title in listOf(R.string.store_privacy, R.string.store_health, R.string.store_licenses)) {
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).tapClickable(role = Role.Button) { document = title },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(stringResource(title), color = KColors.Muted, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun SettingsNote(
    text: String,
    color: Color = KColors.Muted,
    fontSize: TextUnit = 13.sp,
    lineHeight: TextUnit = TextUnit.Unspecified,
    modifier: Modifier = Modifier,
) {
    val korean = dev.kyungmin.watchcoach.phone.DisplayLabels.isKorean(LocalContext.current)
    val display = remember(text, korean) { if (korean) wholeWords(text) else text }
    Text(
        display,
        color = color,
        fontSize = fontSize,
        lineHeight = lineHeight,
        modifier = if (korean) modifier.semantics { this.text = AnnotatedString(text) } else modifier,
    )
}

/** The unit a workout starts in; each exercise can still be switched while training. */
@Composable
private fun WeightUnitSection(current: Boolean, onChange: (Boolean) -> Unit) {
    val toggle: @Composable () -> Unit = {
        Row(Modifier.clip(RoundedCornerShape(8.dp)).background(KColors.SurfaceRaised).padding(3.dp)) {
            listOf("kg" to false, "lb" to true).forEach { (label, value) ->
                Box(
                    Modifier.width(64.dp).heightIn(min = 48.dp).clip(KShape.Control)
                        .then(if (current == value) Modifier.background(if (KTheme.palette.isDark) KColors.Outline else KColors.Bg) else Modifier)
                        .tapClickable(role = Role.RadioButton) { onChange(value) },
                    contentAlignment = Alignment.Center,
                ) { FitText(label, if (current == value) KColors.White else KColors.Muted, 15.sp, fontWeight = FontWeight.Medium) }
            }
        }
    }
    if (veryLargeText()) {
        Column(
            Modifier.fillMaxWidth().kOutlinedCard(KShape.Panel, KColors.Outline).padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(stringResource(R.string.settings_weight_unit), color = KColors.White, fontSize = 16.sp, style = hyphenatedStyle())
            toggle()
        }
    } else {
        Row(
            Modifier.fillMaxWidth().kOutlinedCard(KShape.Panel, KColors.Outline).padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.settings_weight_unit), color = KColors.White, fontSize = 16.sp, style = hyphenatedStyle(), modifier = Modifier.weight(1f).padding(end = 8.dp))
            toggle()
        }
    }
}

/** Single-row language selector (no first-run popup, no helper text). */
@Composable
private fun LanguageRow(currentLabel: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().kOutlinedCard(KShape.Panel, KColors.Outline).pressable(onClick)
            .padding(horizontal = 16.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val context = androidx.compose.ui.platform.LocalContext.current
        Text(
            context.getString(dev.kyungmin.watchcoach.phone.R.string.lang_setting_title),
            color = KColors.White,
            fontSize = 16.sp,
            modifier = Modifier.weight(1f),
        )
        Text(currentLabel, color = KColors.Accent, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

/** Phone setting, light, dark: one small switch of three icons, with the corners of the app's other two-part switches. */
@Composable
private fun ThemeSection(choice: ThemeChoice, onChange: (ThemeChoice) -> Boolean) {
    var current by remember { mutableStateOf(choice) }
    val slot = 48.dp
    val thumb by animateFloatAsState(current.ordinal.toFloat(), tween(220), label = "theme")
    Row(
        Modifier.fillMaxWidth().kOutlinedCard(KShape.Panel, KColors.Outline).padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsNote(stringResource(R.string.settings_theme), color = KColors.White, fontSize = 16.sp, modifier = Modifier.weight(1f).padding(end = 8.dp))
        Box(Modifier.clip(RoundedCornerShape(8.dp)).background(KColors.SurfaceRaised).padding(3.dp)) {
            Box(
                Modifier.offset { IntOffset((slot.toPx() * thumb).roundToInt(), 0) }.size(slot, 48.dp)
                    .clip(KShape.Control).background(if (KTheme.palette.isDark) KColors.Outline else KColors.Bg),
            )
            Row {
                ThemeChoice.entries.forEach { option ->
                    val chosen = option == current
                    Box(
                        Modifier.size(slot, 48.dp).semantics { selected = chosen }
                            .pressable { if (!chosen && onChange(option)) current = option },
                        contentAlignment = Alignment.Center,
                    ) {
                        KIcon(
                            when (option) { ThemeChoice.SYSTEM -> KIcon.Phone; ThemeChoice.LIGHT -> KIcon.Sun; ThemeChoice.DARK -> KIcon.Moon },
                            if (chosen) KColors.White else KColors.Muted, size = 22.dp, contentDescription = when (option) { ThemeChoice.SYSTEM -> stringResource(R.string.theme_system); ThemeChoice.LIGHT -> stringResource(R.string.theme_light); ThemeChoice.DARK -> stringResource(R.string.theme_dark) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DefaultRestSection(seconds: Map<RestMuscleGroup, Int>, onClick: (RestMuscleGroup) -> Unit) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().kOutlinedCard(KShape.Panel, KColors.Outline).padding(horizontal = 16.dp, vertical = 16.dp)) {
        Text(stringResource(R.string.settings_default_rest), color = KColors.White, fontSize = 16.sp)
        SettingsNote(stringResource(R.string.settings_default_rest_note), color = KColors.Soft, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        RestMuscleGroup.entries.forEach { group ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).pressable { onClick(group) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    Text(group.localizedLabel(context), color = KColors.White)
                    Text(group.localizedHint(context), color = KColors.Soft, fontSize = 12.sp)
                }
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.unit_sec_format, seconds[group] ?: group.defaultSeconds), color = KColors.Accent)
            }
        }
    }
}

@Composable
private fun OneArmSection(enabled: Boolean, onChange: (Boolean) -> Boolean) {
    var on by remember { mutableStateOf(enabled) }
    Row(Modifier.fillMaxWidth().kOutlinedCard(KShape.Panel, KColors.Outline).padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_one_arm), color = KColors.White, fontSize = 16.sp)
            Spacer(Modifier.height(3.dp))
            SettingsNote(stringResource(R.string.settings_one_arm_hint), color = KColors.Soft, fontSize = 12.sp)
        }
        Spacer(Modifier.width(12.dp))
        SquareSwitch(on, stringResource(R.string.settings_one_arm)) { if (onChange(it)) on = it }
    }
}

@Composable
private fun ManualAutoFinishSection(enabled: Boolean, onChange: (Boolean) -> Boolean) {
    var on by remember { mutableStateOf(enabled) }
    Row(Modifier.fillMaxWidth().kOutlinedCard(KShape.Panel, KColors.Outline).padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_auto_finish), color = KColors.White, fontSize = 16.sp)
            Spacer(Modifier.height(3.dp))
            SettingsNote(stringResource(R.string.settings_auto_finish_hint), color = KColors.Soft, fontSize = 12.sp)
        }
        Spacer(Modifier.width(12.dp))
        SquareSwitch(on, stringResource(R.string.settings_auto_finish)) { if (onChange(it)) on = it }
    }
}

/** One switch for the whole app; the speed controls underneath dim while it is off. */
@Composable
private fun ProgressionSection(settings: ProgressionSettings, pounds: Boolean, onChange: (ProgressionSettings) -> Boolean) {
    var current by remember { mutableStateOf(settings) }
    val haptic = LocalHapticFeedback.current
    fun update(next: ProgressionSettings) {
        if (next == current) return // a drag repeats the same detent; buzz and save only on a real change
        if (!onChange(next)) return // not saved: the switch and slider keep showing what is stored
        if (next.speed != current.speed) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        current = next
    }
    Column(Modifier.fillMaxWidth().kOutlinedCard(KShape.Panel, KColors.Outline).padding(horizontal = 16.dp, vertical = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_progression), color = KColors.White, fontSize = 16.sp)
                Spacer(Modifier.height(3.dp))
                SettingsNote(stringResource(R.string.settings_progression_hint), color = KColors.Soft, fontSize = 12.sp)
            }
            Spacer(Modifier.width(12.dp))
            SquareSwitch(current.enabled, stringResource(R.string.settings_progression)) { update(current.copy(enabled = it)) }
        }
        Column(Modifier.alpha(if (current.enabled) 1f else .35f)) {
            Spacer(Modifier.height(14.dp))
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(KColors.Hairline))
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom) {
                Text(stringResource(R.string.settings_progression_speed), color = KColors.Soft, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Text(current.speed.label(), color = KColors.Accent, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
            SpeedSlider(current.speed, current.enabled) { update(current.copy(speed = it)) }
            Spacer(Modifier.height(10.dp))
            SettingsNote(current.speed.description(), color = KColors.Soft, fontSize = 12.sp, lineHeight = 18.sp)
            Spacer(Modifier.height(14.dp))
            ProgressionExample(current.speed, pounds)
        }
    }
}

/** The app's one switch: the settings rows and the result screen's "루틴 저장" both draw it. */
@Composable
internal fun SquareSwitch(on: Boolean, description: String, onChange: (Boolean) -> Unit) {
    Box(
        Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .tapToggleable(on, remember { MutableInteractionSource() }, indication = null, role = Role.Switch, onValueChange = onChange)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        SquareSwitchVisual(on = on)
    }
}

@Composable
internal fun SquareSwitchVisual(on: Boolean, modifier: Modifier = Modifier) {
    val position by animateFloatAsState(if (on) 1f else 0f, tween(200), label = "switch")
    Box(
        modifier.size(width = 44.dp, height = 26.dp).clip(KShape.Control).background(if (on) KColors.AccentFill else KColors.Hairline),
    ) {
        Box(
            Modifier.offset(x = (3 + 18 * position).dp, y = 3.dp).size(20.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
                .background(if (on) KColors.OnAccent else KColors.Muted),
        )
    }
}

private val THUMB = 22.dp

/** Three detents on a hairline track; a tap or a drag snaps to the nearest one. */
@Composable
private fun SpeedSlider(speed: ProgressionSpeed, enabled: Boolean, onSpeed: (ProgressionSpeed) -> Unit) {
    val speedDescription = stringResource(R.string.settings_progression_speed)
    val speedState = speed.label()
    val all = ProgressionSpeed.values()
    val index = all.indexOf(speed)
    val density = LocalDensity.current
    var widthPx by remember { mutableStateOf(0) }
    val thumbPx = with(density) { THUMB.toPx() }
    fun nearest(x: Float): ProgressionSpeed {
        val span = (widthPx - thumbPx).coerceAtLeast(1f)
        return all[(((x - thumbPx / 2) / span).coerceIn(0f, 1f) * (all.size - 1)).roundToInt()]
    }
    val fraction by animateFloatAsState(index.toFloat() / (all.size - 1), tween(200), label = "speed")
    val travel = with(density) { (widthPx - thumbPx).coerceAtLeast(0f).toDp() }
    Box(
        Modifier.fillMaxWidth().height(40.dp).padding(top = 6.dp)
            .onSizeChanged { widthPx = it.width }
            .semantics { contentDescription = speedDescription; stateDescription = speedState }
            .pointerInput(enabled) { if (enabled) detectTapGestures { onSpeed(nearest(it.x)) } }
            .pointerInput(enabled) { if (enabled) detectHorizontalDragGestures { change, _ -> onSpeed(nearest(change.position.x)) } },
    ) {
        Box(Modifier.align(Alignment.CenterStart).padding(horizontal = THUMB / 2).fillMaxWidth().then(
            Modifier.height(2.dp).background(KColors.Hairline)))
        Box(Modifier.align(Alignment.CenterStart).padding(start = THUMB / 2).width(travel * fraction).height(2.dp).background(KColors.Graphic))
        all.indices.forEach { i ->
            Box(Modifier.align(Alignment.CenterStart).offset(x = THUMB / 2 + travel * (i.toFloat() / (all.size - 1)) - 1.dp)
                .size(width = 2.dp, height = 12.dp).background(KColors.Faint))
        }
        Box(Modifier.align(Alignment.CenterStart).offset(x = travel * fraction).size(THUMB).clip(KShape.Control).background(KColors.Graphic))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        all.forEachIndexed { i, option ->
            FitText(
                option.label(), if (option == speed) KColors.White else KColors.Muted, 12.sp,
                modifier = Modifier.weight(1f),
                textAlign = when (i) {
                    0 -> androidx.compose.ui.text.style.TextAlign.Start
                    all.lastIndex -> androidx.compose.ui.text.style.TextAlign.End
                    else -> androidx.compose.ui.text.style.TextAlign.Center
                },
            )
        }
    }
}

/** A labelled sample of what the chosen speed does, so the numbers are not mistaken for the user's own. */
@Composable
private fun ProgressionExample(speed: ProgressionSpeed, pounds: Boolean) {
    Column(Modifier.fillMaxWidth().clip(KShape.Control).background(KColors.Surface).padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.settings_example), color = KColors.Soft, fontSize = 11.sp,
                modifier = Modifier.border(0.5.dp, KColors.Outline, androidx.compose.foundation.shape.RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 1.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.settings_example_bench), color = KColors.Soft, fontSize = 12.sp)
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.settings_example_situation), color = KColors.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.settings_next_target), color = KColors.Muted, fontSize = 11.sp)
        }
        ExampleRow(stringResource(R.string.settings_example_first), speed.exampleFirst(pounds))
        ExampleRow(stringResource(R.string.settings_example_second), speed.exampleSecond(pounds))
    }
}

@Composable
private fun ExampleRow(situation: String, next: String) {
    Box(Modifier.fillMaxWidth().height(0.5.dp).background(KColors.Hairline))
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.Top) {
        Text(situation, color = KColors.Soft, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.weight(1f).padding(end = 12.dp))
        Text(next, color = KColors.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ProgressionSpeed.label() = when (this) {
    ProgressionSpeed.SLOW -> stringResource(R.string.speed_slow)
    ProgressionSpeed.NORMAL -> stringResource(R.string.speed_normal)
    ProgressionSpeed.FAST -> stringResource(R.string.speed_fast)
}

@Composable
private fun ProgressionSpeed.description() = when (this) {
    ProgressionSpeed.SLOW -> stringResource(R.string.speed_slow_hint)
    ProgressionSpeed.NORMAL -> stringResource(R.string.speed_normal_hint)
    ProgressionSpeed.FAST -> stringResource(R.string.speed_fast_hint)
}

@Composable
private fun ProgressionSpeed.exampleFirst(pounds: Boolean) = if (this == ProgressionSpeed.FAST) exampleRaise(pounds) else exampleKeep(pounds)
@Composable
private fun ProgressionSpeed.exampleSecond(pounds: Boolean) = if (this == ProgressionSpeed.SLOW) exampleKeep(pounds) else exampleRaise(pounds)

/** A pound bar moves in its own plates (175 → 185 lb), not in converted kilograms. */
@Composable
private fun exampleKeep(pounds: Boolean) = stringResource(if (pounds) R.string.speed_example_keep_lb else R.string.speed_example_keep)
@Composable
private fun exampleRaise(pounds: Boolean) = stringResource(if (pounds) R.string.speed_example_raise_lb else R.string.speed_example_raise)
