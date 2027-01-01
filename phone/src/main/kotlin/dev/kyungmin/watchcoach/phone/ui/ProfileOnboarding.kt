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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyungmin.watchcoach.phone.*
import dev.kyungmin.watchcoach.phone.R

private const val STEPS = 4

/** Someone new starts from an average build, without body fat or muscle: few know theirs, and muscle sets the first weights. A profile that already holds a body fact is left alone. */
private fun WorkoutProfile.hasNoBodyFacts() = gender.isEmpty() && ageYears == null &&
    listOf(heightCm, weightKg, bodyFatPercent, skeletalMuscleKg).all { it == null }

/** First launch: four short questions instead of the settings form. Every answer stays optional. */
@Composable
internal fun ProfileOnboarding(profile: WorkoutProfile, watchSide: String?, onSkip: () -> Unit,
    onSplit: (RoutineSplit) -> Unit = {}, save: (WorkoutProfile, String?) -> Unit) {
    val context = LocalContext.current
    val locale = LocaleFormat.activeLocale(context)
    val measurements = rememberProfileMeasurements(locale, profile)
    val pounds = measurements.pounds
    val focus = LocalFocusManager.current
    val starting = profile.hasNoBodyFacts()
    var step by rememberSaveable { mutableStateOf(0) }
    var experience by rememberSaveable { mutableStateOf(profile.experience) }
    // Follows the experience answer until someone picks one themselves.
    var pickedSplit by rememberSaveable { mutableStateOf<RoutineSplit?>(null) }
    var gender by rememberSaveable { mutableStateOf(if (starting) "MALE" else profile.gender) }
    var side by rememberSaveable { mutableStateOf(watchSide.orEmpty()) }
    var weight by rememberSaveable(pounds) { mutableStateOf(
        if (starting) measurements.stepWeight("", female = false, 0.0) else measurements.weightText(profile.weightKg)) }
    var height by rememberSaveable(pounds) { mutableStateOf(
        if (!starting) measurements.heightText(profile.heightCm) else if (pounds) "5" else "174") }
    var inches by rememberSaveable(pounds) { mutableStateOf(
        if (starting && pounds) "9" else measurements.inchText(profile.heightCm)) }
    var age by rememberSaveable { mutableStateOf(if (starting) "25" else profile.ageYears?.toString().orEmpty()) }
    var fat by rememberSaveable { mutableStateOf(LocaleFormat.localizeDecimalString(profile.bodyFatPercent?.toString().orEmpty(), locale)) }
    var muscle by rememberSaveable(pounds) { mutableStateOf(measurements.muscleText(profile.skeletalMuscleKg)) }
    var error by rememberSaveable { mutableStateOf("") }

    fun go(next: Int) { focus.clearFocus(); error = ""; step = next }
    fun next() {
        if (pounds && step == 1) {
            try {
                measurements.heightCm(height, inches, profile.heightCm)
                measurements.weightKg(weight, profile.weightKg)
            } catch (invalid: ProfileMeasurementError) {
                error = context.getString(invalid.messageId)
                return
            }
        }
        go(step + 1)
    }
    fun finish(composition: Boolean) {
        try {
            val weightKg = measurements.weightKg(weight, profile.weightKg)
            val heightCm = measurements.heightCm(height, inches, profile.heightCm)
            val muscleKg = if (composition) measurements.muscleKg(muscle, profile.skeletalMuscleKg, weightKg)
                else profile.skeletalMuscleKg
            onSplit(pickedSplit ?: RoutineSplit.recommended(experience))
            save(measurements.updateProfile(profile, heightCm, weightKg, muscleKg).copy(
                experience = experience, gender = gender,
                ageYears = if (age.isBlank()) null else age.trim().toInt(),
                bodyFatPercent = if (composition) parseProfileDecimal(fat) else profile.bodyFatPercent,
            ), side.ifEmpty { null })
        } catch (invalid: ProfileMeasurementError) { error = context.getString(invalid.messageId)
        } catch (_: Exception) { error = context.getString(R.string.profile_invalid) }
    }
    BackHandler(step > 0) { go(step - 1) }

    Column(Modifier.fillMaxSize().background(KColors.Bg).centeredContent().safeDrawingPadding().imePadding()
        .padding(horizontal = 24.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            repeat(STEPS) { index ->
                Box(Modifier.padding(end = 6.dp).size(34.dp, 4.dp).clip(KShape.Control)
                    .background(if (index <= step) KColors.AccentFill else KColors.Hairline))
            }
            Spacer(Modifier.weight(1f))
            Box(Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).pressable(onClick = onSkip),
                contentAlignment = Alignment.CenterEnd) {
                FitText(stringResource(R.string.action_skip), KColors.Muted, 14.sp, maxLines = 1)
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            WordText(stringResource(when (step) { 0 -> R.string.onboarding_experience_title; 1 -> R.string.onboarding_body_title
                2 -> R.string.onboarding_split_title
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
                    ChoiceSegments(gender, listOf("MALE" to R.string.profile_male, "FEMALE" to R.string.profile_female)) { gender = it }
                    BigWeight(weight, measurements, { weight = it }) { delta ->
                        weight = measurements.stepWeight(weight, gender == "FEMALE", delta)
                    }
                    if (pounds) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                NumberTile(stringResource(R.string.profile_height_ft), height, Modifier.weight(1f),
                                    KeyboardType.Number, ImeAction.Next) { height = it }
                                NumberTile(stringResource(R.string.profile_height_in), inches, Modifier.weight(1f),
                                    KeyboardType.Number, ImeAction.Next) { inches = it }
                            }
                            NumberTile(stringResource(R.string.profile_age_short), age, Modifier.fillMaxWidth(),
                                KeyboardType.Number, ImeAction.Done) { age = it }
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            NumberTile(stringResource(R.string.profile_height), height, Modifier.weight(1f)) { height = it }
                            NumberTile(stringResource(R.string.profile_age_short), age, Modifier.weight(1f)) { age = it }
                        }
                    }
                    WordText(stringResource(R.string.profile_watch_wearing), color = KColors.Muted, fontSize = 13.sp,
                        modifier = Modifier.padding(top = 20.dp, bottom = 8.dp))
                    ChoiceSegments(side, listOf("LEFT" to R.string.wearing_left, "RIGHT" to R.string.wearing_right)) { side = it }
                }
                2 -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val chosen = pickedSplit ?: RoutineSplit.recommended(experience)
                    RoutineSplit.entries.forEach { split ->
                        LevelCard(DisplayLabels.splitTitle(context, split), DisplayLabels.splitPerWeek(context, split),
                            split == chosen) { pickedSplit = split }
                    }
                }
                else -> {
                    WordText(stringResource(R.string.onboarding_composition_note), color = KColors.Muted, fontSize = 14.sp,
                        modifier = Modifier.padding(bottom = 16.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        NumberTile(stringResource(R.string.profile_fat), fat, Modifier.fillMaxWidth(),
                            imeAction = if (pounds) ImeAction.Next else ImeAction.Default) { fat = it }
                        NumberTile(stringResource(measurements.muscleLabel), muscle, Modifier.fillMaxWidth(),
                            imeAction = if (pounds) ImeAction.Done else ImeAction.Default) { muscle = it }
                    }
                }
            }
            if (!pounds && error.isNotBlank()) WordText(error, color = KColors.Red, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
        }
        if (pounds && error.isNotBlank()) WordText(error, color = KColors.Red, fontSize = 13.sp,
            modifier = Modifier.padding(bottom = 8.dp).semantics { liveRegion = LiveRegionMode.Polite })
        WideButton(stringResource(if (step < STEPS - 1) R.string.onboarding_next else R.string.onboarding_make_routine),
            KColors.AccentFill, KColors.OnAccent, 54, onClick = { if (step < STEPS - 1) next() else finish(true) })
        // The same height on every step, so the main button never moves under the thumb.
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            if (step == STEPS - 1) Box(Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .pressable(onClick = { finish(false) }).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                WordText(stringResource(R.string.onboarding_just_start), color = KColors.Muted, fontSize = 14.sp)
            }
        }
    }
}

/** The same cards as the first-launch question, naming each split's days: this adds them to routines already there. */
@Composable
internal fun SplitSheet(choose: (RoutineSplit) -> Unit) {
    val context = LocalContext.current
    Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        WordText(stringResource(R.string.routine_add_split), color = KColors.White, fontSize = 22.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(bottom = 4.dp))
        RoutineSplit.entries.forEach { split ->
            LevelCard(DisplayLabels.splitTitle(context, split), DisplayLabels.splitDays(context, split), chosen = false) { choose(split) }
        }
    }
}

@Composable
private fun LevelCard(title: String, note: String, chosen: Boolean, choose: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(KShape.Panel).background(if (chosen) KColors.AccentWash else KColors.SurfaceRaised)
        .then(if (chosen) Modifier.border(BorderStroke(1.5.dp, KColors.Accent), KShape.Panel) else Modifier)
        .pressable(onClick = choose).padding(horizontal = 16.dp, vertical = 14.dp)) {
        WordText(title, color = if (chosen) KColors.Accent else KColors.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        WordText(note, color = KColors.Muted, fontSize = 13.sp)
    }
}

@Composable
private fun ChoiceSegments(current: String, options: List<Pair<String, Int>>, choose: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(KShape.Panel).background(KColors.SurfaceRaised).padding(4.dp)) {
        options.forEach { (value, label) ->
            val chosen = current == value
            Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(KShape.Control).background(if (chosen) KColors.AccentFill else KColors.SurfaceRaised)
                .pressable(onClick = { choose(if (chosen) "" else value) }).padding(vertical = 11.dp),
                contentAlignment = Alignment.Center) {
                FitText(stringResource(label), if (chosen) KColors.OnAccent else KColors.Soft, 15.sp)
            }
        }
    }
}

@Composable
private fun BigWeight(value: String, measurements: ProfileMeasurements, change: (String) -> Unit, step: (Double) -> Unit) {
    val label = stringResource(measurements.weightLabel)
    Text(label, color = KColors.Muted, fontSize = 13.sp, textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 24.dp))
    Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        @Composable
        fun round(sign: String, delta: Double, label: String) = Box(Modifier.size(56.dp).clip(KShape.Panel).background(KColors.SurfaceRaised)
            .semantics { contentDescription = label }
            .pressable(onClick = { step(delta) }), contentAlignment = Alignment.Center) {
            Text(sign, color = KColors.White, fontSize = 26.sp)
        }
        round("−", -1.0, stringResource(R.string.profile_weight_decrease))
        BoxWithConstraints(Modifier.weight(1f)) {
            val style = TextStyle(color = KColors.White, fontSize = 60.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            val fontSize = measurementFontSize(value, maxWidth, style)
            val maxLength = if (measurements.pounds) 6 else 5
            BasicTextField(value, { if (it.length <= maxLength) change(it) },
                textStyle = style.copy(fontSize = fontSize),
                cursorBrush = SolidColor(KColors.Accent), singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal,
                    imeAction = if (measurements.pounds) ImeAction.Next else ImeAction.Default),
                modifier = Modifier.testTag("onboarding-weight").semantics { contentDescription = label },
                decorationBox = { field ->
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        if (value.isEmpty()) Text("—", color = KColors.Muted, fontSize = fontSize)
                        field()
                    }
                })
        }
        round("+", 1.0, stringResource(R.string.profile_weight_increase))
    }
}

@Composable
private fun NumberTile(label: String, value: String, modifier: Modifier, keyboardType: KeyboardType = KeyboardType.Decimal,
    imeAction: ImeAction = ImeAction.Default, change: (String) -> Unit) {
    BoxWithConstraints(modifier) {
        val inset = 14.dp
        val style = TextStyle(color = KColors.White, fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
        val fontSize = measurementFontSize(value, maxWidth - inset * 2, style)
        BasicTextField(value, { if (it.length <= 5) change(it) },
            textStyle = style.copy(fontSize = fontSize),
            cursorBrush = SolidColor(KColors.Accent), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            decorationBox = { field ->
                Column(Modifier.clip(KShape.Panel).background(KColors.SurfaceRaised).padding(horizontal = inset, vertical = 10.dp)) {
                    FitText(label, KColors.Muted, 12.sp)
                    Box {
                        if (value.isEmpty()) Text("—", color = KColors.Muted, fontSize = fontSize)
                        field()
                    }
                }
            })
    }
}

@Composable
private fun measurementFontSize(value: String, width: Dp, style: TextStyle): TextUnit {
    val textWidth = rememberTextMeasurer().measure(value.ifEmpty { "—" }, style, maxLines = 1, softWrap = false).size.width
    return with(LocalDensity.current) {
        val available = width.roundToPx().coerceAtLeast(1)
        if (textWidth > available) (style.fontSize.toPx() * available / textWidth).toSp() else style.fontSize
    }
}
