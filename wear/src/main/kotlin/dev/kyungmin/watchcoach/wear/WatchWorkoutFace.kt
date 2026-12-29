package dev.kyungmin.watchcoach.wear

import dev.kyungmin.watchcoach.core.HeartZone
import android.animation.Keyframe
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView

/** The workout face in real accessible Android views; coordinates follow the 432-unit round design grid. */
internal class WatchWorkoutFace(context: Context) : FrameLayout(context) {
    private val positions = mutableMapOf<View, android.graphics.Rect>()
    /** Lines placed by their baseline, the way the design sheet's line-height:1 boxes put them (design units). */
    private val baselines = HashMap<TextView, Float>()
    /** Lines that shrink to fit their box instead of being cut (three-digit counts, long notices). */
    private val fitting = HashSet<TextView>()
    /** Text sizes live on the 432-unit design grid (in the old sp numbers) and scale with the screen, not the user's density. */
    private val designSp = HashMap<TextView, Float>()
    fun size(view: TextView, sp: Float) { designSp[view] = sp; applyTextSize(view) }
    /** A shrinking line never gets smaller than this many design units; it ends in an ellipsis instead. */
    var subtitleFloor = 0f
    private fun applyTextSize(view: TextView, scale: Float = minOf(width, height) / 432f) {
        val sp = designSp[view] ?: return
        if (scale <= 0f) { view.textSize = sp; return }
        var px = sp * 2f * scale
        // On a board the fit keeps 2 px to spare: the laid-out box is whole pixels, up to 1 px narrower than the design one.
        // The line is as wide as its whole-pixel edges, which can be under the design width times the scale.
        val box = positions[view]?.let { (it.right * scale).toInt() - (it.left * scale).toInt() }?.toFloat()
            ?.minus(if (board == WatchBoard.NONE) 0f else 2f)
        if (view in fitting && box != null && box > 0f) {
            // Measured with a copy: a size written to the view's own paint keeps setTextSize from redoing its line.
            val probe = android.text.TextPaint(view.paint).apply { textSize = px }
            val wanted = android.text.Layout.getDesiredWidth(view.text, probe)
            if (wanted > box) {
                px *= box / wanted * .98f
                // Text does not scale exactly (hinting, the fixed-size status dot), so check the result once more.
                probe.textSize = px
                val actual = android.text.Layout.getDesiredWidth(view.text, probe)
                if (actual > box) px *= box / actual * .98f
            }
            if (view === subtitle) {
                px = maxOf(px, subtitleFloor * scale)
            }
        }
        view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px)
    }
    private val divider = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = HAIRLINE; strokeWidth = 1.5f }
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val clock = label(13f, WHITE, 116, 30, 316, 64)
    val title = label(17f, WHITE, 63, 74, 369, 110, true).apply { maxLines = 1 }
    val subtitle = label(11f, MUTED, 52, 72, 380, 142)
    val goal = label(25f, WHITE, 40, 116, 392, 184, true).apply { visibility = GONE }
    /** The round-screen board (rest, other side, timed and manual sets) is placed by [layoutBoard] in WatchBoard.kt. */
    var board = WatchBoard.NONE
    /** A rest leading to another exercise: a notice gets its own line instead of taking the name's. */
    var keepSubtitle = false
    /** Board colour: yellow while the watch is not measuring, sage for a set done on the watch side. */
    var boardColor = 0
    /** −10 / +10 on a rest or a timed set, − / + on a manual set. */
    val stepDown = RestPill(context, false).also { positions[it] = android.graphics.Rect(40, 194, 212, 290); addView(it, LayoutParams(1, 1)); it.visibility = GONE }
    val stepUp = RestPill(context, false).also { positions[it] = android.graphics.Rect(220, 194, 392, 290); addView(it, LayoutParams(1, 1)); it.visibility = GONE }
    /** The left button is "정지" (and "계속" while the rest is paused), the right one skips the rest. */
    val restPause = RestPill(context, false).also { positions[it] = android.graphics.Rect(97, 296, 193, 392); addView(it, LayoutParams(1, 1)); it.visibility = GONE }
    val restSkip = RestPill(context, true).also { positions[it] = android.graphics.Rect(201, 296, 335, 392); addView(it, LayoutParams(1, 1)); it.visibility = GONE }
    val chevronUp = ChevronView(context, true).also { positions[it] = android.graphics.Rect(199, CHEVRON_UP_TOP, 233, CHEVRON_UP_TOP + CHEVRON_HEIGHT); addView(it, LayoutParams(1, 1)); it.visibility = GONE }
    val chevronDown = ChevronView(context, false).also { positions[it] = android.graphics.Rect(199, CHEVRON_DOWN_TOP, 233, CHEVRON_DOWN_TOP + CHEVRON_HEIGHT); addView(it, LayoutParams(1, 1)); it.visibility = GONE }
    val valueGhost = label(88f, SAGE, 50, 140, 270, 320, false).apply { alpha = 0f; isClickable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    val value = label(88f, SAGE, 50, 140, 270, 320, false)
    val target = label(15f, WHITE, 270, 232, 382, 292)   // "/ 12회" beside the live count: bright enough to read mid-set
    val heart = HeartView(context).also { positions[it] = android.graphics.Rect(232, 340, 266, 374); addView(it, LayoutParams(1, 1)) }
    /** Design 1-B: the only thing below the divider is the heart, its rate at 37.4 units and a small muted "bpm". */
    val heartRate = label(18.7f, WHITE, 180, 336, 260, 378, false)
    val bpm = label(10f, MUTED, 250, 336, 300, 378, false).apply { text = "bpm" }
    val hint = label(11f, MUTED, 102, 370, 330, 400).apply { isClickable = true }
    val down = label(12f, MUTED, 180, 391, 252, 419)
    val action = label(16f, Color.rgb(23, 22, 18), 76, 280, 356, 376, true).apply {
        tag = "phone-result"; isClickable = true; isFocusable = true
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(BONE); cornerRadius = 6f * resources.displayMetrics.density
        }
    }
    init {
        listOf(heartRate, clock, value, valueGhost).forEach { it.typeface = medium }
        // Design baselines: top + 0.841 x size for the sheet's line-height:1 text.
        baselines[clock] = CLOCK_BASELINE; baselines[title] = 100.6f; baselines[subtitle] = 134.5f
        baselines[hint] = 392f
        fitting += listOf(goal, value, valueGhost, hint, subtitle)
        listOf(stepDown, stepUp, restPause, restSkip).forEach { it.faceUnits = true }
    }
    var showDivider = true
    /** Quiet amber mark beside the clock while an active workout is disconnected from the phone. */
    var disconnectedMark = false
        set(value) { if (field != value) { field = value; invalidate() } }
    private val statusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    init { setBackgroundColor(Color.BLACK); setWillNotDraw(false) }
    private fun label(sp: Float, color: Int, left: Int, top: Int, right: Int, bottom: Int, bold: Boolean = false) =
        TextView(context).apply {
            textSize = sp; setTextColor(color); gravity = Gravity.CENTER; includeFontPadding = false
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            addView(this, LayoutParams(1, 1)); positions[this] = android.graphics.Rect(left, top, right, bottom)
            designSp[this] = sp
        }
    internal fun place(view: View, l: Int, t: Int, r: Int, b: Int) {
        val rect = android.graphics.Rect(l, t, r, b)
        if (positions[view] != rect) { positions[view] = rect; requestLayout() }
    }
    internal fun baseline(view: TextView, line: Float?) {
        if (baselines[view] == line) return
        if (line == null) baselines.remove(view) else baselines[view] = line
        requestLayout()
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val scale = minOf(measuredWidth, measuredHeight) / 432f
        designSp.keys.forEach { applyTextSize(it, scale) }
        // Long exercise names shrink to fit one line, between 11 and 17 design sp.
        androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(title, (22f * scale).toInt().coerceAtLeast(8), (34f * scale).toInt().coerceAtLeast(10), 1, android.util.TypedValue.COMPLEX_UNIT_PX)
        positions.forEach { (view, rect) ->
            var height = (rect.height() * scale).toInt()
            if (view === action) height = maxOf(height, (48 * resources.displayMetrics.density).toInt())
            // A line of text needs about 1.4 times its size; a tighter box would cut the bottom of Korean glyphs.
            if (view is TextView && view !== title) height = maxOf(height, (view.textSize * 1.4f).toInt())
            if (view === title) height = maxOf(height, (34f * scale * 1.4f).toInt())
            if (view is TextView && view in baselines) height = if (view === title) (34f * scale * 1.6f).toInt() else (view.textSize * 1.6f).toInt()
            view.measure(MeasureSpec.makeMeasureSpec((rect.width() * scale).toInt(), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        }
    }
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val side = minOf(width, height); val scale = side / 432f
        val offsetX = (width - side) / 2; val offsetY = (height - side) / 2
        positions.forEach { (view, rect) ->
            val l = offsetX + (rect.left * scale).toInt(); val r = offsetX + (rect.right * scale).toInt()
            val centreY = offsetY + (rect.centerY() * scale)
            val line = (view as? TextView)?.let { baselines[it] }
            if (view === action) {
                val bottomPx = offsetY + (rect.bottom * scale).toInt()
                view.layout(l, bottomPx - view.measuredHeight, r, bottomPx)
            } else if (view is TextView && line != null) {
                val t = Math.round(offsetY + line * scale - view.baseline)
                view.layout(l, t, r, t + view.measuredHeight)
            } else if (view is TextView) {
                // Keep the text where the design puts it even when the box grew to avoid clipping.
                val half = view.measuredHeight / 2f
                view.layout(l, (centreY - half).toInt(), r, (centreY + half).toInt())
            } else view.layout(l, offsetY + (rect.top * scale).toInt(), r, offsetY + (rect.bottom * scale).toInt())
        }
        applyRestMorph()
    }
    private var morphFrom = 0
    private var outgoing: android.graphics.Bitmap? = null
    private var setRestAnimator: android.animation.ValueAnimator? = null
    var setRestProgress = 1f
        private set

    fun prepareSetRestMorph() {
        clearSetRestMorph()
        if (Moment.reducedMotion(context) || width == 0 || height == 0) return
        morphFrom = value.currentTextColor
        val hidden = listOf(clock, value, valueGhost, stepDown, stepUp, chevronUp, chevronDown)
        val visibilities = hidden.map { it.visibility }
        hidden.forEach { it.visibility = INVISIBLE }
        try {
            outgoing = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888).also { super.dispatchDraw(Canvas(it)) }
        } finally {
            hidden.forEachIndexed { i, v -> v.visibility = visibilities[i] }
        }
        setRestProgress = 0f
        setRestAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 400
            addUpdateListener { setRestProgress = it.animatedValue as Float; applyRestMorph(); invalidate() }
            start()
        }
    }

    fun clearSetRestMorph() {
        setRestAnimator?.cancel(); setRestAnimator = null
        outgoing?.recycle(); outgoing = null; setRestProgress = 1f
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        outgoing?.takeIf { setRestProgress < 1f }?.let {
            canvas.drawBitmap(it, 0f, 0f, Paint().apply { alpha = (255 * (1f - 4f * setRestProgress).coerceAtLeast(0f)).toInt() })
        }
    }

    override fun onDetachedFromWindow() { clearSetRestMorph(); super.onDetachedFromWindow() }

    /**
     * Power saver for the rest and the opposite-arm screens: the views in [dimLead] (the remaining time, or the
     * opposite arm's set line) are drawn at [REST_DIM_VALUE_ALPHA] and every other element at [REST_DIM_ALPHA]. A layer per child leaves their own alpha animations (rest morph, pills) untouched.
     */
    var restDim = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var dimLead: List<View> = emptyList()
        set(value) { if (field != value) { field = value; invalidate() } }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (!restDim || child.visibility != VISIBLE) return super.drawChild(canvas, child, drawingTime)
        val alpha = if (dimLead.any { it === child }) REST_DIM_VALUE_ALPHA else REST_DIM_ALPHA
        val saved = canvas.saveLayerAlpha(child.left.toFloat(), child.top.toFloat(), child.right.toFloat(), child.bottom.toFloat(), (255 * alpha).toInt())
        try { return super.drawChild(canvas, child, drawingTime) } finally { canvas.restoreToCount(saved) }
    }

    /** 0 while the rest runs, 1 once it is paused: the time shrinks to 85 % and turns white, "정지" becomes the yellow "계속". */
    var setTiming = false
    var restMorph = 0f
        set(value) {
            val next = value.coerceIn(0f, 1f)
            if (field == next) return
            field = next
            applyRestMorph()
        }

    /** Puts the board into the state [restMorph] and the set-to-rest fade describe. */
    fun applyRestMorph() {
        if (board != WatchBoard.REST && board != WatchBoard.TIMED) return
        val p = if (board == WatchBoard.REST) restMorph else 0f
        val t = setRestProgress
        val shrink = if (board == WatchBoard.REST) 1f else 1f - .148f * p
        listOf(value, valueGhost).forEach {
            val color = blend(boardColor, if (board == WatchBoard.REST) BOARD_WHITE else WHITE, p)
            it.setTextColor(if (t < 1f) blend(morphFrom, color, t) else color)
            it.scaleX = shrink; it.scaleY = shrink
            if (it.width > 0) { it.pivotX = it.width / 2f; it.pivotY = it.height / 2f }
        }
        chevronDown.alpha = 1f - p
        restPause.resume = p
        if (t < 1f) listOf(stepDown, stepUp, restPause, restSkip).forEach {
            it.alpha = (if (it.isEnabled) 1f else .4f) * ((t - .45f) / .55f).coerceIn(0f, 1f)
        }
    }

    /** Back to the plain state when the screen is not a board. */
    private fun resetRestMorph() {
        restMorph = 0f
        listOf(value, valueGhost).forEach { it.scaleX = 1f; it.scaleY = 1f; it.translationY = 0f }
        chevronDown.alpha = 1f
        restPause.resume = 0f
    }

    private fun blend(from: Int, to: Int, t: Float): Int = Color.rgb(
        (Color.red(from) + (Color.red(to) - Color.red(from)) * t).toInt(),
        (Color.green(from) + (Color.green(to) - Color.green(from)) * t).toInt(),
        (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t).toInt())

    private var mode = -1
    /** The counter sits left of its "/ 12회" while measuring and is centred (and wider) for the rest timer and home. */
    fun primary(mode: Int) {
        this.mode = mode
        when (mode) {
            1 -> listOf(value, valueGhost).forEach { place(it, 44, 120, 388, 300); baseline(it, null); it.letterSpacing = 0f; it.typeface = medium }
            0 -> listOf(value, valueGhost).forEach { it.letterSpacing = -4f / 176f; it.typeface = medium }
        }
        if (mode != 2) {
            resetRestMorph()
            // Leaving a board: everything it moved goes back to the measuring and home positions.
            place(clock, 116, 30, 316, 64); baseline(clock, CLOCK_BASELINE)
            place(title, 63, 74, 369, 110); baseline(title, 100.6f)
            place(subtitle, 52, 72, 380, 142); baseline(subtitle, 134.5f); subtitle.isClickable = false; subtitleFloor = 0f
            place(goal, 40, 116, 392, 184); baseline(goal, null); size(goal, 25f); goal.setTextColor(WHITE); goal.typeface = Typeface.DEFAULT_BOLD
            size(clock, 13f); size(target, 15f); size(hint, 11f); size(subtitle, 11f); size(heartRate, 18.7f); size(bpm, 10f)
            place(chevronUp, 199, CHEVRON_UP_TOP, 233, CHEVRON_UP_TOP + CHEVRON_HEIGHT); place(chevronDown, 199, CHEVRON_DOWN_TOP, 233, CHEVRON_DOWN_TOP + CHEVRON_HEIGHT)
        }
    }

    /**
     * The design's measuring row: a 204-wide number window, a 14 gap and "/ 12회", centred together. A word in
     * place of the count ("준비") sits higher, in the middle of the window.
     */
    fun layoutCount() {
        if (mode != 0) return
        val ofWidth = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 30f }.measureText(target.text.toString())
        val left = (216f - (204f + 14f + ofWidth) / 2f).toInt()
        val numeric = value.text.firstOrNull()?.isDigit() == true || value.text.toString() == "—"
        listOf(value, valueGhost).forEach { place(it, left, 140, left + 204, 320); baseline(it, if (numeric) 290f else 262f) }
        place(target, left + 218 - 6, 250, left + 218 + ofWidth.toInt() + 6, 290); baseline(target, 278.8f)
    }

    /**
     * The heart row of design 1-B: a 35.6-unit heart, 6 units, the rate (37.4 units, medium), 6 units, "bpm" (20 units),
     * centred as one group; the rate and "bpm" share the baseline at 373 and the heart is centred on the line box (359.9).
     * The row moves up 9 units while a notice stands under it, so the "p" of bpm does not run into the notice.
     */
    fun layoutMetrics() {
        val rate = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = medium; textSize = 37.4f }
        val unit = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 20f }
        val rateWidth = rate.measureText(heartRate.text.toString())
        val unitWidth = unit.measureText(bpm.text.toString())
        val showHeart = heart.visibility == VISIBLE
        val heartBox = 35.6f
        val total = (if (showHeart) heartBox + 6f else 0f) + rateWidth + 6f + unitWidth
        var x = 216f - total / 2f
        val up = if (hint.text.isNotBlank() && hint.visibility == VISIBLE) 9 else 0
        if (showHeart) { place(heart, x.toInt(), 342 - up, (x + heartBox).toInt(), 378 - up); x += heartBox + 6f }
        place(heartRate, (x - 4).toInt(), 336 - up, (x + rateWidth + 4).toInt(), 378 - up); baseline(heartRate, 373f - up)
        x += rateWidth + 6f
        place(bpm, (x - 4).toInt(), 336 - up, (x + unitWidth + 4).toInt(), 378 - up); baseline(bpm, 373f - up)
    }

    private data class StatusLine(val set: String, val weight: String?, val mode: String, val dot: Int?, val size: Int)
    private var lastStatus: StatusLine? = null

    /**
     * The status line of the measuring screen: "1세트 · 20kg · 자동 측정" where the set and the weight are bright and the
     * rest is muted (design 1); [weight] is left out for body-weight exercises. A dot in front marks a live measurement.
     */
    fun setStatusLine(set: String, weight: String?, mode: String, dot: Int?) {
        val status = StatusLine(set, weight, mode, dot, minOf(width, height))
        if (status == lastStatus) return
        subtitle.setTextColor(MUTED); size(subtitle, 11f)
        subtitle.typeface = Typeface.DEFAULT
        subtitle.setCompoundDrawablesRelative(null, null, null, null)
        val text = android.text.SpannableStringBuilder()
        if (dot != null) text.append("\u200b")
        fun bright(part: String) {
            val start = text.length; text.append(part)
            text.setSpan(android.text.style.ForegroundColorSpan(WHITE), start, text.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(android.text.style.TypefaceSpan("sans-serif-medium"), start, text.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        bright(set); text.append(" · ")
        if (weight != null) { bright(weight); text.append(" · ") }
        text.append(mode)
        if (dot != null) {
            val scale = minOf(width, height).coerceAtLeast(1) / 432f
            text.setSpan(DotSpan(dot, (9f * scale).toInt().coerceAtLeast(6), (10f * scale).toInt().coerceAtLeast(6)), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        subtitle.text = text
        lastStatus = status
    }

    /** The status line under the exercise name; a small coloured dot in front of it marks a live measurement. */
    fun setSubtitle(text: String, color: Int, dot: Int? = null, sizeSp: Float = 11f, bold: Boolean = false, medium: Boolean = false) {
        lastStatus = null
        subtitle.setTextColor(color); size(subtitle, sizeSp)
        subtitle.typeface = when { bold -> Typeface.DEFAULT_BOLD; medium -> this.medium; else -> Typeface.DEFAULT }
        subtitle.setCompoundDrawablesRelative(null, null, null, null)
        if (dot == null) subtitle.text = text
        else {
            val scale = minOf(width, height).coerceAtLeast(1) / 432f
            // A zero-width placeholder carries the dot so it stays next to the text however long the text is.
            subtitle.text = android.text.SpannableString("​$text").apply {
                setSpan(DotSpan(dot, (9f * scale).toInt().coerceAtLeast(6), (10f * scale).toInt().coerceAtLeast(6)), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    /** A tappable notice (retained counts, an update waiting for approval) shown in the hint line. */
    var noticeAction: (() -> Unit)? = null
    fun homeLayout(home: Boolean) {
        // Leave a separate line for the date even when the workout name wraps.
        val rect = if (home) android.graphics.Rect(60, 282, 372, 390) else android.graphics.Rect(102, 370, 330, 400)
        if (positions[hint] != rect) { positions[hint] = rect; hint.maxLines = if (home) 3 else 1; requestLayout() }
        baseline(hint, if (home) null else 392f)
        if (home) fitting -= hint else fitting += hint
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val side = minOf(width, height); val scale = side / 432f
        val x = (width - side) / 2f; val y = (height - side) / 2f
        if (showDivider) {
            divider.strokeWidth = 1.5f * scale
            canvas.drawLine(x + 96 * scale, y + 322.75f * scale, x + 336 * scale, y + 322.75f * scale, divider)
        }
        if (disconnectedMark) {
            val cx = x + 268f * scale
            val cy = y + (CLOCK_BASELINE - 9f) * scale
            val r = 5.5f * scale
            statusPaint.color = ORANGE
            statusPaint.strokeWidth = 2f * scale
            canvas.drawCircle(cx, cy, r, statusPaint)
            canvas.drawLine(cx - r * 1.15f, cy + r * 1.15f, cx + r * 1.15f, cy - r * 1.15f, statusPaint)
        }
    }
    companion object {
        /** Every screen puts the arrows and the clock at these places (432 grid), so the gap between them never changes. */
        const val CHEVRON_UP_TOP = 14
        const val CHEVRON_DOWN_TOP = 398
        const val CHEVRON_HEIGHT = 17
        const val CLOCK_BASELINE = 57f
        /** Light left on everything except the remaining time while a rest runs untouched. */
        const val REST_DIM_ALPHA = .35f
        const val REST_DIM_VALUE_ALPHA = .6f
        val BONE = Color.rgb(237, 232, 220)
        val SAGE = Color.rgb(99, 214, 222)
        /** Rest: a soft yellow. */
        val YELLOW = Color.rgb(255, 222, 112)
        /** Over the target: a light amber, kept distinct from the rest yellow. */
        val ORANGE = Color.rgb(255, 180, 94)
        /** The second lap of the over-target ring. */
        val DEEP_AMBER = Color.rgb(217, 121, 31)
        /** Heart-rate zone 4 stays the strong orange. */
        private val ZONE_ORANGE = Color.rgb(255, 160, 51)
        val RED = Color.rgb(229, 72, 59)
        val WHITE = Color.rgb(237, 232, 220)
        val MUTED = Color.rgb(143, 139, 130)
        /** The rest board's neutral (untinted) button grey, white and muted grey. */
        val BOARD_BUTTON = Color.rgb(43, 43, 43)
        val BOARD_WHITE = Color.rgb(242, 242, 242)
        val BOARD_MUTED = Color.rgb(140, 140, 140)
        val SOFT = Color.rgb(163, 159, 152)
        val CARD = Color.rgb(28, 27, 25)
        val HAIRLINE = Color.rgb(30, 29, 26)
        val CONTROL = Color.rgb(52, 50, 45)
        val LARGE_STEP = Color.rgb(75, 72, 65)
        val PREVIOUS_SELECTED = Color.rgb(64, 62, 58)
        val SAGE_WASH = Color.rgb(15, 42, 34)
        val TRACK = Color.rgb(27, 27, 26)
        fun zone(heartRate: Int): Int = HeartZone.of(heartRate)
        /** Same 50–100% scale as the five existing bands; not a measured/personalised maximum. */
        fun zoneGaugeFraction(heartRate: Int): Float =
            ((heartRate.toFloat() / HeartZone.ASSUMED_MAX_HEART_RATE - .5f) / .5f).coerceIn(0f, 1f)
        fun zoneColor(heartRate: Int): Int = HeartZone.color(heartRate)
    }
}

/** A filled heart that beats once per heartbeat; only the heart itself is redrawn, never the whole face. */
internal class HeartView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL_AND_STROKE; strokeJoin = Paint.Join.ROUND }
    private val path = Path()
    private var animator: ObjectAnimator? = null
    private var periodMs = 0L

    init { setLayerType(LAYER_TYPE_HARDWARE, null); visibility = INVISIBLE }

    /** Shows [bpm] in its zone colour and beats at that rate; 0 hides the heart and stops the beat. */
    fun show(bpm: Int, animate: Boolean = true) {
        if (bpm <= 0) { stop(); visibility = INVISIBLE; return }
        paint.color = WatchWorkoutFace.zoneColor(bpm)
        invalidate()
        visibility = VISIBLE
        if (!animate) {
            // During a set the heart only shows the zone colour, dimmed and still: no animator, no redraws.
            stop(); alpha = .5f
            return
        }
        alpha = 1f
        val period = (60_000L / bpm).coerceIn(300L, 1_500L)
        if (animator?.isRunning == true && kotlin.math.abs(period - periodMs) < 40) return
        periodMs = period
        animator?.cancel()
        pivotX = width / 2f; pivotY = height * 0.55f
        val beat = arrayOf(Keyframe.ofFloat(0f, 1f), Keyframe.ofFloat(.14f, 1.22f), Keyframe.ofFloat(.28f, 1f),
            Keyframe.ofFloat(.42f, 1.12f), Keyframe.ofFloat(.56f, 1f), Keyframe.ofFloat(1f, 1f))
        animator = ObjectAnimator.ofPropertyValuesHolder(this,
            PropertyValuesHolder.ofKeyframe(SCALE_X, *beat), PropertyValuesHolder.ofKeyframe(SCALE_Y, *beat.map { Keyframe.ofFloat(it.fraction, it.value as Float) }.toTypedArray())).apply {
            duration = period; repeatCount = ObjectAnimator.INFINITE; interpolator = android.view.animation.LinearInterpolator(); start()
        }
    }

    private fun stop() { animator?.cancel(); animator = null; periodMs = 0L; scaleX = 1f; scaleY = 1f }
    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        // No beating while the screen is off or the app is in the background.
        if (!isVisible) animator?.pause() else animator?.takeIf { it.isPaused }?.resume()
    }
    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        paint.strokeWidth = w * 0.05f
        path.reset()
        // Material "favorite" outline on a 24 unit grid.
        val s = minOf(w, h) / 24f
        val ox = (w - 24f * s) / 2f; val oy = (h - 24f * s) / 2f
        fun px(v: Float) = ox + v * s
        fun py(v: Float) = oy + v * s
        path.moveTo(px(12f), py(21.35f))
        path.lineTo(px(10.55f), py(20.03f))
        path.cubicTo(px(5.4f), py(15.36f), px(2f), py(12.28f), px(2f), py(8.5f))
        path.cubicTo(px(2f), py(5.42f), px(4.42f), py(3f), px(7.5f), py(3f))
        path.cubicTo(px(9.24f), py(3f), px(10.91f), py(3.81f), px(12f), py(5.09f))
        path.cubicTo(px(13.09f), py(3.81f), px(14.76f), py(3f), px(16.5f), py(3f))
        path.cubicTo(px(19.58f), py(3f), px(22f), py(5.42f), px(22f), py(8.5f))
        path.cubicTo(px(22f), py(12.28f), px(18.6f), py(15.36f), px(13.45f), py(20.04f))
        path.close()
        canvas.drawPath(path, paint)
    }
}

/** A small filled circle drawn in front of a line of text, vertically centred on the text. */
private class DotSpan(private val color: Int, private val diameter: Int, private val gap: Int) : android.text.style.ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int = diameter + gap
    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val dot = Paint(paint).apply { this.color = this@DotSpan.color; style = Paint.Style.FILL }
        canvas.drawCircle(x + diameter / 2f, y + (paint.ascent() + paint.descent()) / 2f, diameter / 2f, dot)
    }
}
