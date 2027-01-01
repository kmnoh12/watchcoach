package dev.kyungmin.watchcoach.phone.ui

import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.kyungmin.watchcoach.phone.R

class ExerciseInfoUi(
    val name: String,
    val muscles: String,
    val description: String,
    val myRecord: List<Pair<String, String>>,
    val stats: List<Pair<String, String>>,
    val analysisNote: String,
)

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ExerciseInfoScreen(
    info: ExerciseInfoUi,
    back: () -> Unit,
    /** The other exercises of the row this was opened from: name, whether it is the one shown, and the tap that shows it. */
    variants: List<Triple<String, Boolean, () -> Unit>> = emptyList(),
    favorite: Pair<Boolean, () -> Unit>? = null,
    animation: (heightDp: Int) -> View,
) {
    var tab by remember { mutableStateOf(0) }
    Column(Modifier.fillMaxSize().background(KColors.Bg).centeredContent().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 58.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(54.dp, 58.dp).pressable(back), contentAlignment = Alignment.Center) {
                KIcon(KIcon.Back, KColors.White, size = 28.dp)
            }
            WordText(info.name, color = KColors.White, fontSize = 18.sp, fontWeight = FontWeight.Medium, style = hyphenatedStyle(), modifier = Modifier.weight(1f))
            favorite?.let { (on, toggle) -> FavoriteHeart(on, toggle) }
        }
        if (variants.size > 1) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            variants.forEach { (name, on, show) ->
                val place = remember { BringIntoViewRequester() }
                if (on) LaunchedEffect(Unit) { place.bringIntoView() }
                Text(name, color = if (on) KColors.Accent else KColors.Muted, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                    modifier = Modifier.bringIntoViewRequester(place).pressable(show).semantics { selected = on }.padding(horizontal = 10.dp, vertical = 12.dp))
            }
        }
        Spacer(Modifier.height(6.dp))
        AndroidView(factory = { animation(220) }, modifier = Modifier.fillMaxWidth().height(220.dp))
        Spacer(Modifier.height(6.dp))
        WordText(info.name, color = KColors.White, fontSize = 20.sp, fontWeight = FontWeight.Medium, style = hyphenatedStyle())
        Spacer(Modifier.height(2.dp))
        WordText(info.muscles, color = KColors.Muted, fontSize = 13.sp)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth()) {
            listOf(R.string.ex_info_tab_desc, R.string.ex_info_tab_record, R.string.ex_info_tab_stats).forEachIndexed { index, titleRes ->
                val color by animateColorAsState(if (index == tab) KColors.Accent else KColors.White, Motion.ui(), label = "infoTab")
                FitText(
                    stringResource(titleRes), color = color, fontSize = 14.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, maxLines = 2,
                    modifier = Modifier.weight(1f).pressable { tab = index }.padding(vertical = 12.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        AnimatedContent(
            targetState = tab,
            transitionSpec = { fadeIn(Motion.ui()) togetherWith fadeOut(Motion.ui()) },
            label = "infoContent",
        ) { selected ->
            Column {
                when (selected) {
                    0 -> InfoText(info.description)
                    1 -> {
                        info.myRecord.forEachIndexed { i, (title, body) ->
                            if (i > 0) Spacer(Modifier.height(22.dp))
                            Text(title, color = KColors.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                            Spacer(Modifier.height(8.dp))
                            InfoText(body)
                        }
                    }
                    else -> {
                        MetricGrid(info.stats)
                        if (info.analysisNote.isNotBlank()) {
                            Spacer(Modifier.height(20.dp))
                            Text(stringResource(R.string.ex_info_analysis_note), color = KColors.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                            Spacer(Modifier.height(8.dp))
                            InfoText(info.analysisNote)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoText(text: String) {
    WordText(text, color = KColors.Soft, fontSize = 14.sp, lineHeight = 21.sp)
}

class RecordSetUi(val index: Int, val reps: Int, val completed: Boolean)

class ExerciseRecordUi(
    val name: String,
    val muscles: String,
    val targetTotal: Int,
    val performed: Int,
    val sets: List<RecordSetUi>,
    val restSeconds: Int,
    val recent: List<RecentLogUi>,
    val best: List<Pair<String, String>>,
    val hold: Boolean = false,
)

class RecentLogUi(val date: String, val lines: String)

@Composable
fun ExerciseRecordScreen(record: ExerciseRecordUi, back: () -> Unit, openInfo: () -> Unit, animation: (heightDp: Int) -> View) {
    val scroll = rememberScrollState()
    val progress = (scroll.value / 420f / androidx.compose.ui.platform.LocalDensity.current.density).coerceIn(0f, 1f)
    val animationHeight = lerp(320.dp, 96.dp, progress)
    Column(Modifier.fillMaxSize().background(KColors.Bg).centeredContent().verticalScroll(scroll).padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 34.dp)) {
        Row(Modifier.fillMaxWidth().height(58.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(54.dp, 58.dp).pressable(back), contentAlignment = Alignment.Center) {
                KIcon(KIcon.Back, KColors.White, size = 28.dp)
            }
            Spacer(Modifier.weight(1f))
            Box(Modifier.size(54.dp, 58.dp), contentAlignment = Alignment.Center) {
                KIcon(KIcon.Dots, KColors.Muted, size = 24.dp)
            }
        }
        Spacer(Modifier.height(8.dp))
        AndroidView(factory = { animation(320) }, modifier = Modifier.fillMaxWidth().height(animationHeight))
        Spacer(Modifier.height(24.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            WordText(record.name, color = KColors.White, fontSize = 25.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Box(Modifier.size(54.dp, 58.dp).pressable(openInfo), contentAlignment = Alignment.Center) {
                KIcon(KIcon.Info, KColors.Muted, size = 24.dp)
            }
        }
        Spacer(Modifier.height(6.dp))
        WordText(record.muscles, color = KColors.Muted, fontSize = 14.sp)
        Spacer(Modifier.height(12.dp))
        Row {
            Text(
                stringResource(if (record.hold) R.string.ex_record_target_sec else R.string.ex_record_target_reps, record.targetTotal),
                color = KColors.Accent, fontSize = 18.sp, fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.width(22.dp))
            Text(
                if (record.hold) stringResource(R.string.unit_sec_format, record.performed) else countLabel(R.plurals.count_reps, record.performed),
                color = KColors.Muted, fontSize = 18.sp, fontWeight = FontWeight.Medium,
            )
        }
        Spacer(Modifier.height(22.dp))
        Row(verticalAlignment = Alignment.CenterVertically) { KIcon(KIcon.Forward, KColors.Muted, size = 18.dp); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.label_memo), color = KColors.White, fontSize = 17.sp, fontWeight = FontWeight.Medium) }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) { KIcon(KIcon.Forward, KColors.Muted, size = 18.dp); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.label_record), color = KColors.White, fontSize = 17.sp, fontWeight = FontWeight.Medium) }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth().height(42.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.col_set), color = KColors.Muted, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Text(stringResource(if (record.hold) R.string.col_time else R.string.col_reps), color = KColors.Muted, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.col_done), color = KColors.Muted, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Box(Modifier.width(42.dp), contentAlignment = Alignment.Center) { KIcon(KIcon.Dots, KColors.Muted, size = 20.dp) }
        }
        record.sets.forEach { set ->
            Row(Modifier.fillMaxWidth().height(58.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${set.index + 1}", color = KColors.White, fontSize = 16.sp, modifier = Modifier.weight(1f))
                Text(if (record.hold) dev.kyungmin.watchcoach.core.HoldExercise.time(set.reps) else "${set.reps}", color = KColors.White, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                Box(Modifier.weight(1f)) { if (set.completed) KIcon(KIcon.Check, KColors.Accent, size = 20.dp) }
                Box(Modifier.width(42.dp), contentAlignment = Alignment.Center) { KIcon(KIcon.Dots, KColors.Muted, size = 20.dp) }
            }
        }
        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth().height(54.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) { KIcon(KIcon.Plus, KColors.Accent, size = 18.dp); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.action_add_set), color = KColors.Accent, fontSize = 16.sp, fontWeight = FontWeight.Medium) }
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) { KIcon(KIcon.Minus, KColors.Soft, size = 18.dp); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.action_remove_set), color = KColors.Soft, fontSize = 16.sp, fontWeight = FontWeight.Medium) }
        }
        Spacer(Modifier.height(28.dp))
        Text(stringResource(R.string.ex_record_current), color = KColors.White, fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(12.dp))
        val repCount = countLabel(R.plurals.count_reps, record.performed)
        MetricGrid(if (record.hold) listOf(
            dev.kyungmin.watchcoach.core.HoldExercise.time(record.performed) to stringResource(R.string.ex_record_total_time),
            dev.kyungmin.watchcoach.core.HoldExercise.time(record.targetTotal) to stringResource(R.string.ex_record_target_time),
        ) else listOf(
            repCount to stringResource(R.string.ex_record_max_reps),
            repCount to stringResource(R.string.ex_record_total_reps),
        ))
        if (record.recent.isNotEmpty()) {
            Spacer(Modifier.height(28.dp))
            Text(stringResource(R.string.ex_record_recent), color = KColors.White, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                record.recent.forEach { log ->
                    Column(Modifier.width(190.dp).clip(KShape.Control).background(KColors.Surface).padding(14.dp, 12.dp)) {
                        Text(log.date, color = KColors.Accent, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(8.dp))
                        Text(log.lines, color = KColors.White, fontSize = 14.sp, lineHeight = 20.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                }
            }
        }
        if (record.best.isNotEmpty()) {
            Spacer(Modifier.height(28.dp))
            SectionCard(stringResource(R.string.ex_record_best), record.best)
        }
        Spacer(Modifier.height(26.dp))
        Text(stringResource(R.string.label_rest_time), color = KColors.Accent, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Text(stringResource(R.string.unit_sec_format, record.restSeconds), color = KColors.White, fontSize = 32.sp, fontWeight = FontWeight.Medium)
    }
}
