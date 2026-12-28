package dev.kyungmin.watchcoach.phone.ui

import dev.kyungmin.watchcoach.phone.metrics
import dev.kyungmin.watchcoach.phone.stepText

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyungmin.watchcoach.phone.DisplayLabels
import dev.kyungmin.watchcoach.phone.R

/** Today's worked muscles on the body, then the growth lines; either part is left out when there is nothing to show.
 * The shared picture takes the body only. */
@Composable
internal fun ResultBody(data: ResultPresentation, growth: Boolean = true) {
    Column(Modifier.fillMaxWidth()) {
        data.cardio?.let { record ->
            val context = LocalContext.current
            Column(Modifier.fillMaxWidth().kPanel(KShape.Panel).padding(horizontal = 16.dp)) {
                val metrics = record.settings.metrics(context)
                if (metrics.isNotEmpty()) MetricGrid(metrics.map { (label, value) -> value to label })
                else Spacer(Modifier.height(16.dp))
                record.stepText(context)?.let {
                    Text(it, color = ResultBone, fontSize = 18.sp, modifier = Modifier.padding(bottom = 16.dp))
                }
            }
        }
        if (data.muscleLevels.isNotEmpty()) BodyMapCard(data.muscleLevels)
        if (growth && data.muscleLines.isNotEmpty()) MuscleProgressCard(data)
    }
}

/** The small button in the result header that opens the camera (the old large photo card). Where large text leaves no
 * room for the date beside it, only the camera shows; it keeps its spoken name. */
@Composable
internal fun ResultPhotoButton(modifier: Modifier, action: () -> Unit) {
    val ink = ResultBone
    val label = stringResource(R.string.result_photo_button)
    val iconOnly = LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale < 250f
    Row(modifier.clip(RoundedCornerShape(ResultCameraRadius.dp)).background(ResultRaised).tapClickable(action)
        .heightIn(min = 40.dp).padding(horizontal = 11.dp, vertical = 7.dp).semantics { if (iconOnly) contentDescription = label },
        verticalAlignment = Alignment.CenterVertically) {
        CameraGlyph(ink)
        if (!iconOnly) {
            Spacer(Modifier.width(7.dp))
            Text(label, color = ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun CameraGlyph(color: Color) {
    Canvas(Modifier.size(17.dp, 14.dp)) {
        val u = size.width / 17f
        val stroke = Stroke(1.5f * u)
        drawRoundRect(color, Offset(.75f * u, 3f * u), Size(15.5f * u, 10.25f * u), CornerRadius(2f * u), style = stroke)
        drawCircle(color, 2.6f * u, Offset(8.5f * u, 8.1f * u), style = stroke)
        drawLine(color, Offset(5f * u, 3f * u), Offset(6.3f * u, .9f * u), 1.5f * u)
        drawLine(color, Offset(6.3f * u, .9f * u), Offset(10.7f * u, .9f * u), 1.5f * u)
        drawLine(color, Offset(10.7f * u, .9f * u), Offset(12f * u, 3f * u), 1.5f * u)
    }
}

/** The shared picture, 9:16: date, name, the three numbers and the body. It follows the app's theme. */
@Composable
internal fun ResultSharePicture(data: ResultPresentation, modifier: Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().heightIn(min = maxWidth * (16f / 9f)).background(KColors.Bg).padding(horizontal = 22.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text(data.date, color = ResultMuted, fontSize = 12.sp)
                Text(DisplayLabels.title(LocalContext.current, data.title), color = ResultBone, fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(22.dp))
                ResultHeadlineStats(data)
                Spacer(Modifier.height(8.dp))
                ResultBody(data, growth = false)
                data.exercises.firstOrNull { e -> e.sets.any { it.record } }?.let { record ->
                    Column(Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(KTheme.palette.accentCard).padding(11.dp, 9.dp)) {
                        Text(stringResource(R.string.result_pr), color = ResultMint, fontSize = 12.sp)
                        Text("${record.name} ${record.sets.first { it.record }.today}", color = ResultBone, fontSize = 14.sp)
                    }
                }
            }
            Text(stringResource(R.string.app_name), color = ResultMuted, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 16.dp))
        }
    }
}
