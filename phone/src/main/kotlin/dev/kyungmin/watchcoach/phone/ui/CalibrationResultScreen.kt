package dev.kyungmin.watchcoach.phone.ui

import dev.kyungmin.watchcoach.phone.labCore
import dev.kyungmin.watchcoach.phone.lab
import android.net.Uri
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay

/** Times share the reference video's presentation clock. Markers remain proposals, never labels. */
data class CapturePlaybackUi(
    val id: String, val name: String, val videoPath: String?, val endMs: Int,
    /** (video ms, signal value) pairs of the graph; what the value means is [graphTitle]. */
    val heights: List<Pair<Int, Float>>, val intervals: List<Pair<Int, Int>>,
    val confirmedCount: Int? = null, val watchCount: Int? = null, val message: String = "", val diagnostics: String = "",
    val graphTitle: String = lab("영상 속 손목 높이", "Wrist height in video"),
    /** Windows where the video and the watch disagree; empty when they agree or the watch log cannot be aligned. */
    val mismatches: List<MismatchRowUi> = emptyList(), val watchSpansKnown: Boolean = false,
    /** The watch's last rep is slow and gentle compared with the set, like a glance at the watch. Informational only. */
    val trailingSuspect: Boolean = false,
)

/** [answer] is the user's reply to "did you really do a rep here?"; null until they tap. */
data class MismatchRowUi(val startMs: Int, val endMs: Int, val videoOnly: Boolean, val answer: Boolean? = null)

/** One saved capture in the list: [meta] is the date and the confirmation state. */
data class CaptureRowUi(val id: String, val name: String, val meta: String)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CalibrationResultScreen(
    clip: CapturePlaybackUi?, clips: List<CaptureRowUi>, busy: Boolean,
    select: (String) -> Unit, answer: (Int) -> Unit, back: () -> Unit, research: () -> Unit,
    loading: Boolean = false, error: String? = null, retry: () -> Unit = {},
    deleteClips: (Set<String>) -> Unit = {}, deleteClip: () -> Unit = {}, notice: String? = null,
    answerMismatch: (startMs: Int, endMs: Int, videoOnly: Boolean, realRep: Boolean) -> Unit = { _, _, _, _ -> },
) {
    var researchVisible by remember { mutableStateOf(false) }
    var other by remember(clip?.id) { mutableStateOf(false) }
    var number by remember(clip?.id) { mutableStateOf("") }
    var playbackMs by remember(clip?.id) { mutableIntStateOf(0) }
    var selecting by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    // Rows that disappear (deleted elsewhere) must not stay selected.
    LaunchedEffect(clips) { picked = picked.intersect(clips.map { it.id }.toSet()) }
    BackHandler(selecting) { selecting = false; picked = emptySet() }

    Column(Modifier.fillMaxSize().background(KColors.Bg).centeredContent().safeDrawingPadding()) {
        when {
            clip != null -> TopBar(clip.name, back, onTitleLongPress = { researchVisible = !researchVisible }) {
                Box(Modifier.size(48.dp).pressable { confirmDelete = true }.semantics { contentDescription = lab("삭제", "Delete") }, contentAlignment = Alignment.Center) {
                    KIcon(KIcon.Trash, if (busy) KColors.Faint else KColors.Soft, size = 24.dp)
                }
            }
            selecting -> SelectionBar(picked.size, allSelected = clips.isNotEmpty() && picked.size == clips.size,
                toggleAll = { picked = if (picked.size == clips.size) emptySet() else clips.map { it.id }.toSet() },
                cancel = { selecting = false; picked = emptySet() })
            else -> TopBar(lab("저장한 촬영", "Saved recordings"), back, onTitleLongPress = { researchVisible = !researchVisible })
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = if (selecting) 96.dp else 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (notice != null) Text(labCore(notice), color = KColors.Accent, fontSize = 14.sp)
                if (loading) Text(lab("촬영 자료를 불러오는 중…", "Loading recordings…"), color = KColors.Soft)
                if (error != null) {
                    Text(labCore(error), color = KColors.Red)
                    ResultAction(lab("다시 불러오기", "Reload"), enabled = !loading && !busy, action = retry)
                }
                if (clip == null) {
                    if (clips.isEmpty() && !loading && error == null) Text(lab("아직 촬영 자료가 없습니다.", "No recordings yet."), color = KColors.Soft)
                    clips.forEachIndexed { index, row ->
                        if (index > 0) Box(Modifier.fillMaxWidth().height(.5.dp).background(KColors.Hairline))
                        CaptureRow(row, selecting, row.id in picked,
                            click = { if (selecting) picked = if (row.id in picked) picked - row.id else picked + row.id else select(row.id) },
                            longClick = { if (!selecting) { selecting = true; picked = setOf(row.id) } })
                    }
                } else {
                    ClipDetail(clip, busy, other, number, { other = it }, { number = it }, answer, research, playbackMs, answerMismatch) { playbackMs = it }
                }
                if (researchVisible) {
                    clip?.diagnostics?.takeIf { it.isNotBlank() }?.let { Text(labCore(it), color = KColors.Soft, fontSize = 12.sp) }
                    ResultAction(lab("연구 모드 · 상세 확인", "Research mode · details"), action = research)
                }
            }
            if (selecting && clip == null) Box(Modifier.align(Alignment.BottomCenter).padding(16.dp).fillMaxWidth()
                .clip(KShape.Panel).background(KColors.SurfaceRaised)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).pressable(enabled = picked.isNotEmpty()) { confirmDelete = true },
                    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    val tint = if (picked.isEmpty()) KColors.Faint else KColors.Red
                    KIcon(KIcon.Trash, tint, size = 22.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(if (picked.isEmpty()) lab("삭제", "Delete") else lab("삭제 · ${picked.size}개", "Delete · ${picked.size}"), color = tint, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
    if (confirmDelete) {
        val count = if (clip != null) 1 else picked.size
        Dialog(onDismissRequest = { confirmDelete = false }) {
            Column(Modifier.fillMaxWidth().clip(KShape.Panel).background(KColors.SurfaceRaised).padding(24.dp)) {
                ConfirmDialog(if (count == 1) lab("이 촬영을 삭제할까요?", "Delete this recording?") else lab("${count}개 촬영을 삭제할까요?", "Delete ${count} recordings?"),
                    lab("영상과 확인한 횟수가 함께 삭제되고 되돌릴 수 없습니다.", "The video and confirmed count are deleted and can't be restored."), lab("취소", "Cancel"), lab("삭제", "Delete"), { confirmDelete = false }) {
                    if (clip != null) deleteClip() else { deleteClips(picked); selecting = false; picked = emptySet() }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TopBar(title: String, back: () -> Unit, onTitleLongPress: () -> Unit, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).pressable(back).semantics { contentDescription = lab("뒤로", "Back") }, contentAlignment = Alignment.Center) {
            KIcon(KIcon.Back, KColors.White, size = 28.dp)
        }
        Text(title, color = KColors.White, fontSize = 22.sp, maxLines = longTextLines(), overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).tapCombinedClickable(hapticOnClick = false, onClick = {}, onLongClick = onTitleLongPress).padding(horizontal = 4.dp))
        trailing()
    }
}

@Composable
private fun SelectionBar(count: Int, allSelected: Boolean, toggleAll: () -> Unit, cancel: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.heightIn(min = 48.dp).pressable(toggleAll), verticalAlignment = Alignment.CenterVertically) {
                Check(allSelected); Spacer(Modifier.width(10.dp)); Text(lab("전체", "All"), color = KColors.White, fontSize = 15.sp)
            }
            Spacer(Modifier.weight(1f))
            Box(Modifier.heightIn(min = 48.dp).pressable(cancel).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                Text(lab("취소", "Cancel"), color = KColors.Accent, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
        }
        Text(if (count == 0) "" else lab("${count}개 선택됨", "${count} selected"), color = KColors.White, fontSize = 22.sp)
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun Check(on: Boolean) {
    Box(Modifier.size(22.dp).clip(KShape.Control).then(if (on) Modifier.background(KColors.AccentFill) else Modifier.border(1.5.dp, KColors.Faint, KShape.Control)),
        contentAlignment = Alignment.Center) {
        if (on) KIcon(KIcon.Check, KColors.OnAccent, size = 16.dp)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CaptureRow(row: CaptureRowUi, selecting: Boolean, picked: Boolean, click: () -> Unit, longClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).tapCombinedClickable(onClick = click, onLongClick = longClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (selecting) { Check(picked); Spacer(Modifier.width(14.dp)) }
        Column(Modifier.weight(1f)) {
            Text(row.name, color = KColors.White, fontSize = 17.sp, maxLines = longTextLines(), overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(row.meta, color = KColors.Muted, fontSize = 13.sp)
        }
        if (!selecting) KIcon(KIcon.Forward, KColors.Muted, size = 18.dp)
    }
}

@Composable
private fun ClipDetail(
    clip: CapturePlaybackUi, busy: Boolean, other: Boolean, number: String, setOther: (Boolean) -> Unit, setNumber: (String) -> Unit,
    answer: (Int) -> Unit, research: () -> Unit, playbackMs: Int,
    answerMismatch: (Int, Int, Boolean, Boolean) -> Unit, progress: (Int) -> Unit,
) {
    Column {
        Text(clip.confirmedCount?.let { lab("${it}회", "${it} reps") } ?: lab("10회", "10 reps"), color = KColors.Accent, fontSize = 64.sp, fontWeight = FontWeight.Medium)
        Text(if (clip.confirmedCount == null) lab("촬영 목표", "Target") else lab("확인한 횟수", "Confirmed"), color = KColors.Soft, fontSize = 13.sp)
    }
    if (clip.videoPath != null && clip.endMs > 0) key(clip.id, clip.videoPath) { ReferencePlayback(clip, progress) }
    else Box(Modifier.fillMaxWidth().height(260.dp).clip(KShape.Control).background(KColors.Surface).padding(16.dp), contentAlignment = Alignment.Center) {
        Text(lab("영상을 재생할 수 없습니다. 저장 상태를 확인해 주세요.", "Can't play the video. Check storage."), color = KColors.Soft)
    }
    Text(labCore(clip.graphTitle), color = KColors.Soft, fontSize = 13.sp)
    SignalGraph(clip, playbackMs)
    Text(if (clip.intervals.isEmpty()) lab("자동으로 표시한 반복 구간이 없습니다. 영상을 보고 횟수를 확인해 주세요.", "No rep ranges were marked automatically. Watch the video and check the count.")
        else lab("민트 구간은 영상에서 찾은 반복 후보입니다.${if (clip.mismatches.isEmpty()) "" else " 붉은 구간은 센서 피크 재분석과 어긋난 곳입니다."}", "Mint ranges are rep candidates found in the video.${if (clip.mismatches.isEmpty()) "" else " Red ranges disagree with the sensor peak re-analysis."}"), color = KColors.Muted, fontSize = 12.sp)
    Text(if (clip.confirmedCount == null) lab("10회 했나요?", "Did you do 10 reps?") else lab("저장한 횟수", "Saved count"), color = KColors.White, fontSize = 22.sp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val chosen = clip.confirmedCount
        listOf((if (chosen == null) lab("맞습니다", "Yes") else lab("10회", "10")) to 10, lab("9회", "9") to 9, lab("11회", "11") to 11).forEach { (label, count) ->
            ResultAction(label, Modifier.weight(1f), !busy, selected = chosen == count) { answer(count) }
        }
        ResultAction(lab("기타", "Other"), Modifier.weight(1f), !busy, selected = chosen != null && chosen !in listOf(9, 10, 11)) { setOther(!other) }
    }
    if (other) {
        OutlinedTextField(number, { setNumber(it.filter(Char::isDigit).take(4)) }, label = { Text(lab("실제 횟수", "Actual reps")) },
            modifier = Modifier.fillMaxWidth(), singleLine = true, shape = KShape.Control,
            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = KColors.White, unfocusedTextColor = KColors.White,
                focusedLabelColor = KColors.Accent, unfocusedLabelColor = KColors.Soft,
                cursorColor = KColors.Accent, focusedBorderColor = KColors.Accent, unfocusedBorderColor = KColors.Hairline))
        ResultAction(lab("횟수 저장", "Save count"), enabled = !busy && number.toIntOrNull() != null) { number.toIntOrNull()?.let(answer) }
    }
    if (clip.message.isNotBlank()) Text(labCore(clip.message), color = KColors.Soft, fontSize = 14.sp)
    val mismatch = clip.mismatches.isNotEmpty() || clip.trailingSuspect || clip.confirmedCount != null && (clip.confirmedCount != 10 ||
        clip.watchCount != null && clip.watchCount != clip.confirmedCount)
    if (mismatch) MismatchSection(clip, busy, answerMismatch)
    ResultAction(lab("반복 구간 직접 표시", "Mark rep ranges yourself"), enabled = !busy, action = research)
    if (busy) Text(lab("저장 중…", "Saving…"), color = KColors.Muted)
}

@Composable
private fun MismatchSection(clip: CapturePlaybackUi, busy: Boolean, answer: (Int, Int, Boolean, Boolean) -> Unit) {
    Text(lab("영상과 센서 재분석 비교", "Video vs. sensor re-analysis"), color = KColors.White, fontSize = 18.sp)
    Text(lab("구간은 원본 센서의 별도 피크 재분석 결과입니다. 위의 워치 실시간 총횟수와 다른 분석입니다.", "Ranges come from a separate peak re-analysis of the raw sensor data, not from the watch's live total above."), color = KColors.Muted, fontSize = 13.sp)
    if (clip.trailingSuspect) Text(lab("폰 횟수 재분석에서 마지막 후보가 다른 반복보다 느리고 약하게 나왔습니다. 시계를 본 동작인지 영상으로 확인해 주세요. 이 알림은 구간 비교와 별도 분석입니다.", "In the phone re-count the last candidate was slower and weaker than the others. Check in the video whether it was just looking at the watch. This notice is separate from the range comparison."),
        color = KColors.Accent, fontSize = 13.sp)
    when {
        !clip.watchSpansKnown -> Text(lab("센서 재분석 구간을 영상 시간에 맞출 수 없어 비교 결과는 미확인입니다.", "Sensor ranges can't be aligned to video time, so the comparison is unknown."), color = KColors.Muted, fontSize = 13.sp)
        clip.mismatches.isEmpty() -> Text(lab("영상 후보와 센서 피크 재분석이 서로 다르게 찾은 구간이 없습니다. 실제 반복의 정답을 뜻하지는 않습니다.", "No range differs between video candidates and sensor peaks. That doesn't make either the true answer."), color = KColors.Muted, fontSize = 13.sp)
        else -> {
            Text(lab("답은 이 기기에만 저장하고, 반복 라벨로는 쓰지 않습니다.", "Your answers stay on this device and aren't used as rep labels."), color = KColors.Muted, fontSize = 12.sp)
            clip.mismatches.forEach { row ->
                Column(Modifier.fillMaxWidth().clip(KShape.Control).background(KColors.Surface).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val range = lab("%.1f~%.1f초", "%.1f–%.1f s").format(row.startMs / 1000.0, row.endMs / 1000.0)
                    Text(lab("$range · ${if (row.videoOnly) "영상에서만 찾은 구간" else "센서 피크 재분석에서만 찾은 구간"}", "$range · ${if (row.videoOnly) "found only in video" else "found only by sensor peaks"}"), color = KColors.White, fontSize = 15.sp)
                    Text(lab("이 구간에서 실제로 1회 했나요?", "Did you do one rep in this range?"), color = KColors.Soft, fontSize = 13.sp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ResultAction(lab("맞습니다", "Yes"), Modifier.weight(1f), !busy, selected = row.answer == true) { answer(row.startMs, row.endMs, row.videoOnly, true) }
                        ResultAction(lab("아니에요", "No"), Modifier.weight(1f), !busy, selected = row.answer == false) { answer(row.startMs, row.endMs, row.videoOnly, false) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReferencePlayback(clip: CapturePlaybackUi, progress: (Int) -> Unit) {
    var player by remember(clip.id) { mutableStateOf<VideoView?>(null) }
    var position by remember(clip.id) { mutableIntStateOf(0) }
    var playing by remember(clip.id) { mutableStateOf(true) }
    var failed by remember(clip.id) { mutableStateOf(false) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    AndroidView(factory = { context -> VideoView(context).also { view ->
        player = view
        view.setOnPreparedListener {
            it.isLooping = true
            if (playing && owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) view.start()
        }
        view.setOnErrorListener { _, _, _ -> failed = true; playing = false; true }
        view.setVideoURI(Uri.fromFile(java.io.File(requireNotNull(clip.videoPath))))
    } }, modifier = Modifier.fillMaxWidth().height(260.dp).clip(KShape.Control).background(KColors.Surface),
        onRelease = { it.stopPlayback() }, update = {})
    LaunchedEffect(player, clip.id, clip.endMs) {
        while (true) {
            player?.let { view ->
                position = view.currentPosition
                progress(position)
                if (position >= clip.endMs) { view.seekTo(0); if (playing && owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) view.start() }
            }
            delay(80)
        }
    }
    DisposableEffect(owner, player) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) player?.pause()
            if (event == androidx.lifecycle.Lifecycle.Event.ON_START && playing) player?.start()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    if (failed) Text(lab("영상을 재생하지 못했습니다. 촬영 자료를 다시 열어 주세요.", "Couldn't play the video. Reopen the recording."), color = KColors.Red)
    Text(lab("%.1f / %.1f초", "%.1f / %.1f s").format(position / 1000.0, clip.endMs / 1000.0), color = KColors.Muted, fontSize = 12.sp)
    clip.intervals.indexOfFirst { position in it.first..it.second }.takeIf { it >= 0 }?.let {
        Text(lab("${it + 1}회 후보", "Candidate ${it + 1}"), color = KColors.Accent, fontSize = 13.sp)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ResultAction(if (playing) lab("일시정지", "Pause") else lab("재생", "Play"), Modifier.weight(1f), !failed) {
            playing = !playing; if (playing) player?.start() else player?.pause()
        }
        ResultAction(lab("처음부터", "Restart"), Modifier.weight(1f)) { player?.seekTo(0) }
    }
}

@Composable
private fun SignalGraph(clip: CapturePlaybackUi, playbackMs: Int) {
    Canvas(Modifier.fillMaxWidth().height(120.dp).clip(KShape.Control).background(KColors.Surface).padding(8.dp)) {
        val duration = clip.endMs.coerceAtLeast(1)
        fun x(ms: Int) = size.width * ms / duration
        clip.intervals.forEach { (start, end) ->
            drawRect(KColors.AccentWash, Offset(x(start), 0f), androidx.compose.ui.geometry.Size((x(end)-x(start)).coerceAtLeast(1f), size.height))
        }
        clip.mismatches.forEach { row ->
            drawRect(KColors.Red.copy(alpha = .22f), Offset(x(row.startMs), 0f),
                androidx.compose.ui.geometry.Size((x(row.endMs) - x(row.startMs)).coerceAtLeast(1f), size.height))
        }
        if (clip.heights.size > 1) {
            val low = clip.heights.minOf { it.second }; val span = (clip.heights.maxOf { it.second } - low).coerceAtLeast(.01f)
            val path = Path(); var last: Int? = null
            clip.heights.forEach { (ms, height) ->
                val y = size.height * (1f - (height-low)/span)
                if (last == null || ms - last!! > 500) path.moveTo(x(ms),y) else path.lineTo(x(ms),y)
                last = ms
            }
            drawPath(path, KColors.Accent, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
        }
        drawLine(KColors.White, Offset(x(playbackMs), 0f), Offset(x(playbackMs), size.height), 1.dp.toPx())
    }
}

@Composable
private fun ResultAction(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, selected: Boolean = false, action: () -> Unit) {
    Box(modifier.heightIn(min = 48.dp).clip(KShape.Control).background(if (selected) KColors.Chosen else KColors.SurfaceRaised)
        .then(Modifier.then(if (enabled) Modifier.pressable(action) else Modifier)).padding(10.dp), contentAlignment = Alignment.Center) {
        Text(label, color = if (selected) KColors.OnChosen else if (enabled) KColors.White else KColors.Muted, fontSize = 14.sp)
    }
}
