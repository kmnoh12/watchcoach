package dev.kyungmin.watchcoach.phone.ui

import dev.kyungmin.watchcoach.phone.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyungmin.watchcoach.phone.WorkoutPreparation

/** Per-exercise start posture. Unset means "모름": the app does not assume a posture. */
@Composable
internal fun WorkoutPostureScreen(answers: Map<String, String>, back: () -> Unit, onAnswer: (String, String) -> Unit) {
    MaterialTheme(colorScheme = kColorScheme(darkColorScheme(primary = KColors.Accent, onPrimary = KColors.OnAccent,
        background = KColors.Bg, surface = KColors.Surface, onSurface = KColors.White, outline = KColors.Hairline))) {
        Column(Modifier.fillMaxSize().background(KColors.Bg).centeredContent().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = tapAction(back)) { KIcon(KIcon.Back, KColors.White) }
                Text(stringResource(R.string.posture_title), color = KColors.White, fontSize = 28.sp, fontWeight = FontWeight.Medium,
                    lineHeight = if (dev.kyungmin.watchcoach.phone.DisplayLabels.isKorean(androidx.compose.ui.platform.LocalContext.current)) androidx.compose.ui.unit.TextUnit.Unspecified else 34.sp)
            }
            Text(stringResource(R.string.posture_hint),
                color = KColors.Muted, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            WorkoutPreparation.allQuestions().forEach { question ->
                Text(dev.kyungmin.watchcoach.phone.DisplayLabels.exerciseName(androidx.compose.ui.platform.LocalContext.current, question.exerciseId, question.title), color = KColors.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(when (question.exerciseId) {
                    "external_rotation" -> stringResource(R.string.posture_q_external_rotation)
                    "crossover_reverse_fly" -> stringResource(R.string.posture_q_reverse_fly)
                    "dumbbell_lateral_raise" -> stringResource(R.string.posture_q_lateral_raise)
                    else -> question.description
                }, color = KColors.Soft, fontSize = 13.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(question.expectedVariant to stringResource(R.string.posture_this), "OTHER" to stringResource(R.string.posture_other), "UNKNOWN" to stringResource(R.string.posture_unknown)).forEach { (value, label) ->
                        val chosen = (answers[question.exerciseId] ?: "UNKNOWN") == value
                        OutlinedButton(onClick = tapAction { onAnswer(question.exerciseId, value) },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                .testTag("posture:${question.exerciseId}:$value").semantics { selected = chosen },
                            shape = KShape.Control,
                            contentPadding = if (dev.kyungmin.watchcoach.phone.DisplayLabels.isKorean(androidx.compose.ui.platform.LocalContext.current)) androidx.compose.material3.ButtonDefaults.ContentPadding
                                else androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                            colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
                        containerColor = if (chosen && !KTheme.palette.isDark) KColors.Chosen else androidx.compose.ui.graphics.Color.Transparent),
                        border = BorderStroke(1.dp, if (KTheme.palette.isDark) { if (chosen) KColors.Accent else KColors.Hairline } else if (chosen) KColors.Chosen else KColors.Faint)) {
                            Text(label, color = if (chosen) KColors.OnChosen else KColors.White, fontSize = 13.sp)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}
