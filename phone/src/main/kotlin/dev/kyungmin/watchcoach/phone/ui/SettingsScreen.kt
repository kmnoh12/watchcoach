package dev.kyungmin.watchcoach.phone.ui

import dev.kyungmin.watchcoach.phone.ThemeChoice
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyungmin.watchcoach.core.ProgressionSettings
import dev.kyungmin.watchcoach.core.ProgressionSpeed
import dev.kyungmin.watchcoach.phone.RestMuscleGroup
import kotlin.math.roundToInt

class SettingsActions(val back: () -> Unit, val profile: () -> Unit = {}, val tempo: () -> Unit = {}, val posture: () -> Unit = {},
    val diagnostics: () -> Unit = {}, val sensorLogs: () -> Unit = {})

@Composable
internal fun SettingsScreen(
    actions: SettingsActions,
    progression: ProgressionSettings = ProgressionSettings(),
    personalization: Boolean = true,
    onPersonalizationChange: (Boolean) -> Boolean = { true },
    oneArmOnly: Boolean = false,
    onOneArmOnlyChange: (Boolean) -> Boolean = { true },
    manualAutoFinish: Boolean = true,
    onManualAutoFinishChange: (Boolean) -> Boolean = { true },
    restSeconds: Map<RestMuscleGroup, Int> = emptyMap(),
    onRestClick: (RestMuscleGroup) -> Unit = {},
    theme: ThemeChoice = ThemeChoice.DARK,
    onThemeChange: (ThemeChoice) -> Boolean = { true },
    languageLabel: String? = null,
    onLanguageClick: (() -> Unit)? = null,
    /** Each change callback returns whether the setting was saved; a refused save leaves the control where it was. */
    onProgressionChange: (ProgressionSettings) -> Boolean = { true },
) {
    MaterialTheme(colorScheme = kColorScheme(darkColorScheme(primary = KColors.Accent, onPrimary = KColors.OnAccent,
        background = KColors.Bg, surface = KColors.Surface, onSurface = KColors.White, outline = KColors.Hairline))) {
        Column(Modifier.fillMaxSize().background(KColors.Bg).centeredContent().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = tapAction(actions.back)) { KIcon(KIcon.Back, KColors.White) }
                Text("설정", color = KColors.White, fontSize = 28.sp, fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.height(28.dp))
            ThemeSection(theme, onThemeChange)
            if (languageLabel != null && onLanguageClick != null) {
                Spacer(Modifier.height(16.dp))
                LanguageRow(languageLabel, onLanguageClick)
            }
            Spacer(Modifier.height(16.dp))
            ProgressionSection(progression, onProgressionChange)
            Spacer(Modifier.height(16.dp))
            DefaultRestSection(restSeconds, onRestClick)
            Spacer(Modifier.height(16.dp))
            PersonalizationSection(personalization, onPersonalizationChange)
            Spacer(Modifier.height(16.dp))
            OneArmSection(oneArmOnly, onOneArmOnlyChange)
            Spacer(Modifier.height(16.dp))
            ManualAutoFinishSection(manualAutoFinish, onManualAutoFinishChange)
            Spacer(Modifier.height(24.dp))
            OutlinedButton(onClick = tapAction(actions.profile), modifier = Modifier.fillMaxWidth().height(50.dp), shape = KShape.Control) {
                Text("내 운동 프로필 · 워치 착용", color = KColors.White)
            }
            Text("신체 정보와 평소 착용 상태를 폰에 저장합니다. 로그인 없이 설정할 수 있습니다.", color = KColors.Muted, fontSize = 13.sp)
            Spacer(Modifier.height(24.dp))
            OutlinedButton(onClick = tapAction(actions.diagnostics), modifier = Modifier.fillMaxWidth().height(50.dp), shape = KShape.Control) {
                Text("오류 기록 저장", color = KColors.White)
            }
            Text("앱 종료 원인 확인용 ZIP 파일 저장. 저장한 파일을 채팅에 첨부해 주세요.", color = KColors.Muted, fontSize = 13.sp)
            Spacer(Modifier.height(24.dp))
            OutlinedButton(onClick = tapAction(actions.sensorLogs), modifier = Modifier.fillMaxWidth().height(50.dp), shape = KShape.Control) {
                Text("센서 기록 전체 저장", color = KColors.White)
            }
            Text("지금까지 폰에 쌓인 워치 센서 원본을 날짜별 폴더로 묶어 ZIP으로 저장합니다. 저장한 파일을 채팅에 첨부해 주세요.", color = KColors.Muted, fontSize = 13.sp)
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
        Text("화면 테마", color = KColors.White, fontSize = 16.sp, modifier = Modifier.weight(1f))
        Box(Modifier.clip(RoundedCornerShape(8.dp)).background(KColors.SurfaceRaised).padding(3.dp)) {
            Box(
                Modifier.offset { IntOffset((slot.toPx() * thumb).roundToInt(), 0) }.size(slot, 42.dp)
                    .clip(KShape.Control).background(if (KTheme.palette.isDark) KColors.Outline else KColors.Bg),
            )
            Row {
                ThemeChoice.entries.forEach { option ->
                    val chosen = option == current
                    Box(
                        Modifier.size(slot, 42.dp).semantics { selected = chosen }
                            .pressable { if (!chosen && onChange(option)) current = option },
                        contentAlignment = Alignment.Center,
                    ) {
                        KIcon(
                            when (option) { ThemeChoice.SYSTEM -> KIcon.Phone; ThemeChoice.LIGHT -> KIcon.Sun; ThemeChoice.DARK -> KIcon.Moon },
                            if (chosen) KColors.White else KColors.Muted, size = 22.dp, contentDescription = option.label,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DefaultRestSection(seconds: Map<RestMuscleGroup, Int>, onClick: (RestMuscleGroup) -> Unit) {
    Column(Modifier.fillMaxWidth().kOutlinedCard(KShape.Panel, KColors.Outline).padding(horizontal = 16.dp, vertical = 16.dp)) {
        Text("기본 휴식 시간", color = KColors.White, fontSize = 16.sp)
        Text("아직 수행 기록이 없는 운동을 추가할 때 적용", color = KColors.Soft, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        RestMuscleGroup.entries.forEach { group ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).pressable { onClick(group) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    Text(group.label, color = KColors.White)
                    Text(group.hint, color = KColors.Soft, fontSize = 12.sp)
                }
                Spacer(Modifier.width(12.dp))
                Text("${seconds[group] ?: group.defaultSeconds}초", color = KColors.Accent)
            }
        }
    }
}

@Composable
private fun PersonalizationSection(enabled: Boolean, onChange: (Boolean) -> Boolean) {
    var on by remember { mutableStateOf(enabled) }
    Row(Modifier.fillMaxWidth().kOutlinedCard(KShape.Panel, KColors.Outline).padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("측정 보정 적용", color = KColors.White, fontSize = 16.sp)
            Spacer(Modifier.height(3.dp))
            Text("보정한 운동은 내 기준으로 횟수 측정, 끄면 일반 기준 적용", color = KColors.Soft, fontSize = 12.sp)
        }
        Spacer(Modifier.width(12.dp))
        SquareSwitch(on, "측정 보정 적용") { if (onChange(it)) on = it }
    }
}

@Composable
private fun OneArmSection(enabled: Boolean, onChange: (Boolean) -> Boolean) {
    var on by remember { mutableStateOf(enabled) }
    Row(Modifier.fillMaxWidth().kOutlinedCard(KShape.Panel, KColors.Outline).padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("원암 운동 한 손만 하기", color = KColors.White, fontSize = 16.sp)
            Spacer(Modifier.height(3.dp))
            Text("끄면 첫 손(다리) 완료 후 반대쪽 직접 기록", color = KColors.Soft, fontSize = 12.sp)
        }
        Spacer(Modifier.width(12.dp))
        SquareSwitch(on, "원암 운동 한 손만 하기") { if (onChange(it)) on = it }
    }
}

@Composable
private fun ManualAutoFinishSection(enabled: Boolean, onChange: (Boolean) -> Boolean) {
    var on by remember { mutableStateOf(enabled) }
    Row(Modifier.fillMaxWidth().kOutlinedCard(KShape.Panel, KColors.Outline).padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("수동 운동 자동 종료", color = KColors.White, fontSize = 16.sp)
            Spacer(Modifier.height(3.dp))
            Text("직전 세트 시간 +10초 후 추정 횟수로 자동 완료", color = KColors.Soft, fontSize = 12.sp)
        }
        Spacer(Modifier.width(12.dp))
        SquareSwitch(on, "수동 운동 자동 종료") { if (onChange(it)) on = it }
    }
}

/** One switch for the whole app; the speed controls underneath dim while it is off. */
@Composable
private fun ProgressionSection(settings: ProgressionSettings, onChange: (ProgressionSettings) -> Boolean) {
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
                Text("점진적 과부하 사용", color = KColors.White, fontSize = 16.sp)
                Spacer(Modifier.height(3.dp))
                Text("운동 결과에 맞춰 다음 목표 자동 입력", color = KColors.Soft, fontSize = 12.sp)
            }
            Spacer(Modifier.width(12.dp))
            SquareSwitch(current.enabled, "점진적 과부하 사용") { update(current.copy(enabled = it)) }
        }
        Column(Modifier.alpha(if (current.enabled) 1f else .35f)) {
            Spacer(Modifier.height(14.dp))
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(KColors.Hairline))
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom) {
                Text("진행 속도", color = KColors.Soft, fontSize = 12.sp)
                Text(current.speed.label(), color = KColors.Accent, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
            SpeedSlider(current.speed, current.enabled) { update(current.copy(speed = it)) }
            Spacer(Modifier.height(10.dp))
            Text(current.speed.description(), color = KColors.Soft, fontSize = 12.sp, lineHeight = 18.sp)
            Spacer(Modifier.height(14.dp))
            ProgressionExample(current.speed)
        }
    }
}

/** The app's one switch: the settings rows and the result screen's "루틴 저장" both draw it. */
@Composable
internal fun SquareSwitch(on: Boolean, description: String, onChange: (Boolean) -> Unit) {
    val position by animateFloatAsState(if (on) 1f else 0f, tween(200), label = "switch")
    Box(
        Modifier.size(width = 44.dp, height = 26.dp).clip(KShape.Control).background(if (on) KColors.AccentFill else KColors.Hairline)
            .tapToggleable(on, remember { MutableInteractionSource() }, indication = null, role = Role.Switch, onValueChange = onChange)
            .semantics { contentDescription = description },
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
            .semantics { contentDescription = "진행 속도"; stateDescription = speed.label() }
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
    Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween) {
        all.forEach { Text(it.label(), color = if (it == speed) KColors.White else KColors.Muted, fontSize = 12.sp) }
    }
}

/** A labelled sample of what the chosen speed does, so the numbers are not mistaken for the user's own. */
@Composable
private fun ProgressionExample(speed: ProgressionSpeed) {
    Column(Modifier.fillMaxWidth().clip(KShape.Control).background(KColors.Surface).padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("예시", color = KColors.Soft, fontSize = 11.sp,
                modifier = Modifier.border(0.5.dp, KColors.Outline, androidx.compose.foundation.shape.RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 1.dp))
            Spacer(Modifier.width(6.dp))
            Text("벤치 프레스 · 목표 6~10회", color = KColors.Soft, fontSize = 12.sp)
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth()) {
            Text("이런 날이면", color = KColors.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Text("다음 목표", color = KColors.Muted, fontSize = 11.sp)
        }
        ExampleRow("10회를 다 채운 첫날", speed.exampleFirst())
        ExampleRow("10회를 다 채운 날이 2번 이어진 때", speed.exampleSecond())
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

private fun ProgressionSpeed.label() = when (this) {
    ProgressionSpeed.SLOW -> "천천히"
    ProgressionSpeed.NORMAL -> "보통"
    ProgressionSpeed.FAST -> "빠르게"
}

private fun ProgressionSpeed.description() = when (this) {
    ProgressionSpeed.SLOW -> "목표 횟수를 다 채운 날이 3번 이어지면 무게를 올립니다."
    ProgressionSpeed.NORMAL -> "목표 횟수를 다 채운 날이 2번 이어지면 무게를 올립니다."
    ProgressionSpeed.FAST -> "목표 횟수를 다 채운 날, 바로 무게를 올립니다."
}

private fun ProgressionSpeed.exampleFirst() = if (this == ProgressionSpeed.FAST) "85kg 6회" else "80kg 10회"
private fun ProgressionSpeed.exampleSecond() = if (this == ProgressionSpeed.SLOW) "80kg 10회" else "85kg 6회"
