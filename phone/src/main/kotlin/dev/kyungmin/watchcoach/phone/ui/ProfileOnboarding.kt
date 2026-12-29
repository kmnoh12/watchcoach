package dev.kyungmin.watchcoach.phone.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyungmin.watchcoach.phone.*
import dev.kyungmin.watchcoach.phone.R
import java.time.LocalDate

private const val STEPS = 3

/** First launch: three short questions instead of the settings form. Every answer stays optional. */
@Composable
internal fun ProfileOnboarding(profile: WorkoutProfile, onSkip: () -> Unit, save: (WorkoutProfile) -> Unit) {
    val context = LocalContext.current
    val locale = LocaleFormat.activeLocale(context)
    val focus = LocalFocusManager.current
    var step by rememberSaveable { mutableStateOf(0) }
    var experience by rememberSaveable { mutableStateOf(profile.experience) }
    var gender by rememberSaveable { mutableStateOf(profile.gender) }
    var weight by rememberSaveable { mutableStateOf(LocaleFormat.localizeDecimalString(profile.weightKg?.toString().orEmpty(), locale)) }
    var height by rememberSaveable { mutableStateOf("") }
    var age by rememberSaveable { mutableStateOf("") }
    var fat by rememberSaveable { mutableStateOf("") }
    var muscle by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf("") }

    fun go(next: Int) { focus.clearFocus(); error = ""; step = next }
    fun finish(composition: Boolean) {
        try {
            fun number(value: String) = value.trim().takeIf { it.isNotEmpty() }?.let { requireNotNull(LocaleFormat.parseDecimal(it)) }
            save(profile.copy(
                experience = experience, gender = gender,
                weightKg = number(weight), weightMeasuredOn = if (weight.isBlank()) "" else LocalDate.now().toString(),
                heightCm = number(height), ageYears = if (age.isBlank()) null else age.trim().toInt(),
                bodyFatPercent = if (composition) number(fat) else null,
                skeletalMuscleKg = if (composition) number(muscle) else null,
            ))
        } catch (_: Exception) { error = context.getString(R.string.profile_invalid) }
    }
    BackHandler(step > 0) { go(step - 1) }

    Column(Modifier.fillMaxSize().background(KColors.Bg).centeredContent().safeDrawingPadding().imePadding()
        .padding(horizontal = 24.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            repeat(STEPS) { index ->
                Box(Modifier.padding(end = 6.dp).size(34.dp, 4.dp).clip(KShape.Control)
                    .background(if (index <= step) KColors.AccentFill else KColors.Hairline))
            }
            Spacer(Modifier.weight(1f))
            FitText(stringResource(R.string.action_skip), KColors.Muted, 14.sp,
                modifier = Modifier.pressable(onClick = onSkip).padding(vertical = 10.dp), maxLines = 1)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Text(stringResource(when (step) { 0 -> R.string.onboarding_experience_title; 1 -> R.string.onboarding_body_title
                else -> R.string.onboarding_composition_title }),
                color = KColors.White, fontSize = 30.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold,
                style = hyphenatedStyle(),
                modifier = Modifier.padding(top = 24.dp, bottom = 24.dp))
            when (step) {
                0 -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(Triple("NEW", R.string.profile_level_new, R.string.onboarding_level_new_note),
                        Triple("NOVICE", R.string.profile_level_novice, R.string.onboarding_level_novice_note),
                        Triple("INTERMEDIATE", R.string.profile_level_intermediate, R.string.onboarding_level_intermediate_note),
                        Triple("ADVANCED", R.string.profile_level_advanced, R.string.onboarding_level_advanced_note))
                        .forEach { (value, title, note) ->
                            LevelCard(stringResource(title), stringResource(note), experience == value) {
                                experience = if (experience == value) "" else value
                            }
                        }
                }
                1 -> {
                    GenderSegments(gender) { gender = it }
                    BigWeight(weight, { weight = it }) { delta ->
                        val start = if (gender == "FEMALE") 55.0 else 70.0
                        val next = LocaleFormat.parseDecimal(weight)?.let { (it + delta).coerceIn(20.0, 300.0) } ?: start
                        weight = LocaleFormat.localizeDecimalString(
                            if (next % 1.0 == 0.0) next.toInt().toString() else next.toString(), locale)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NumberTile(stringResource(R.string.profile_height), height, Modifier.weight(1f)) { height = it }
                        NumberTile(stringResource(R.string.profile_age_short), age, Modifier.weight(1f)) { age = it }
                    }
                }
                else -> {
                    Text(stringResource(R.string.onboarding_composition_note), color = KColors.Muted, fontSize = 14.sp,
                        modifier = Modifier.padding(bottom = 16.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        NumberTile(stringResource(R.string.profile_fat), fat, Modifier.fillMaxWidth()) { fat = it }
                        NumberTile(stringResource(R.string.profile_muscle), muscle, Modifier.fillMaxWidth()) { muscle = it }
                    }
                }
            }
            if (error.isNotBlank()) Text(error, color = KColors.Red, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
        }
        WideButton(stringResource(if (step < STEPS - 1) R.string.onboarding_next else R.string.onboarding_make_routine),
            KColors.AccentFill, KColors.OnAccent, 54, onClick = { if (step < STEPS - 1) go(step + 1) else finish(true) })
        // The same height on every step, so the main button never moves under the thumb.
        Box(Modifier.fillMaxWidth().heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
            if (step == STEPS - 1) Text(stringResource(R.string.onboarding_just_start), color = KColors.Muted, fontSize = 14.sp,
                modifier = Modifier.pressable(onClick = { finish(false) }).padding(vertical = 12.dp))
        }
    }
}

@Composable
private fun LevelCard(title: String, note: String, chosen: Boolean, choose: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(KShape.Panel).background(if (chosen) KColors.AccentWash else KColors.SurfaceRaised)
        .then(if (chosen) Modifier.border(BorderStroke(1.5.dp, KColors.Accent), KShape.Panel) else Modifier)
        .pressable(onClick = choose).padding(horizontal = 16.dp, vertical = 14.dp)) {
        Text(title, color = if (chosen) KColors.Accent else KColors.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Text(note, color = KColors.Muted, fontSize = 13.sp)
    }
}

@Composable
private fun GenderSegments(gender: String, choose: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(KShape.Panel).background(KColors.SurfaceRaised).padding(4.dp)) {
        listOf("MALE" to R.string.profile_male, "FEMALE" to R.string.profile_female)
            .forEach { (value, label) ->
                val chosen = gender == value
                Box(Modifier.weight(1f).clip(KShape.Control).background(if (chosen) KColors.AccentFill else KColors.SurfaceRaised)
                    .pressable(onClick = { choose(if (chosen) "" else value) }).padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center) {
                    FitText(stringResource(label), if (chosen) KColors.OnAccent else KColors.Soft, 15.sp)
                }
            }
    }
}

@Composable
private fun BigWeight(value: String, change: (String) -> Unit, step: (Double) -> Unit) {
    val label = stringResource(R.string.profile_weight)
    Text(label, color = KColors.Muted, fontSize = 13.sp, textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 24.dp))
    Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        @Composable
        fun round(sign: String, delta: Double) = Box(Modifier.size(56.dp).clip(KShape.Panel).background(KColors.SurfaceRaised)
            .pressable(onClick = { step(delta) }), contentAlignment = Alignment.Center) {
            Text(sign, color = KColors.White, fontSize = 26.sp)
        }
        round("−", -1.0)
        BasicTextField(value, { if (it.length <= 5) change(it) },
            textStyle = TextStyle(color = KColors.White, fontSize = 60.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
            cursorBrush = SolidColor(KColors.Accent), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.weight(1f).testTag("onboarding-weight"),
            decorationBox = { field ->
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (value.isEmpty()) Text("—", color = KColors.Faint, fontSize = 60.sp)
                    field()
                }
            })
        round("+", 1.0)
    }
}

@Composable
private fun NumberTile(label: String, value: String, modifier: Modifier, change: (String) -> Unit) {
    BasicTextField(value, { if (it.length <= 5) change(it) },
        textStyle = TextStyle(color = KColors.White, fontSize = 28.sp, fontWeight = FontWeight.SemiBold),
        cursorBrush = SolidColor(KColors.Accent), singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier,
        decorationBox = { field ->
            Column(Modifier.clip(KShape.Panel).background(KColors.SurfaceRaised).padding(horizontal = 14.dp, vertical = 10.dp)) {
                FitText(label, KColors.Muted, 12.sp)
                Box {
                    if (value.isEmpty()) Text("—", color = KColors.Faint, fontSize = 28.sp)
                    field()
                }
            }
        })
}
