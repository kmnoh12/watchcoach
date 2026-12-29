package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.ui.res.stringResource
import dev.kyungmin.watchcoach.phone.R
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyungmin.watchcoach.phone.*
import java.time.LocalDate

@Composable
internal fun ProfileEditor(profile: WorkoutProfile, onDismiss: () -> Unit,
    extraContent: @Composable () -> Unit = {}, save: (WorkoutProfile) -> Unit) {
    val context = LocalContext.current
    val locale = LocaleFormat.activeLocale(context)
    val measurements = rememberProfileMeasurements(locale, profile)
    val pounds = measurements.pounds
    var age by rememberSaveable { mutableStateOf(profile.ageYears?.toString().orEmpty()) }
    var energy by rememberSaveable { mutableStateOf(profile.calorieBasis.isNotBlank()) }
    var height by rememberSaveable(pounds) { mutableStateOf(measurements.heightText(profile.heightCm)) }
    var inches by rememberSaveable(pounds) { mutableStateOf(measurements.inchText(profile.heightCm)) }
    var weight by rememberSaveable(pounds) { mutableStateOf(measurements.weightText(profile.weightKg)) }
    var measured by rememberSaveable { mutableStateOf(profile.weightMeasuredOn.ifBlank { LocalDate.now().toString() }) }
    var fat by rememberSaveable { mutableStateOf(LocaleFormat.localizeDecimalString(profile.bodyFatPercent?.toString().orEmpty(), locale)) }
    var gender by rememberSaveable { mutableStateOf(profile.gender) }
    var muscle by rememberSaveable(pounds) { mutableStateOf(measurements.muscleText(profile.skeletalMuscleKg)) }
    var experience by rememberSaveable { mutableStateOf(profile.experience) }
    var error by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize().background(KColors.Bg).centeredContent().safeDrawingPadding().imePadding().padding(20.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = tapAction(onDismiss)) { KIcon(KIcon.Back, KColors.White) }
            FitText(stringResource(R.string.profile_title), KColors.White, 25.sp, modifier = Modifier.weight(1f))
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ProfileField(stringResource(R.string.profile_age), age, true) { age = it }
            Text(stringResource(R.string.profile_sex), color = KColors.Soft, fontSize = 13.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("MALE" to stringResource(R.string.profile_male), "FEMALE" to stringResource(R.string.profile_female)).forEach { (value, label) ->
                    ProfileChoice(label, gender == value, Modifier.weight(1f)) { gender = if (gender == value) "" else value }
                }
            }
            Text(stringResource(R.string.profile_experience), color = KColors.Soft, fontSize = 13.sp)
            listOf("NEW" to R.string.profile_level_new, "NOVICE" to R.string.profile_level_novice,
                "INTERMEDIATE" to R.string.profile_level_intermediate, "ADVANCED" to R.string.profile_level_advanced)
                .chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        pair.forEach { (value, label) ->
                            ProfileChoice(stringResource(label), experience == value, Modifier.weight(1f)) {
                                experience = if (experience == value) "" else value
                            }
                        }
                    }
                }
            // Text typed before the choices existed stays visible and editable.
            if (experience.isNotBlank() && ExerciseDefaults.TrainingLevel.entries.none { it.name == experience })
                ProfileField(stringResource(R.string.profile_experience), experience) { experience = it }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(energy, onCheckedChange = tapValueChange { energy = it })
                    Text(stringResource(R.string.profile_energy), color = KColors.Soft, fontSize = 13.sp)
                }
            if (pounds) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProfileField(stringResource(R.string.profile_height_ft), height, true, Modifier.weight(1f),
                        KeyboardType.Number, ImeAction.Next) { height = it }
                    ProfileField(stringResource(R.string.profile_height_in), inches, true, Modifier.weight(1f),
                        KeyboardType.Number, ImeAction.Next) { inches = it }
                }
            } else {
                ProfileField(stringResource(R.string.profile_height), height, true) { height = it }
            }
            val next = if (pounds) ImeAction.Next else ImeAction.Default
            ProfileField(stringResource(measurements.weightLabel), weight, true, imeAction = next) { weight = it }
            ProfileField(stringResource(R.string.profile_weigh_date), measured, imeAction = next) { measured = it }
            ProfileField(stringResource(R.string.profile_fat), fat, true, imeAction = next) { fat = it }
            ProfileField(stringResource(measurements.muscleLabel), muscle, true,
                imeAction = if (pounds) ImeAction.Done else ImeAction.Default) { muscle = it }
                extraContent()
            if (!pounds && error.isNotBlank()) Text(error, color = KColors.Red, fontSize = 13.sp)
        }
        if (pounds && error.isNotBlank()) Text(error, color = KColors.Red, fontSize = 13.sp,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = tapAction(onDismiss)) { FitText(stringResource(R.string.action_cancel), KColors.Accent, 14.sp) }
            TextButton(onClick = tapAction {
                try {
                    val heightCm = measurements.heightCm(height, inches, profile.heightCm)
                    val weightKg = measurements.weightKg(weight, profile.weightKg)
                    val muscleKg = measurements.muscleKg(muscle, profile.skeletalMuscleKg, weightKg)
                    val draft = measurements.updateProfile(profile, heightCm, weightKg, muscleKg).copy(
                        ageYears = if (age.isBlank()) null else age.trim().toInt(), calorieBasis = if (energy) "RESISTANCE_MULTIPLE_8_15" else "",
                        weightMeasuredOn = if (weight.isBlank()) "" else measured.trim(), bodyFatPercent = parseProfileDecimal(fat),
                        experience = experience.trim(), gender = gender)
                    save(draft)
                } catch (invalid: ProfileMeasurementError) { error = context.getString(invalid.messageId)
                } catch (_: Exception) { error = context.getString(R.string.profile_invalid) }
            }) { FitText(stringResource(R.string.action_save), KColors.Accent, 14.sp) }
        }
    }
}

@Composable
private fun ProfileChoice(label: String, chosen: Boolean, modifier: Modifier, choose: () -> Unit) {
    OutlinedButton(onClick = tapAction(choose), modifier = modifier, shape = KShape.Control,
        // Four longer words need the room the default side padding takes.
        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 8.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (chosen && !KTheme.palette.isDark) KColors.Chosen else androidx.compose.ui.graphics.Color.Transparent),
        border = androidx.compose.foundation.BorderStroke(1.dp, if (KTheme.palette.isDark) { if (chosen) KColors.Accent else KColors.Hairline }
            else if (chosen) KColors.Chosen else KColors.Faint)) {
        FitText(label, if (chosen) KColors.OnChosen else KColors.Soft, 12.sp)
    }
}

@Composable
private fun ProfileField(label: String, value: String, decimal: Boolean = false,
    modifier: Modifier = Modifier.fillMaxWidth(), keyboardType: KeyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Default, change: (String) -> Unit) {
    val singleLine = decimal || imeAction != ImeAction.Default
    OutlinedTextField(value = value, onValueChange = { if (it.length <= 2_000) change(it) },
        label = { FitText(label, LocalContentColor.current, LocalTextStyle.current.fontSize) },
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = KColors.White, unfocusedTextColor = KColors.White,
            focusedLabelColor = KColors.Accent, unfocusedLabelColor = KColors.Soft,
            focusedBorderColor = KColors.Accent, unfocusedBorderColor = KColors.Faint,
            cursorColor = KColors.Accent,
        ),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
        modifier = modifier, singleLine = singleLine, maxLines = if (singleLine) 1 else 4)
}
