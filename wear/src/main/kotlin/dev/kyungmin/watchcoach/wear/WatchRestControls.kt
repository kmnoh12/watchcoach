package dev.kyungmin.watchcoach.wear

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LightingColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.PathInterpolator

/**
 * The buttons of the round board: 20-unit corners on the 432 grid, a dark fill and the existing 24-unit icon and label.
 * The pause button is "정지" and turns into the yellow "계속" as [resume] goes from 0 to 1. A button whose label does not
 * fit keeps the icon alone (pause, skip) or the label alone (actions). A press shrinks it to 93 % and darkens it.
 */
internal class RestPill(context: Context, private val skip: Boolean) : View(context) {
    var onClick: () -> Unit = {}

    /** 0 is the dark "정지" button, 1 the yellow "계속" button. Only the pause button reacts. */
    var resume = 0f
        set(value) {
            val next = value.coerceIn(0f, 1f)
            if (field == next) return
            field = next
            contentDescription = describe()
            invalidate()
        }

    /** Replaces the rest labels: the left button becomes a yellow action, the right one a plain "skip"-style button. */
    var caption: String? = null
        set(value) { if (field == value) return; field = value; contentDescription = describe(); invalidate() }

    /** A shorter label to draw when the line above already names what [caption] would repeat. */
    var shown: String? = null
        set(value) { if (field == value) return; field = value; invalidate() }

    /** "완료": a dark button with sage text. */
    var completionStyle = false
        set(value) { if (field == value) return; field = value; invalidate() }

    /** A plain text button (−10, +10, −, +) with its own text size in design units. */
    var textUnits = 0f
        set(value) { if (field == value) return; field = value; invalidate() }

    /** The rest / other-side board: neutral grey buttons; pause is a bare icon and skip and done are [tint]ed words. */
    var boardStyle = false
        set(value) { if (field == value) return; field = value; invalidate() }
    var tint = WatchWorkoutFace.YELLOW
        set(value) { if (field == value) return; field = value; invalidate() }
    /** The drawn shape inside the view, in 432-grid units; the view itself is the (never smaller than 48 dp) touch area. */
    var drawn: RectF? = null
        set(value) { if (field == value) return; field = value; invalidate() }

    /** True on the round face: sizes and corners then follow the 432 grid of the parent instead of this button. */
    var faceUnits = false

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL_AND_STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val ease = PathInterpolator(0f, 0f, .58f, 1f)
    private var pressed = 0f
    private var pressAnimator: ValueAnimator? = null
    private var down = false

    init {
        isClickable = true; isFocusable = true
        contentDescription = describe()
    }

    private fun describe() = caption ?: context.getString(
        if (skip) R.string.watch_skip else if (resume >= .5f) R.string.watch_resume else R.string.watch_pause,
    )

    private fun pressTo(target: Float) {
        pressAnimator?.cancel()
        if (Moment.reducedMotion(context) || !isAttachedToWindow) { pressed = target; invalidate(); return }
        pressAnimator = ValueAnimator.ofFloat(pressed, target).apply {
            duration = PRESS_MS; interpolator = ease
            addUpdateListener { pressed = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { down = true; pressTo(1f); return true }
            MotionEvent.ACTION_MOVE -> {
                val inside = e.x in 0f..width.toFloat() && e.y in 0f..height.toFloat()
                if (down && !inside) { down = false; pressTo(0f) }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val fire = down && e.x in 0f..width.toFloat() && e.y in 0f..height.toFloat()
                down = false; pressTo(0f)
                if (fire) performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> { down = false; pressTo(0f); return true }
        }
        return super.onTouchEvent(e)
    }

    override fun performClick(): Boolean { super.performClick(); onClick(); return true }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Button"
    }

    fun stopUiAnimation() { pressAnimator?.end() }
    override fun onDetachedFromWindow() { stopUiAnimation(); super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        val face = parent as? View
        val k = if (faceUnits && face != null && face.width > 0) minOf(face.width, face.height) / 432f else height / 96f
        val shape = drawn?.let { RectF(it.left * k, it.top * k, it.right * k, it.bottom * k) } ?: RectF(0f, 0f, width.toFloat(), height.toFloat())
        val cx = shape.centerX(); val cy = shape.centerY()
        val scale = 1f - .07f * pressed
        // A press multiplies every colour by 0.8 at full strength, like CSS brightness(.8).
        val shade = (255 * (1f - .2f * pressed)).toInt()
        val filter = if (pressed > 0f) LightingColorFilter(Color.rgb(shade, shade, shade), 0) else null
        fill.colorFilter = filter; label.colorFilter = filter; icon.colorFilter = filter
        canvas.save()
        canvas.scale(scale, scale, cx, cy)
        val action = caption != null && !skip && !completionStyle && textUnits == 0f
        if (boardStyle) {
            fill.color = WatchWorkoutFace.BOARD_BUTTON
            canvas.drawRoundRect(shape, BOARD_CORNER_UNITS * k, BOARD_CORNER_UNITS * k, fill)
            drawBoardFace(canvas, k, shape)
            canvas.restore()
            return
        }
        fill.color = if (action) WatchWorkoutFace.YELLOW else if (skip || textUnits > 0f || completionStyle) WatchWorkoutFace.CARD
            else blend(WatchWorkoutFace.CARD, WatchWorkoutFace.YELLOW, resume)
        canvas.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), CORNER_UNITS * k, CORNER_UNITS * k, fill)
        val text = shown ?: caption
        val dark = Color.rgb(36, 26, 0)
        if (textUnits > 0f) layer(canvas, k, cy, text.orEmpty(), null, WatchWorkoutFace.WHITE, medium, textUnits, 1f, 1f)
        else if (completionStyle) layer(canvas, k, cy, text.orEmpty(), null, WatchWorkoutFace.SAGE, Typeface.DEFAULT_BOLD, 34f, 1f, 1f)
        else if (action) layer(canvas, k, cy, text!!, Icon.PLAY, dark, Typeface.DEFAULT_BOLD, 24f, 1f, 1f)
        else if (skip) layer(canvas, k, cy, text ?: context.getString(R.string.watch_skip), Icon.SKIP, WatchWorkoutFace.WHITE, medium, 24f, 1f, 1f)
        else {
            // The two faces of the button cross-fade and scale between 80 and 100 %.
            val fade = (resume / FADE_SPAN).coerceAtMost(1f)
            if (fade < 1f) layer(canvas, k, cy, context.getString(R.string.watch_pause), Icon.PAUSE, WatchWorkoutFace.WHITE, medium, 24f, 1f - fade, 1f - .2f * fade)
            if (fade > 0f) layer(canvas, k, cy, context.getString(R.string.watch_resume), Icon.PLAY, dark, Typeface.DEFAULT_BOLD, 24f, fade, .8f + .2f * fade)
        }
        canvas.restore()
    }

    private fun drawBoardFace(canvas: Canvas, k: Float, shape: RectF) {
        val words = shown ?: caption ?: if (skip) context.getString(R.string.watch_skip) else null
        if (words == null) {
            val size = 1.5f * k
            icon.color = WatchWorkoutFace.BOARD_WHITE; icon.strokeWidth = 1.75f
            canvas.save()
            canvas.translate(shape.centerX() - 12 * size, shape.centerY() - 12 * size); canvas.scale(size, size)
            (if (resume >= .5f) Icon.PLAY else Icon.PAUSE).draw(canvas, icon)
            canvas.restore()
            return
        }
        val tinted = textUnits == 0f && (skip || completionStyle)
        label.typeface = Typeface.DEFAULT_BOLD; label.color = if (tinted) tint else WatchWorkoutFace.BOARD_WHITE
        label.textSize = (if (textUnits > 0f) textUnits else 30f) * k
        val room = shape.width() - 12 * k
        val wide = label.measureText(words)
        if (wide > room) label.textSize *= room / wide
        canvas.drawText(words, shape.centerX() - label.measureText(words) / 2f, shape.centerY() - (label.ascent() + label.descent()) / 2f, label)
    }

    /** The icon and the label as one centred group on a line box as high as the text. */
    private fun layer(canvas: Canvas, k: Float, cy: Float, text: String, glyph: Icon?, color: Int, face: Typeface, units: Float, alpha: Float, scale: Float) {
        label.typeface = face; label.textSize = units * k; label.color = color
        val available = (width - 12 * k).coerceAtLeast(1f)
        val textWidth = label.measureText(text)
        var drawn = glyph
        var words = true
        var fit = minOf(1f, available / (textWidth + if (glyph != null) 32 * k else 0f))
        if (glyph != null && fit < MIN_FIT) {
            // Too narrow for both: an action keeps its words, pause and skip keep their familiar icon.
            if (caption != null) { drawn = null; fit = minOf(1f, available / textWidth) } else { words = false; fit = 1.3f }
        }
        val content = k * fit
        label.textSize = units * content
        val wordWidth = if (words) label.measureText(text) else 0f
        val iconWidth = if (drawn == null) 0f else (if (words) 32f else 24f) * content
        val left = (width - wordWidth - iconWidth) / 2f
        val saved = canvas.save()
        canvas.scale(scale, scale, width / 2f, cy)
        val a = (255 * alpha).toInt().coerceIn(0, 255)
        label.alpha = a
        // line-height:1 puts the baseline 0.841 of the size below the top of the box.
        if (words) canvas.drawText(text, left + iconWidth, cy + (0.841f - .5f) * units * content, label)
        if (drawn != null) {
            icon.color = color; icon.alpha = a; icon.strokeWidth = 1.75f // in design units: the canvas is scaled to them below
            canvas.translate(left, cy - 12 * content); canvas.scale(content, content)
            drawn.draw(canvas, icon)
        }
        canvas.restoreToCount(saved)
    }

    private enum class Icon {
        PAUSE, PLAY, SKIP;

        /** The 24-unit glyphs of the design sheet, filled and outlined with a round 1.75 stroke. */
        fun draw(canvas: Canvas, paint: Paint) {
            when (this) {
                PAUSE -> {
                    canvas.drawRoundRect(RectF(6f, 5f, 10f, 19f), 1f, 1f, paint)
                    canvas.drawRoundRect(RectF(14f, 5f, 18f, 19f), 1f, 1f, paint)
                }
                PLAY -> canvas.drawPath(Path().apply { moveTo(7f, 5f); lineTo(19f, 12f); lineTo(7f, 19f); close() }, paint)
                SKIP -> {
                    canvas.drawPath(Path().apply { moveTo(6f, 5f); lineTo(15f, 12f); lineTo(6f, 19f); close() }, paint)
                    canvas.drawLine(18.5f, 5f, 18.5f, 19f, paint)
                }
            }
        }
    }

    private fun blend(from: Int, to: Int, t: Float): Int = Color.rgb(
        (Color.red(from) + (Color.red(to) - Color.red(from)) * t).toInt(),
        (Color.green(from) + (Color.green(to) - Color.green(from)) * t).toInt(),
        (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t).toInt())

    private companion object {
        const val CORNER_UNITS = 20f
        const val BOARD_CORNER_UNITS = 28f
        const val PRESS_MS = 140L
        /** Below this share of its size a label gives up its icon, or the icon its label. */
        const val MIN_FIT = .72f
        /** The label cross-fade (220 ms) finishes within this share of the 340 ms morph. */
        const val FADE_SPAN = .65f
    }
}
