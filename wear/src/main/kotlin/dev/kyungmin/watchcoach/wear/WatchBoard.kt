package dev.kyungmin.watchcoach.wear

import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import kotlin.math.roundToInt

/**
 * The screens laid out on one board inside the round face: the rest (and the other-side stage, which looks the same),
 * a timed set on the watch side and a manual set. All positions are 432-unit design units.
 */
internal enum class WatchBoard { NONE, REST, TIMED, MANUAL }

/** Places the board; call after the texts and the visibility of this render are final. */
internal fun WatchWorkoutFace.layoutBoard() {
    if (board == WatchBoard.NONE) return
    val metrics = resources.displayMetrics
    val side = minOf(width, height).takeIf { it > 0 } ?: minOf(metrics.widthPixels, metrics.heightPixels)
    val steps = listOf(stepDown, stepUp)
    (steps + restPause + restSkip).forEach { it.boardStyle = true }
    fun units(view: android.widget.TextView, u: Float) = size(view, u / 2f)
    units(clock, 26f); place(clock, 116, 30, 316, 64); baseline(clock, WatchWorkoutFace.CLOCK_BASELINE)

    // A button is drawn at its design size; its touch area grows outwards to 48 dp where the screen is small.
    val touch = kotlin.math.ceil(48f * 432f / (side / metrics.density) - .01f).toInt()
    fun put(button: RestPill, left: Int, top: Int, right: Int, bottom: Int, growLeft: Boolean, growBothWays: Boolean) {
        val moreWidth = maxOf(0, touch - (right - left))
        val moreHeight = maxOf(0, touch - (bottom - top))
        val l = if (growLeft) left - moreWidth else left
        val t = if (growBothWays) top - moreHeight / 2 else top
        place(button, l, t, l + maxOf(right - left, touch), t + maxOf(bottom - top, touch))
        button.drawn = android.graphics.RectF((left - l).toFloat(), (top - t).toFloat(), (right - l).toFloat(), (bottom - t).toFloat())
    }
    put(stepDown, 30, 186, 118, 274, growLeft = true, growBothWays = true)
    put(stepUp, 314, 186, 402, 274, growLeft = false, growBothWays = true)
    if (restPause.visibility == View.VISIBLE && restSkip.visibility != View.VISIBLE) {
        // A single action sits in the middle; a manual set's status words need the wider button.
        val half = if (board == WatchBoard.MANUAL) 111 else 66
        put(restPause, 216 - half, 297, 216 + half, 379, growLeft = false, growBothWays = false)
    } else {
        put(restPause, 105, 297, 187, 379, growLeft = true, growBothWays = false)
        // Skip alone (the other arm without a timer) sits in the middle.
        val skipLeft = if (restPause.visibility == View.VISIBLE) 195 else 150
        put(restSkip, skipLeft, 297, skipLeft + 132, 379, growLeft = false, growBothWays = false)
    }

    // The name, the set and one state line on top, - / number / + in the middle, the actions below.
    val cardio = board == WatchBoard.TIMED && heartRate.visibility == View.VISIBLE
    val word = value.text.firstOrNull()?.isDigit() != true // no timer: the side's name in its place
    listOf(value, valueGhost).forEach {
        it.letterSpacing = 0f; it.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        // Cardio can run past an hour and has no − and + beside it, so its time gets the whole row.
        val inset = if (cardio) 52 else 124
        units(it, if (word) 68f else 112f); place(it, inset, 182, 432 - inset, 278); baseline(it, 270f)
    }
    place(title, 60, 70, 372, 108); baseline(title, 102f); title.setTextColor(WatchWorkoutFace.BOARD_WHITE)
    val language = resources.configuration.locales[0].language
    subtitleFloor = when {
        cardio && language in setOf("es", "pt") -> 13f
        cardio && language !in setOf("ko", "en") -> 16f
        else -> 18f
    }
    units(subtitle, 25f)
    // Tapping the set and weight of a manual set opens the editor, so that line gets a tall box.
    if (board == WatchBoard.MANUAL) { baseline(subtitle, null); place(subtitle, 48, 108, 384, 156) }
    else { place(subtitle, 48, 114, 384, 148); baseline(subtitle, 140f) }
    subtitle.isClickable = board == WatchBoard.MANUAL
    units(goal, 22f); goal.typeface = Typeface.DEFAULT; goal.setTextColor(WatchWorkoutFace.BOARD_MUTED)
    place(goal, 56, 150, 376, 178); baseline(goal, 172f)
    // A notice or instruction takes the state line.
    val notice = hint.visibility == View.VISIBLE && hint.text.isNotEmpty()
    if (notice) {
        goal.visibility = View.INVISIBLE
        units(hint, 21f); place(hint, 56, 150, 376, 178); baseline(hint, 172f)
    }
    if (board == WatchBoard.MANUAL || cardio) {
        val stateShown = goal.visibility == View.VISIBLE && goal.text.isNotEmpty()
        if (notice || stateShown) listOf(target, heartRate, bpm, heart).forEach { it.visibility = View.INVISIBLE }
        else layoutBoardHeart(176f)
    }
    applyRestMorph()
}

/** "/ 12회" (for cardio its calories and steps) and the heart rate on one line. */
private fun WatchWorkoutFace.layoutBoardHeart(line: Float) {
    size(target, 12f); size(heartRate, 13f); size(bpm, 9f)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    fun measure(text: CharSequence, units: Float) = paint.apply { textSize = units }.measureText(text.toString())
    val rate = measure(heartRate.text, 26f) * 1.05f
    val unit = measure(bpm.text, 18f)
    val beat = if (heart.visibility == View.VISIBLE) 26f else 0f
    val heartWidth = 18f + beat + (if (beat > 0f) 5f else 0f) + rate + 5f + unit
    val measured = measure(target.text, 24f)
    // The stairs summary can reach the round bezel before the heart-rate unit fits.
    val available = 380f - heartWidth
    val of = if (board == WatchBoard.TIMED && resources.configuration.locales[0].language != "ko" && measured > available) {
        size(target, 12f * available / measured)
        available
    } else measured
    var x = 216f - (of + heartWidth) / 2f
    fun put(view: View, from: Float, width: Float) {
        place(view, (from - 4).roundToInt(), (line - 30).toInt(), (from + width + 4).roundToInt(), (line + 10).toInt())
        if (view is android.widget.TextView) baseline(view, line)
    }
    put(target, x, of); x += of + 18f
    if (beat > 0f) { place(heart, x.toInt(), (line - 22).toInt(), (x + beat).toInt(), (line + 4).toInt()); x += beat + 5f }
    put(heartRate, x, rate); x += rate + 5f
    put(bpm, x, unit)
}
