package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.kyungmin.watchcoach.core.WeightUnit
import dev.kyungmin.watchcoach.core.WorkoutComparison
import dev.kyungmin.watchcoach.phone.*
import dev.kyungmin.watchcoach.phone.R
import dev.kyungmin.watchcoach.phone.countText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class WorkoutSummaryRead(val record: FinishedWorkoutStore.Evidence, val previous: FinishedWorkoutStore.Evidence?,
    val heart: WorkoutHeartSummary, val times: JSONObject?, val energy: JSONObject, val captures: JSONObject,
    val comparisons: List<dev.kyungmin.watchcoach.core.WorkoutConditionComparison> = WorkoutComparison.compare(record.snapshot, previous?.snapshot),
    val result: ResultPresentation? = null)

@Composable
internal fun WorkoutSummaryPanel(sessionId: String) {
    val app = LocalContext.current.applicationContext
    val loaded by produceState<WorkoutSummaryRead?>(null, sessionId) {
        value = withContext(Dispatchers.IO) { runCatching {
            val records = FinishedWorkoutStore(app).allEvidence()
            val record = records.single { it.snapshot.sessionId == sessionId }
            val snapshots = records.map { it.snapshot }
            val legacyProfile = UserProfileStore(app).profileForSession(sessionId)
            val profile = WorkoutWearingStore(app).frozenBodyProfile(sessionId, legacyProfile).getOrThrow()
            val previousId = WorkoutComparison.previous(record.snapshot, snapshots)?.sessionId
            WorkoutSummaryRead(record, records.firstOrNull { it.snapshot.sessionId == previousId },
                WorkoutVitalsStore(app).summary(sessionId, record.snapshot.startedAtMs, record.finishedAtMs), WorkoutTimeStore(app).read(sessionId),
                WorkoutEnergyStore(app).estimate(record, profile), WorkoutCaptureStatus(app).read(record.snapshot),
                WorkoutComparison.compare(record.snapshot, snapshots),
                if (record.snapshot.plannedSets.any { it.completed && it.cardioRecord != null }) loadResultPresentation(app, sessionId) else null)
        }.getOrNull() }
    }
    loaded?.let { WorkoutSummaryContent(it) }
}

@Composable
internal fun WorkoutSummaryContent(read: WorkoutSummaryRead) {
    val context = LocalContext.current
    val locale = LocaleFormat.activeLocale(context)
    val done = read.record.snapshot.plannedSets.filter { it.completed }
    read.result?.let { data ->
        Column(Modifier.fillMaxWidth()) {
            ResultHeadlineStats(data)
            data.exercises.forEach { ExerciseResultCard(it) }
            ResultVitals(data)
        }
        return
    }
    val total = finishedVolume(read.record.snapshot)
    val sessionId = read.record.snapshot.sessionId
    val pounds = remember(sessionId) { FinishedWorkoutStore(context).usePounds(sessionId) }
    val poundExercises = remember(sessionId) { FinishedWorkoutStore(context).poundExercises(sessionId) }
    val totalUnit = if (pounds) WeightUnit.LB else WeightUnit.KG
    var expanded by remember { mutableStateOf<String?>(null) }
    var showDetails by remember { mutableStateOf(false) }
    fun n(value: Double) = LocaleFormat.formatFixed1(value, locale)
    fun weight(value: Double, unit: WeightUnit) = n(unit.fromKg(value)) + " " + unit.label
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (showDetails) {
            val warmup = done.count { it.setType == "WARMUP" }
            Text(context.countText(R.plurals.summary_sets_breakdown, warmup, done.count { it.setType == "NORMAL" && it.cardioSettings == null }, warmup), color = KColors.Muted, fontSize = 12.sp)
        }
        if (showDetails) read.times?.let { time ->
            val partial = if (time.getBoolean("partial")) context.getString(R.string.summary_partial_suffix) else ""
            Text(context.getString(R.string.summary_measured_spans, time.optLong("working_ms") / 60_000, time.optLong("resting_ms") / 60_000, time.optLong("paused_ms") / 60_000, partial), color = KColors.Muted, fontSize = 12.sp)
        }
        Text(context.getString(R.string.summary_total_volume, total.totalKg?.let { weight(it, totalUnit) } ?: "—"), color = KColors.White, fontSize = 22.sp)
        if (showDetails) Text(context.getString(R.string.summary_volume_note), color = KColors.Muted, fontSize = 12.sp)
        val kcal = read.energy.opt("active_kcal") as? Number
        Text(context.getString(R.string.summary_est_kcal, kcal?.let { context.getString(R.string.summary_approx_kcal, it.toDouble().toInt()) } ?: context.getString(when (read.energy.optString("reason_code")) {
            "profile_missing" -> R.string.energy_reason_profile_missing
            "age" -> R.string.energy_reason_age
            "weight_date" -> R.string.energy_reason_weight_date
            "basis" -> R.string.energy_reason_basis
            "duration" -> R.string.energy_reason_duration
            "average" -> R.string.energy_reason_average
            else -> R.string.energy_reason_profile_missing
        })), color = KColors.Soft, fontSize = 16.sp)
        if (showDetails && kcal != null) Text(context.getString(R.string.energy_method), color = KColors.Muted, fontSize = 12.sp)
        val unmeasured = context.getString(R.string.summary_unmeasured)
        Text(context.getString(R.string.summary_hr_line, read.heart.average?.let { n(it) } ?: unmeasured, read.heart.maximum?.toString() ?: unmeasured), color = KColors.Soft, fontSize = 15.sp)
        if (read.heart.points.isNotEmpty()) HeartRateGraph(read.heart.points, read.record.snapshot.startedAtMs, read.record.finishedAtMs)
        if (showDetails) Text(context.getString(if (read.heart.hasGaps) R.string.summary_hr_gaps else R.string.summary_hr_phone_time), color = KColors.Muted, fontSize = 12.sp)
        Text(context.getString(R.string.summary_by_exercise), color = KColors.White, fontSize = 20.sp)
        done.groupBy { it.exerciseId }.forEach { (id, sets) ->
            val unit = resultWeightUnit(id, pounds, poundExercises)
            Row(Modifier.fillMaxWidth()) {
                ResultExerciseAnimation(id)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    TextButton(onClick = tapAction { expanded = if (expanded == id) null else id }) {
                        Text(DisplayLabels.exerciseName(context, id, sets.first().exerciseName), color = KColors.White, fontSize = 18.sp)
                    }
                    val volume = WorkoutComparison.totals(sets).volumeKgReps
                    val setsLabel = context.countText(R.plurals.count_sets, sets.size)
                    if (sets.first().exerciseKind == dev.kyungmin.watchcoach.core.ExerciseKind.HOLD) {
                        Text("$setsLabel · ${dev.kyungmin.watchcoach.core.HoldExercise.time(sets.sumOf { it.durationSeconds ?: 0 })}", color = KColors.Muted, fontSize = 13.sp)
                    } else Text("$setsLabel · ${volume?.let { weight(it, unit) } ?: context.getString(R.string.summary_volume_unknown)}", color = KColors.Muted, fontSize = 13.sp)
                    if (expanded == id) {
                        val changes = if (sets.first().exerciseKind == dev.kyungmin.watchcoach.core.ExerciseKind.HOLD) emptyList() else read.comparisons.filter { it.condition.exerciseId == id }
                        if (changes.any { it.condition.missingFields.isNotEmpty() }) Text(context.getString(R.string.summary_missing_conditions), color = KColors.Muted, fontSize = 12.sp)
                        changes.forEach { change ->
                            Text(change.volumeChange?.let { context.getString(R.string.summary_prev_same_cond_delta, (if (it >= 0) "+" else "") + weight(it, unit)) }
                                ?: context.getString(R.string.summary_prev_same_cond_none), color = KColors.Soft, fontSize = 13.sp)
                            if (change.setCountChanged) Text(context.getString(R.string.summary_set_count_changed), color = KColors.Muted, fontSize = 12.sp)
                            change.sameWeight.filter { it.comparableSetCount }.forEach { same ->
                                val delta = same.currentReps - same.previousReps
                                Text(context.countText(R.plurals.summary_same_weight_delta, if (same.currentReps == 1L) 1 else 2, weight(same.weightKg, unit), same.previousReps, same.currentReps, (if (delta >= 0) "+" else "") + delta), color = KColors.Soft, fontSize = 13.sp)
                            }
                            change.sameReps.forEach { same ->
                                Text(context.countText(R.plurals.summary_same_reps_delta, same.reps, same.reps, same.previousWeightsKg.joinToString { n(unit.fromKg(it)) }, same.currentWeightsKg.joinToString { n(unit.fromKg(it)) } + " " + unit.label), color = KColors.Soft, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
            sets.filter { it.cardioSettings == null }.forEach { set ->
                val warmupPrefix = if (set.setType == "WARMUP") context.getString(R.string.summary_warmup_prefix) else ""
                Text(context.getString(R.string.summary_set_line, set.setIndex + 1, warmupPrefix, CoreLocalizedLabels.holdRecord(context, set, unit)), color = KColors.Soft, fontSize = 14.sp)
            }
        }
        val removed = read.previous?.snapshot?.plannedSets?.filter { it.completed }?.map { it.exerciseId }?.toSet().orEmpty() - done.map { it.exerciseId }.toSet()
        if (removed.isNotEmpty()) Text(
            context.getString(
                R.string.summary_removed_exercises,
                read.previous!!.snapshot.plannedSets.filter { it.exerciseId in removed }.distinctBy { it.exerciseId }
                    .joinToString { DisplayLabels.exerciseName(context, it.exerciseId, it.exerciseName) },
            ),
            color = KColors.Muted, fontSize = 12.sp,
        )
        TextButton(onClick = tapAction { showDetails = !showDetails }) {
            Text(context.getString(if (showDetails) R.string.summary_hide_details else R.string.summary_show_details), color = KColors.Muted)
        }
        if (showDetails) {
            Text(when {
                read.captures.optInt("pending") > 0 -> context.getString(R.string.capture_status_pending, read.captures.optInt("received"), read.captures.optInt("known_capture_count"))
                read.captures.optInt("analyzing") > 0 -> context.getString(R.string.capture_status_analyzing)
                read.captures.optInt("failed") > 0 -> context.getString(R.string.capture_status_failed)
                read.captures.optInt("known_capture_count") == 0 -> context.getString(R.string.capture_status_empty)
                else -> context.getString(R.string.capture_status_received)
            }, color = KColors.Muted, fontSize = 14.sp)
            Text(context.getString(R.string.summary_saved_note), color = KColors.Muted, fontSize = 12.sp)
        }
    }
}

@Composable
private fun HeartRateGraph(points: List<WorkoutHeartPoint>, start: Long, end: Long) {
    Canvas(Modifier.fillMaxWidth().height(100.dp)) {
        val span = (end - start).coerceAtLeast(1)
        fun at(p: WorkoutHeartPoint) = Offset(((p.receivedAtMs - start).toDouble() / span * size.width).toFloat(), size.height * (1 - (p.bpm - 20) / 220f))
        points.zipWithNext().forEach { (a, b) -> if (b.receivedAtMs - a.receivedAtMs <= 15_000) drawLine(KColors.HeartLine, at(a), at(b), strokeWidth = 3.dp.toPx()) }
        points.forEach { drawCircle(KColors.HeartLine, 2.dp.toPx(), at(it)) }
    }
}

@Composable
internal fun ResultExerciseAnimation(exerciseId: String) {
    // Keyed: the preview view holds one exercise for its whole life.
    key(exerciseId) {
        AndroidView(modifier = Modifier.size(52.dp).clip(RoundedCornerShape(6.dp)), factory = { ExercisePreviewView(it, exerciseId) })
    }
}
