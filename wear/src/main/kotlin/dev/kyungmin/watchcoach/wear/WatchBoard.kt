package dev.kyungmin.watchcoach.wear

import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The screens laid out on one board inside the round face: the rest (and the other-side stage, which looks the same),
 * a timed set on the watch side and a manual set. All positions are 432-unit design units.
 */
internal enum class WatchBoard { NONE, REST, TIMED, MANUAL }

/**
 * Two button rows under the text. A row is 96 units, or 48 dp where the screen is so small that this is more (192 dp);
 * the lower row is as wide as the ring allows at that height.
 */
internal class BoardGrid(screenDp: Float) {
    private val small = 48f * 432f / screenDp > 96f
    val row = maxOf(96, kotlin.math.ceil(48f * 432f / screenDp - .01f).toInt())
    val lowerBottom = if (small) 396 else 392
    val lowerTop = lowerBottom - row
    val upperBottom = lowerTop - if (small) 6 else 8
    val upperTop = upperBottom - row
    /** Half the width of the lower row: its 20-unit corners stay inside the ring (on the small screen with less to spare). */
    val lowerHalf = (sqrt((if (small) 184f * 184f else 182.5f * 182.5f) - (lowerBottom - 20 - 216f).let { it * it }) + 20f).toInt()
    val gap = if (small) 4 else 8
}

/** Places the board; call after the texts and the visibility of this render are final. */
internal fun WatchWorkoutFace.layoutBoard() {
    if (board == WatchBoard.NONE) return
    val metrics = resources.displayMetrics
    val side = minOf(width, height).takeIf { it > 0 } ?: minOf(metrics.widthPixels, metrics.heightPixels)
    val grid = BoardGrid(side / metrics.density)
    val small = grid.row > 96
    val steps = stepDown.visibility == View.VISIBLE
    fun units(view: android.widget.TextView, u: Float) = size(view, u / 2f)
    units(clock, 24f); place(clock, 116, 20, 316, 50); baseline(clock, 44f)
    place(chevronUp, 199, 8, 233, 25); place(chevronDown, 199, 400, 233, 417)

    val left = 216 - grid.lowerHalf
    val right = 216 + grid.lowerHalf
    // On a rest-like board pause / complete keeps the left place even when there is nothing to skip.
    if (restSkip.visibility == View.VISIBLE || board == WatchBoard.REST) {
        val split = left + if (small) grid.row else 96
        place(restPause, left, grid.lowerTop, split, grid.lowerBottom)
        place(restSkip, split + grid.gap, grid.lowerTop, right, grid.lowerBottom)
    } else place(restPause, maxOf(left, 100), grid.lowerTop, minOf(right, 332), grid.lowerBottom)

    val numbers = listOf(value, valueGhost)
    numbers.forEach { it.letterSpacing = -3f / 108f; it.typeface = Typeface.DEFAULT_BOLD }
    if (board == WatchBoard.REST) {
        // Text above, −10 / +10 and then pause / skip below.
        val three = keepSubtitle && steps && hint.visibility == View.VISIBLE && hint.text.isNotEmpty()
        val tightThree = three && small
        val line2 = grid.upperTop - if (tightThree) 6f else 10f
        val line1 = line2 - if (tightThree) 28f else if (three) 34f else 36f
        val notice = line1 - if (tightThree) 24f else 28f
        val time = if (three) notice - 22f else line1 - 30f
        place(stepDown, 40, grid.upperTop, 212, grid.upperBottom)
        place(stepUp, 220, grid.upperTop, 392, grid.upperBottom)
        val timeSize = if (tightThree) 44f else if (three) 60f else if (small) 72f else 88f
        val word = value.text.firstOrNull()?.isDigit() != true // no timer: the side's name in its place
        numbers.forEach { units(it, if (word) timeSize * .66f else timeSize); place(it, 56, (time - 70).toInt(), 376, time.toInt() + 20); baseline(it, time) }
        units(subtitle, if (three) 22f else 26f); subtitleFloor = 20f; place(subtitle, 52, (line1 - 28).toInt(), 380, (line1 + 10).toInt()); baseline(subtitle, line1)
        units(goal, if (three) 29f else 34f); place(goal, 40, (line2 - 36).toInt(), 392, (line2 + 10).toInt()); baseline(goal, line2)
        if (hint.visibility == View.VISIBLE && hint.text.isNotEmpty()) {
            // A notice or instruction takes the empty upper row; with −10 / +10 there it takes the first line.
            units(hint, if (three) 20f else 24f)
            if (three) {
                place(hint, 52, (notice - 22).toInt(), 380, (notice + 6).toInt()); baseline(hint, notice)
            } else if (steps) {
                subtitle.visibility = View.INVISIBLE
                place(hint, 52, (line1 - 28).toInt(), 380, (line1 + 10).toInt()); baseline(hint, line1)
            } else {
                place(hint, 56, grid.upperTop, 376, grid.upperBottom); baseline(hint, (grid.upperTop + grid.upperBottom) / 2f + 8f)
            }
        }
    } else {
        // Exercise and set on top, the number between − and +, the single action below.
        val info = grid.upperTop - 14f
        val line = info - 34f
        val name = line - 36f
        val flank = grid.row
        val middle = (grid.upperTop + grid.upperBottom) / 2
        place(stepDown, if (small) 22 else 30, grid.upperTop, (if (small) 22 else 30) + flank, grid.upperBottom)
        place(stepUp, (if (small) 410 else 402) - flank, grid.upperTop, if (small) 410 else 402, grid.upperBottom)
        val inner = (if (small) 26 else 34) + flank
        numbers.forEach {
            units(it, if (board == WatchBoard.TIMED) 80f else 112f)
            place(it, inner, grid.upperTop - 8, 432 - inner, grid.upperBottom + 8); baseline(it, middle + if (board == WatchBoard.TIMED) 28f else 40f)
        }
        place(title, 63, (name - 30).toInt(), 369, (name + 8).toInt()); baseline(title, name)
        units(subtitle, 24f); subtitleFloor = 18f
        // Tapping the set and weight opens the editor, so the line gets a tall box instead of a text-high one.
        if (board == WatchBoard.MANUAL) { baseline(subtitle, null); place(subtitle, 52, (line - 36).toInt(), 380, (line + 20).toInt()) }
        else { place(subtitle, 52, (line - 28).toInt(), 380, (line + 10).toInt()); baseline(subtitle, line) }
        subtitle.isClickable = board == WatchBoard.MANUAL
        val notice = hint.visibility == View.VISIBLE && hint.text.isNotEmpty()
        if (notice) units(hint, 24f)
        if (board == WatchBoard.TIMED) {
            units(goal, 30f); place(goal, 40, (info - 30).toInt(), 392, (info + 8).toInt()); baseline(goal, info)
            if (notice) {
                subtitle.visibility = View.INVISIBLE
                place(hint, 52, (line - 28).toInt(), 380, (line + 10).toInt()); baseline(hint, line)
            }
        } else if (notice) {
            listOf(target, heartRate, bpm, heart).forEach { it.visibility = View.INVISIBLE }
            place(hint, 40, (info - 28).toInt(), 392, (info + 10).toInt()); baseline(hint, info)
        } else layoutBoardHeart(info)
    }
    applyRestMorph()
}

/** "/ 12회" and the heart rate on one line of a manual set. */
private fun WatchWorkoutFace.layoutBoardHeart(line: Float) {
    size(target, 12f); size(heartRate, 13f); size(bpm, 9f)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    fun measure(text: CharSequence, units: Float) = paint.apply { textSize = units }.measureText(text.toString())
    val of = measure(target.text, 24f)
    val rate = measure(heartRate.text, 26f) * 1.05f
    val unit = measure(bpm.text, 18f)
    val beat = if (heart.visibility == View.VISIBLE) 26f else 0f
    var x = 216f - (of + 18f + beat + (if (beat > 0f) 5f else 0f) + rate + 5f + unit) / 2f
    fun put(view: View, from: Float, width: Float) {
        place(view, (from - 4).roundToInt(), (line - 30).toInt(), (from + width + 4).roundToInt(), (line + 10).toInt())
        if (view is android.widget.TextView) baseline(view, line)
    }
    put(target, x, of); x += of + 18f
    if (beat > 0f) { place(heart, x.toInt(), (line - 22).toInt(), (x + beat).toInt(), (line + 4).toInt()); x += beat + 5f }
    put(heartRate, x, rate); x += rate + 5f
    put(bpm, x, unit)
}
