package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyungmin.watchcoach.phone.R

/** The fatigue card's title: the colours are a calculation, not a measurement, and here is which way they run. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FatigueHeading(title: String) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = KColors.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, style = hyphenatedStyle(), modifier = Modifier.alignByBaseline())
            Text(stringResource(R.string.stats_fatigue_estimate), color = KColors.Muted, fontSize = 12.sp, modifier = Modifier.alignByBaseline())
        }
        Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.stats_fatigue_low), color = KColors.Muted, fontSize = 11.sp)
            // The three tones of the body itself: its least, middle and fullest paint.
            listOf(.2f, .6f, 1f).forEach { level ->
                Box(Modifier.size(12.dp).background(lerp(Color(0xFFECEEF0), Color(0xFF12B9C8), level), RoundedCornerShape(2.dp)))
            }
            Text(stringResource(R.string.stats_fatigue_high), color = KColors.Muted, fontSize = 11.sp)
        }
    }
}
