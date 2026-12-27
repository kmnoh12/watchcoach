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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyungmin.watchcoach.phone.*
import java.time.LocalDate

@Composable
internal fun ProfileEditor(profile: WorkoutProfile, onDismiss: () -> Unit,
    extraContent: @Composable () -> Unit = {}, firstRun: Boolean = false, save: (WorkoutProfile) -> Unit) {
    val context = LocalContext.current
    val locale = LocaleFormat.activeLocale(context)
    var age by rememberSaveable { mutableStateOf(profile.ageYears?.toString().orEmpty()) }
    var energy by rememberSaveable { mutableStateOf(profile.calorieBasis.isNotBlank()) }
    var height by rememberSaveable { mutableStateOf(LocaleFormat.localizeDecimalString(profile.heightCm?.toString().orEmpty(), locale)) }
    var weight by rememberSaveable { mutableStateOf(LocaleFormat.localizeDecimalString(profile.weightKg?.toString().orEmpty(), locale)) }
    var measured by rememberSaveable { mutableStateOf(profile.weightMeasuredOn.ifBlank { LocalDate.now().toString() }) }
    var fat by rememberSaveable { mutableStateOf(LocaleFormat.localizeDecimalString(profile.bodyFatPercent?.toString().orEmpty(), locale)) }
    var gender by rememberSaveable { mutableStateOf(profile.gender) }
    var muscle by rememberSaveable { mutableStateOf(LocaleFormat.localizeDecimalString(profile.skeletalMuscleKg?.toString().orEmpty(), locale)) }
    var goal by rememberSaveable { mutableStateOf(profile.goal) }
    var experience by rememberSaveable { mutableStateOf(profile.experience) }
    var constraints by rememberSaveable { mutableStateOf(profile.constraints) }
    var equipment by rememberSaveable { mutableStateOf(profile.equipment) }
    var error by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize().background(KColors.Bg).centeredContent().safeDrawingPadding().imePadding().padding(20.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (!firstRun) TextButton(onClick = tapAction(onDismiss)) { KIcon(KIcon.Back, KColors.White) }
            Text(stringResource(R.string.profile_title), color = KColors.White, fontSize = 25.sp)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!firstRun) Text(stringResource(R.string.profile_optional), color = KColors.Muted, fontSize = 13.sp)
            ProfileField(stringResource(if (firstRun) R.string.profile_age_short else R.string.profile_age), age, true) { age = it }
            Text(stringResource(R.string.profile_sex), color = KColors.Soft, fontSize = 13.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("" to stringResource(R.string.profile_unspecified), "MALE" to stringResource(R.string.profile_male), "FEMALE" to stringResource(R.string.profile_female), "OTHER" to stringResource(R.string.profile_other)).forEach { (value, label) ->
                    ProfileChoice(label, gender == value, Modifier.weight(1f)) { gender = value }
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
            if (!firstRun) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(energy, onCheckedChange = tapValueChange { energy = it })
                    Text(stringResource(R.string.profile_energy), color = KColors.Soft, fontSize = 13.sp)
                }
                Text(stringResource(R.string.profile_energy_note), color = KColors.Muted, fontSize = 12.sp)
            }
            ProfileField(stringResource(R.string.profile_height), height, true) { height = it }
            ProfileField(stringResource(R.string.profile_weight), weight, true) { weight = it }
            if (!firstRun) ProfileField(stringResource(R.string.profile_weigh_date), measured) { measured = it }
            ProfileField(stringResource(R.string.profile_fat), fat, true) { fat = it }
            ProfileField(stringResource(R.string.profile_muscle), muscle, true) { muscle = it }
            if (!firstRun) {
                extraContent()
                ProfileField(stringResource(R.string.profile_goal), goal) { goal = it }
                ProfileField(stringResource(R.string.profile_constraints), constraints) { constraints = it }
                ProfileField(stringResource(R.string.profile_equipment), equipment) { equipment = it }
            }
            if (error.isNotBlank()) Text(error, color = KColors.Red, fontSize = 13.sp)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = tapAction(onDismiss)) { FitText(stringResource(if (firstRun) R.string.action_skip else R.string.action_cancel), KColors.Accent, 14.sp) }
            TextButton(onClick = tapAction {
                try {
                    fun number(value: String) = value.trim().takeIf { it.isNotEmpty() }?.let { requireNotNull(LocaleFormat.parseDecimal(it)) }
                    val draft = profile.copy(ageYears = if (age.isBlank()) null else age.trim().toInt(), calorieBasis = if (energy) "RESISTANCE_MULTIPLE_8_15" else "", heightCm = number(height), weightKg = number(weight),
                        weightMeasuredOn = if (weight.isBlank()) "" else measured.trim(), bodyFatPercent = number(fat),
                        goal = goal.trim(), experience = experience.trim(), constraints = constraints.trim(), equipment = equipment.trim(),
                        gender = gender, skeletalMuscleKg = number(muscle))
                    save(draft)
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
private fun ProfileField(label: String, value: String, decimal: Boolean = false, change: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = { if (it.length <= 2_000) change(it) },
        label = { FitText(label, LocalContentColor.current, LocalTextStyle.current.fontSize) },
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = KColors.White, unfocusedTextColor = KColors.White,
            focusedLabelColor = KColors.Accent, unfocusedLabelColor = KColors.Soft,
            focusedBorderColor = KColors.Accent, unfocusedBorderColor = KColors.Faint,
            cursorColor = KColors.Accent,
        ),
        keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Text),
        modifier = Modifier.fillMaxWidth(), singleLine = decimal, maxLines = if (decimal) 1 else 4)
}
