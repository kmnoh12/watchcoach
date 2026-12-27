package dev.kyungmin.watchcoach.wear

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import dev.kyungmin.watchcoach.core.*
import java.text.NumberFormat
import kotlin.math.roundToInt

private fun Context.machineName(machine: CardioMachine) = getString(when (machine) {
    CardioMachine.TREADMILL -> R.string.cardio_treadmill
    CardioMachine.INCLINE -> R.string.cardio_incline
    CardioMachine.STAIRS -> R.string.cardio_stairs
    CardioMachine.BIKE -> R.string.cardio_bike
})

private fun Context.labels(settings: CardioSettings): Pair<String, String?> {
    val first = getString(when {
        settings.treadmill -> R.string.cardio_speed
        settings.machine == CardioMachine.BIKE -> R.string.cardio_intensity
        else -> R.string.cardio_level
    })
    val second = settings.secondary?.let {
        getString(if (settings.treadmill) R.string.cardio_grade else R.string.cardio_watts) + " " + it
    }
    return first + (if (settings.machine == CardioMachine.STAIRS) "" else " " + settings.primary) to second
}

internal fun EditPageView.cardio(clock: String, settings: CardioSettings, result: CardioRecord? = null) {
    val (first, second) = context.labels(settings)
    val title = if (result == null) context.machineName(settings.machine)
        else "${cardioTime(result.elapsedMs)} · ${result.kcal}kcal"
    bindCardio(clock, title, first, second, settings.primary, settings.secondary,
        context.getString(if (result == null) R.string.cardio_start else R.string.cardio_save))
}

private fun cardioTime(ms: Long): String {
    val seconds = ms / 1000
    return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
        else "%02d:%02d".format(seconds / 60, seconds % 60)
}

internal class CardioMenu(context: Context, select: (CardioMachine) -> Unit) : Grid432(context) {
    val clock = placeText(text(13f, WatchWorkoutFace.WHITE, medium = true), 116, 316, WatchWorkoutFace.CLOCK_BASELINE)
    init {
        setBackgroundColor(android.graphics.Color.BLACK)
        CardioMachine.entries.forEachIndexed { index, machine ->
            val top = 76 + index * 76
            val inset = if (index == 0 || index == 3) 83 else 48
            place(RestPill(context, true).apply {
                faceUnits = true
                boardStyle = true
                caption = context.machineName(machine)
                tint = WatchWorkoutFace.SAGE
                onClick = { select(machine) }
            }, inset, top, 432 - inset, top + 68)
        }
    }
}

internal class CardioBoard(context: Context) : Grid432(context) {
    private val clock = placeText(text(13f, WatchWorkoutFace.WHITE, medium = true), 116, 316, WatchWorkoutFace.CLOCK_BASELINE)
    private val title = placeText(text(18f, WatchWorkoutFace.BOARD_WHITE, bold = true), 60, 372, 102f, true)
    private val summary = placeText(text(12.5f, WatchWorkoutFace.BOARD_WHITE, medium = true), 48, 384, 140f, true)
    private val status = placeText(text(11f, WatchWorkoutFace.BOARD_MUTED), 56, 376, 172f, true)
    private val timer = placeText(text(56f, WatchWorkoutFace.SAGE, bold = true).apply {
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    }, 36, 396, 250f, true)
    private val metrics = placeText(text(12f, WatchWorkoutFace.BOARD_WHITE, medium = true), 36, 396, 286f, true)
    val pause = place(RestPill(context, false).apply { boardStyle = true; faceUnits = true }, 105, 297, 187, 379)
    val end = place(RestPill(context, true).apply {
        boardStyle = true
        faceUnits = true
        caption = context.getString(R.string.cardio_end)
        tint = WatchWorkoutFace.SAGE
    }, 195, 297, 327, 379)

    init { setBackgroundColor(android.graphics.Color.BLACK) }

    fun bind(clockText: String, session: CardioSession, now: Long, bpm: Int) {
        val row = session.record(now)
        val paused = session.runningSince == null
        clock.text = clockText
        title.text = context.machineName(row.settings.machine)
        val (first, second) = context.labels(row.settings)
        summary.text = when (row.settings.machine) {
            CardioMachine.STAIRS -> first + " " + row.settings.primary + " · " +
                context.getString(R.string.cardio_rate, row.settings.stairRate(row.elapsedMs / 60_000.0, row.steps).roundToInt())
            CardioMachine.BIKE -> if (row.settings.watts == 0) first else "$first · $second"
            else -> "$first · $second"
        }
        status.text = if (paused) context.getString(R.string.watch_paused) else ""
        timer.text = cardioTime(row.elapsedMs)
        timer.setTextColor(if (paused) WatchWorkoutFace.BOARD_WHITE else WatchWorkoutFace.SAGE)
        placeText(timer, 36, 396, if (paused) 262f else 250f, true)
        pause.resume = if (paused) 1f else 0f
        metrics.text = if (paused) "" else SpannableString(buildList {
            if (bpm > 0) add("♥ $bpm")
            add("${row.kcal}kcal")
            row.steps?.let {
                val label = if (row.settings.machine == CardioMachine.STAIRS) R.string.cardio_flights else R.string.cardio_steps
                add(context.getString(label, NumberFormat.getIntegerInstance().format(it)))
            }
        }.joinToString(" · ")).apply {
            if (bpm > 0) setSpan(ForegroundColorSpan(0xffff6b6b.toInt()), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        requestLayout()
    }
}
