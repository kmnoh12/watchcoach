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
    fun units(view: android.widget.TextView, u: Float) = size(view, u / 2f)
    title.setTextColor(WatchWorkoutFace.WHITE)
    val left = 216 - grid.lowerHalf
    val right = 216 + grid.lowerHalf
    place(chevronUp, 199, 8, 233, 25); place(chevronDown, 199, 400, 233, 417)
    val rest = board == WatchBoard.REST
    listOf(stepDown, stepUp, restPause, restSkip).forEach { it.boardStyle = rest; if (!rest) it.drawn = null }

    val numbers = listOf(value, valueGhost)
    if (rest) {
        // The name, the coming set and one state word on top, -10 / time / +10, then pause (or done) and skip.
        units(clock, 26f); place(clock, 116, 30, 316, 64); baseline(clock, 56f)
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
        put(restPause, 105, 297, 187, 379, growLeft = true, growBothWays = false)
        // Skip alone (the other arm without a timer) sits in the middle.
        val skipLeft = if (restPause.visibility == View.VISIBLE) 195 else 150
        put(restSkip, skipLeft, 297, skipLeft + 132, 379, growLeft = false, growBothWays = false)

        val word = value.text.firstOrNull()?.isDigit() != true // no timer: the side's name in its place
        numbers.forEach {
            it.letterSpacing = 0f; it.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            units(it, if (word) 68f else 112f); place(it, 124, 182, 308, 278); baseline(it, 270f)
        }
        place(title, 60, 70, 372, 108); baseline(title, 102f); title.setTextColor(WatchWorkoutFace.BOARD_WHITE)
        units(subtitle, 25f); subtitleFloor = 18f; place(subtitle, 48, 114, 384, 148); baseline(subtitle, 140f)
        units(goal, 22f); goal.typeface = Typeface.DEFAULT; goal.setTextColor(WatchWorkoutFace.BOARD_MUTED)
        place(goal, 56, 150, 376, 178); baseline(goal, 172f)
        // A notice or instruction takes the state word's line.
        if (hint.visibility == View.VISIBLE && hint.text.isNotEmpty()) {
            goal.visibility = View.INVISIBLE
            units(hint, 21f); place(hint, 56, 150, 376, 178); baseline(hint, 172f)
        }
    } else {
        units(clock, 24f); place(clock, 116, 20, 316, 50); baseline(clock, 44f)
        if (restSkip.visibility == View.VISIBLE) {
            val split = left + if (small) grid.row else 96
            place(restPause, left, grid.lowerTop, split, grid.lowerBottom)
            place(restSkip, split + grid.gap, grid.lowerTop, right, grid.lowerBottom)
        } else place(restPause, maxOf(left, 100), grid.lowerTop, minOf(right, 332), grid.lowerBottom)
        numbers.forEach { it.letterSpacing = -3f / 108f; it.typeface = Typeface.DEFAULT_BOLD }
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
