package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.runtime.remember
import dev.kyungmin.watchcoach.core.WeightUnit
import dev.kyungmin.watchcoach.phone.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import dev.kyungmin.watchcoach.phone.LocaleFormat
import dev.kyungmin.watchcoach.phone.DisplayLabels
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.kyungmin.watchcoach.core.AssistedExercise
import dev.kyungmin.watchcoach.core.BodyLoad
import dev.kyungmin.watchcoach.core.StatsAnalytics
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*

internal fun statsNumber(value: Double, locale: Locale = Locale.KOREA): String =
    dev.kyungmin.watchcoach.phone.LocaleFormat.formatInteger(value, locale)
private fun weightNumber(value: Double, locale: Locale = Locale.KOREA): String =
    if (value == floor(value)) statsNumber(value, locale) else dev.kyungmin.watchcoach.phone.LocaleFormat.formatDecimal(value, locale, 1)
/** The unit picked in Settings; stored volumes and loads stay in kilograms. */
@Composable
internal fun statsUnit(): WeightUnit {
    val context = LocalContext.current
    return remember { if (dev.kyungmin.watchcoach.phone.WorkoutUnitStore(context).defaultUnitIsPounds()) WeightUnit.LB else WeightUnit.KG }
}

/** The translated sentences spell "kg" next to their number. */
private fun String.inUnit(unit: WeightUnit) = replace("kg", unit.label)

private fun kilos(value: Double, locale: Locale = Locale.KOREA): String =
    dev.kyungmin.watchcoach.phone.LocaleFormat.formatKilos(value, locale)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StatsHeading(title: String, days: Int? = null, onPeriod: (Int) -> Unit = {}, trailing: String? = null) {
    Spacer(Modifier.height(28.dp))
    if (days != null) {
        FlowRow(
            Modifier.fillMaxWidth().padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(title, color = KColors.Muted, fontSize = 13.sp, modifier = Modifier.align(Alignment.CenterVertically).padding(end = 8.dp))
            FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(7, 30, 90, 0).forEach { period ->
                    val selected = days == period
                    Box(Modifier.clip(KShape.Control)
                        .background(if (selected) KColors.Chosen else KColors.Surface)
                        .border(1.dp, if (selected && KTheme.palette.isDark) KColors.Accent else Color.Transparent, KShape.Control)
                        .tapSelectable(selected, role = Role.RadioButton, onClick = { onPeriod(period) })
                        .padding(horizontal = 11.dp, vertical = 7.dp)) {
                        Text(if (period == 0) stringResource(R.string.filter_all) else stringResource(R.string.stats_days, period), fontSize = 13.sp,
                            color = if (selected) KColors.OnChosen else KColors.Muted,
                            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                            maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = KColors.Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
            if (trailing != null) Text(trailing, color = KColors.Muted, fontSize = 13.sp)
        }
    }
    Box(Modifier.fillMaxWidth().height(0.5.dp).background(KColors.Hairline))
}

/**
 * The three most tired muscles, for the line under the figure. The teres major works along with the lats in every pull, so it
 * is only named without them; otherwise the pair would push another muscle off the line.
 */
internal fun tiredMuscles(
    fatigue: Map<String, Double>,
    formatMuscle: (String) -> String = { it.replace("어깨", " 어깨") },
): String =
    fatigue.entries.filter { it.value >= 0.08 && (it.key != "대원근" || (fatigue["광배근"] ?: 0.0) < it.value) }
        .sortedByDescending { it.value }.take(3).joinToString(" · ") { formatMuscle(it.key) }

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun StatsFatigue(ui: StatsUi) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var step by remember(ui) { mutableStateOf(0) }
    val view = LocalView.current
    val at = ui.nowMs + step * 3 * 3_600_000L
    val fatigue = remember(ui, at) { BodyLoad.fatigueByPartAt(ui.history, ui.weights::get, at) }
    val top = tiredMuscles(fatigue) { dev.kyungmin.watchcoach.phone.DisplayLabels.fatigueMuscle(context, it) }
    val hours = abs(step * 3)
    val span = listOfNotNull(if (hours >= 24) stringResource(R.string.stats_days, hours / 24) else null, if (hours % 24 > 0) stringResource(R.string.stats_hours, hours % 24) else null).joinToString(" ")
    val locale = dev.kyungmin.watchcoach.phone.LocaleFormat.activeLocale(context)
    val date = dev.kyungmin.watchcoach.phone.LocaleFormat.formatFatigueDate(
        Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()),
        locale,
    )
    fun move(next: Int) {
        if (next == step) return
        step = next
        view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
            else HapticFeedbackConstants.CLOCK_TICK)
    }
    Text("$date · " + when { step == 0 -> stringResource(R.string.stats_now); step > 0 -> stringResource(R.string.stats_future, span); else -> stringResource(R.string.stats_past, span) },
        color = KColors.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 3.dp))
    Spacer(Modifier.height(6.dp))
    val figure = ui.figure
    if (figure != null) AndroidView(factory = { context -> figure(context).also { (it.parent as? android.view.ViewGroup)?.removeView(it) } },
        update = { it.setFatigue(fatigue) },
        modifier = Modifier.fillMaxWidth().aspectRatio(1.43f).clip(KShape.Panel)
            .semantics { contentDescription = context.getString(R.string.cd_stats_body) })
    else Box(Modifier.fillMaxWidth().aspectRatio(1.43f).clip(KShape.Panel).background(KColors.StatsFigure)) {
        LocalFigurePreview.current?.let { preview -> AndroidView(factory = preview, modifier = Modifier.fillMaxSize()) }
    }
    Text(if (top.isEmpty()) stringResource(R.string.stats_all_recovered) else if (step > 0) stringResource(R.string.stats_recovering, top) else top,
        color = KColors.White, fontSize = 16.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Slider(value = step.toFloat(), onValueChange = { move(it.roundToInt().coerceIn(-32, 32)) },
                valueRange = -32f..32f, steps = 63,
                colors = SliderDefaults.colors(thumbColor = KColors.Graphic, activeTrackColor = KColors.Graphic,
                    inactiveTrackColor = KColors.Selected, activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent),
                thumb = { SliderDefaults.Thumb(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, colors = SliderDefaults.colors(thumbColor = KColors.Graphic), thumbSize = androidx.compose.ui.unit.DpSize(4.dp, 24.5.dp)) },
                track = { state -> SliderDefaults.Track(state, Modifier.height(12.dp), colors = SliderDefaults.colors(thumbColor = KColors.Graphic, activeTrackColor = KColors.Graphic,
                    inactiveTrackColor = KColors.Selected, activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent), thumbTrackGapSize = 3.dp) },
                modifier = Modifier.fillMaxWidth().height(28.dp).semantics { contentDescription = context.getString(R.string.cd_stats_fatigue_time) })
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FitText(stringResource(R.string.stats_past, stringResource(R.string.stats_days, 4)), KColors.Muted, 11.sp, Modifier.weight(1f), maxLines = 1, textAlign = TextAlign.Start)
                FitText(stringResource(R.string.stats_now), KColors.Muted, 11.sp, Modifier.weight(1f), maxLines = 1, textAlign = TextAlign.Center)
                FitText(stringResource(R.string.stats_future, stringResource(R.string.stats_days, 4)), KColors.Muted, 11.sp, Modifier.weight(1f), maxLines = 1, textAlign = TextAlign.End)
            }
        }
        Box(
            Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                // move() already emits one detent haptic. Keep this button from adding a second tick.
                .clickable(role = Role.Button) { move(0) },
            contentAlignment = Alignment.Center,
        ) {
            Text(stringResource(R.string.stats_now), color = KColors.Accent, fontSize = 13.sp, maxLines = 1, softWrap = false,
                modifier = Modifier.kButton(KColors.Surface).padding(horizontal = 12.dp, vertical = 7.dp))
        }
    }
}

@Composable
internal fun StatsWeekSummary(current: List<Double>, previous: List<Double>) {
    val unit = statsUnit()
    val context = androidx.compose.ui.platform.LocalContext.current
    val locale = dev.kyungmin.watchcoach.phone.LocaleFormat.activeLocale(context)
    val day = current.lastIndex
    val delta = unit.fromKg(current.last() - previous[day]).let { kotlin.math.round(it) }
    val weekday = LocaleFormat.weekdayFull(day, locale)
    Text("${statsNumber(kotlin.math.round(unit.fromKg(current.last())), locale)} ${unit.label}", color = KColors.White, fontSize = 30.sp,
        fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
    if (current.last() > 0.0 || previous[day] > 0.0) {
        val comparison = when {
            delta == 0.0 -> stringResource(R.string.stats_equal)
            delta > 0 -> stringResource(R.string.stats_increase, statsNumber(delta, locale)).inUnit(unit)
            else -> stringResource(R.string.stats_decrease, statsNumber(abs(delta), locale)).inUnit(unit)
        }
        Text(stringResource(R.string.stats_week_compare, weekday, comparison), color = KColors.Accent, fontSize = 14.sp,
            modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
    } else {
        Spacer(Modifier.height(10.dp))
    }
}

private fun niceMax(value: Double): Double {
    if (value <= 0 || !value.isFinite()) return 1000.0
    val step = 10.0.pow(floor(log10(value)))
    return listOf(1.0, 1.25, 1.5, 2.0, 2.5, 3.0, 4.0, 5.0, 6.0, 8.0, 10.0)
        .first { it * step >= value } * step
}

private fun DrawScope.label(text: String, x: Float, y: Float, color: Color = KColors.Muted,
                            textSize: Float = 10.5f, align: Paint.Align = Paint.Align.CENTER, medium: Boolean = false) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color.toArgb(); this.textSize = textSize; textAlign = align
        typeface = Typeface.create(if (medium) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
    }
    drawIntoCanvas { it.nativeCanvas.drawText(text, x, y, paint) }
}

/**
 * A smooth line that never overshoots: a running total only goes up or stays level, so flat days stay level
 * and the line never dips below a point it has already reached (monotone cubic, Fritsch-Carlson).
 */
private fun smooth(points: List<Offset>): Path = Path().apply {
    moveTo(points[0].x, points[0].y)
    val n = points.size
    if (n < 2) return@apply
    val h = FloatArray(n - 1) { points[it + 1].x - points[it].x }
    val d = FloatArray(n - 1) { (points[it + 1].y - points[it].y) / h[it] }
    val m = FloatArray(n)
    m[0] = d[0]; m[n - 1] = d[n - 2]
    for (k in 1 until n - 1) {
        m[k] = if (d[k - 1] * d[k] <= 0f) 0f else {
            val w1 = 2 * h[k] + h[k - 1]; val w2 = h[k] + 2 * h[k - 1]
            (w1 + w2) / (w1 / d[k - 1] + w2 / d[k])
        }
    }
    for (i in 0 until n - 1) {
        val a = points[i]; val b = points[i + 1]
        cubicTo(a.x + h[i] / 3, a.y + m[i] * h[i] / 3, b.x - h[i] / 3, b.y - m[i + 1] * h[i] / 3, b.x, b.y)
    }
}

@Composable
internal fun StatsWeekChart(current: List<Double>, previous: List<Double>) {
    val unit = statsUnit()
    val context = androidx.compose.ui.platform.LocalContext.current
    val locale = dev.kyungmin.watchcoach.phone.LocaleFormat.activeLocale(context)
    // Drawn in the unit the axis is read in, so its numbers stay round there too.
    val shown = current.map(unit::fromKg)
    val shownBefore = previous.map(unit::fromKg)
    val weekdays = remember(locale) { dev.kyungmin.watchcoach.phone.LocaleFormat.weekdayShorts(locale) }
    Canvas(Modifier.fillMaxWidth().aspectRatio(360f / 190).semantics {
        contentDescription = context.getString(R.string.cd_stats_week, shown.joinToString { statsNumber(kotlin.math.round(it), locale) }, shownBefore.joinToString { statsNumber(kotlin.math.round(it), locale) }).inUnit(unit)
    }) {
        scale(size.width / 360, size.height / 190, Offset.Zero) {
            val max = niceMax(maxOf(shown.last(), shownBefore.last()) * 1.05)
            fun x(i: Int) = 36f + 310f * i / 6
            fun y(v: Double) = (164 - 152 * v / max).toFloat()
            for (g in 0..3) {
                val v = max * g / 3
                drawLine(KColors.Selected, Offset(36f, y(v)), Offset(346f, y(v)), 0.6f)
                label(if (g == 0) "0" else kilos(v, locale), 30f, y(v) + 3.5f, align = Paint.Align.RIGHT)
            }
            weekdays.forEachIndexed { i, day ->
                label(day, x(i), 184f, if (i == current.lastIndex) KColors.White else KColors.Muted)
            }
            val last = shownBefore.mapIndexed { i, v -> Offset(x(i), y(v)) }
            val now = shown.mapIndexed { i, v -> Offset(x(i), y(v)) }
            drawPath(smooth(last), KColors.Faint.copy(alpha = 0.65f), style = Stroke(2f, cap = StrokeCap.Round))
            val area = smooth(now).apply { lineTo(now.last().x, y(0.0)); lineTo(now.first().x, y(0.0)); close() }
            if (KTheme.palette.isDark) drawPath(area, Brush.verticalGradient(listOf(KColors.Accent.copy(alpha = 0.34f), Color.Transparent), 12f, 164f))
            else drawPath(area, KColors.Graphic.copy(alpha = 0.1f))
            drawPath(smooth(now), KColors.Graphic, style = Stroke(2.6f, cap = StrokeCap.Round))
            drawCircle(KColors.Bg, 4.5f, now.last())
            drawCircle(KColors.Graphic, 4.5f, now.last(), style = Stroke(2.4f))
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun StatsLegend(current: String, previous: String?) {
    FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        listOfNotNull(current to KColors.Graphic, previous?.let { it to KColors.Faint }).forEach { (text, color) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(14.dp, 3.dp).background(color, KShape.Control))
                Text(text, color = KColors.Muted, fontSize = 12.sp)
            }
        }
    }
}

private fun polygon(points: List<Offset>) = Path().apply {
    moveTo(points.first().x, points.first().y)
    points.drop(1).forEach { lineTo(it.x, it.y) }; close()
}

@Composable
internal fun StatsRadarChart(current: List<Double>, previous: List<Double>, compare: Boolean) {
    val unit = statsUnit()
    val context = androidx.compose.ui.platform.LocalContext.current
    val locale = dev.kyungmin.watchcoach.phone.LocaleFormat.activeLocale(context)
    val groupLabels = remember(context) { StatsAnalytics.GROUPS.map { dev.kyungmin.watchcoach.phone.DisplayLabels.bodyPart(context, it) } }
    val max = niceMax(maxOf(current.maxOrNull() ?: 0.0, previous.maxOrNull() ?: 0.0) * 1.05)
    val animated = (current + previous).mapIndexed { i, v ->
        val value by animateFloatAsState((v / max).toFloat(), tween(520), label = "radar$i")
        value
    }
    Canvas(Modifier.fillMaxWidth().aspectRatio(360f / 300).semantics {
        contentDescription = context.getString(R.string.cd_stats_radar, groupLabels.mapIndexed { i, name ->
            "$name ${statsNumber(kotlin.math.round(unit.fromKg(current[i])), locale)}${unit.label}" + if (compare) context.getString(R.string.cd_stats_previous_volume, statsNumber(kotlin.math.round(unit.fromKg(previous[i])), locale)).inUnit(unit) else ""
        }.joinToString(". "))
    }) {
        scale(size.width / 360, size.height / 300, Offset.Zero) {
            fun point(i: Int, v: Float): Offset {
                val angle = -PI / 2 + 2 * PI * i / 6
                return Offset(180 + cos(angle).toFloat() * 100 * v, 152 + sin(angle).toFloat() * 100 * v)
            }
            listOf(1f / 3, 2f / 3, 1f).forEach { r ->
                drawPath(polygon(List(6) { point(it, r) }), KColors.Selected, style = Stroke(0.8f))
            }
            groupLabels.forEachIndexed { i, name ->
                drawLine(KColors.Selected, Offset(180f, 152f), point(i, 1f), 0.6f)
                val p = point(i, 1.24f)
                label(name, p.x, p.y, KColors.White, 12.5f, medium = true)
                label(kilos(unit.fromKg(current[i]), locale), p.x, p.y + 14, textSize = 11f)
            }
            if (compare) {
                val old = polygon(List(6) { point(it, animated[it + 6]) })
                drawPath(old, KColors.Faint.copy(alpha = 0.18f))
                drawPath(old, KColors.Muted.copy(alpha = 0.75f), style = Stroke(1.4f))
            }
            val points = List(6) { point(it, animated[it]) }
            drawPath(polygon(points), KColors.Accent.copy(alpha = 0.24f))
            drawPath(polygon(points), KColors.Accent, style = Stroke(2f, join = StrokeJoin.Round))
            points.forEach { drawCircle(KColors.Accent, 3.2f, it) }
        }
    }
}

@Composable
internal fun StatsRecords(records: List<StatsAnalytics.Record>, names: Map<String, String>, today: Long) {
    val context = LocalContext.current
    val locale = LocaleFormat.activeLocale(context)
    val unit = statsUnit()
    fun load(kg: Double) = weightNumber(kotlin.math.round(unit.fromKg(kg) * 10) / 10.0, locale)
    if (records.isEmpty()) Text(stringResource(R.string.stats_no_new_records), color = KColors.Muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 14.dp))
    records.forEach { record ->
        val best = record.best; val previous = record.previous
        val kg = requireNotNull(best.weightKg); val oldKg = requireNotNull(previous.weightKg)
        val assisted = AssistedExercise.matches(record.exerciseId) || AssistedExercise.isAssisted(best.load)
        val delta = when {
            kg == oldKg -> countLabel(R.plurals.stats_pr_reps, best.reps - previous.reps)
            assisted -> "−${load(oldKg - kg)}${unit.label}"
            best.reps == previous.reps -> "+${load(kg - oldKg)}${unit.label}"
            else -> stringResource(R.string.stats_pr_volume, load(kg * best.reps - oldKg * previous.reps)).inUnit(unit)
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(softHyphenated(DisplayLabels.exerciseName(context, record.exerciseId, names[record.exerciseId] ?: record.exerciseId), locale.language), color = KColors.Soft, fontSize = 15.sp, style = hyphenatedStyle())
                Text(if (record.epochDay == today) stringResource(R.string.stats_today) else stringResource(R.string.stats_past, stringResource(R.string.stats_days, today - record.epochDay)),
                    color = KColors.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${load(kg)}${unit.label} × ${best.reps}", color = KColors.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(delta, color = KColors.Accent, fontSize = 12.sp)
            }
        }
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(KColors.Hairline))
    }
}

/** Optional static picture for a preview or screenshot without a WebGL renderer. */
internal val LocalFigurePreview = androidx.compose.runtime.staticCompositionLocalOf<((android.content.Context) -> android.view.View)?> { null }
