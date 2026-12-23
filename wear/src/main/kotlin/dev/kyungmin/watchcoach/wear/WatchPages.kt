package dev.kyungmin.watchcoach.wear

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/** A page laid out on the 432-unit round design grid, so every position matches the design sheet. */
internal open class Grid432(context: Context) : FrameLayout(context) {
    protected val positions = LinkedHashMap<View, android.graphics.Rect>()
    private val designSp = HashMap<TextView, Float>()
    /** Text placed by its baseline on the design grid, the way the design sheet's line-height:1 boxes put it. */
    private val baselines = HashMap<TextView, Float>()
    /** Text that shrinks to fit its box width instead of being cut off. */
    private val fitting = HashSet<TextView>()
    protected val density get() = resources.displayMetrics.density

    fun <T : View> place(view: T, l: Int, t: Int, r: Int, b: Int): T {
        val rect = android.graphics.Rect(l, t, r, b)
        if (positions[view] != rect) { positions[view] = rect; requestLayout() }
        if (view.parent == null) addView(view, LayoutParams(1, 1))
        return view
    }

    /**
     * Puts a line of text between [l] and [r] with its baseline at [baseline] design units. The box itself is
     * always tall enough for the whole line, so the bottom of Korean glyphs is never cut.
     */
    fun <T : TextView> placeText(view: T, l: Int, r: Int, baseline: Float, fit: Boolean = false): T {
        if (baselines[view] != baseline) { baselines[view] = baseline; requestLayout() }
        if (fit) fitting += view else fitting -= view
        return place(view, l, baseline.toInt() - 40, r, baseline.toInt() + 20)
    }

    /** Changes a text's size, in design units of the 432 grid (the design sheet's `calc(var(--u)*N)`). */
    fun sizeUnits(view: TextView, units: Float) {
        if (designSp[view] != units / 2f) { designSp[view] = units / 2f; requestLayout() }
    }

    fun text(sp: Float, color: Int, bold: Boolean = false, medium: Boolean = false, gravity: Int = Gravity.CENTER) = TextView(context).apply {
        textSize = sp; designSp[this] = sp; setTextColor(color); this.gravity = gravity; includeFontPadding = false
        typeface = when { medium -> Typeface.create("sans-serif-medium", Typeface.NORMAL); bold -> Typeface.DEFAULT_BOLD; else -> Typeface.DEFAULT }
        maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val scale = minOf(measuredWidth, measuredHeight) / 432f
        designSp.forEach { (view, sp) ->
            var px = sp * 2f * scale
            val box = positions[view]?.width()?.times(scale)
            if (view in fitting && box != null && box > 0f && px > 0f) {
                view.paint.textSize = px
                val wanted = android.text.Layout.getDesiredWidth(view.text, view.paint)
                if (wanted > box) px *= box / wanted * 0.98f
            }
            view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px)
        }
        positions.forEach { (view, rect) ->
            var height = (rect.height() * scale).toInt()
            // A line of text needs about 1.4 times its size; a tighter box would cut the bottom of Korean glyphs.
            if (view is TextView) height = maxOf(height, (view.textSize * 1.4f).toInt())
            if (view is TextView && view in baselines) height = (view.textSize * 1.6f).toInt()
            view.measure(MeasureSpec.makeMeasureSpec((rect.width() * scale).toInt(), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val side = minOf(width, height); val scale = side / 432f
        val offsetX = (width - side) / 2; val offsetY = (height - side) / 2
        positions.forEach { (view, rect) ->
            val l = offsetX + (rect.left * scale).toInt(); val r = offsetX + (rect.right * scale).toInt()
            val baseline = baselines[view]
            if (view is TextView && baseline != null) {
                val t = (offsetY + baseline * scale - view.baseline).roundToInt()
                view.layout(l, t, r, t + view.measuredHeight)
            } else if (view is TextView) {
                val centreY = offsetY + rect.centerY() * scale
                val half = view.measuredHeight / 2f
                view.layout(l, (centreY - half).toInt(), r, (centreY + half).toInt())
            } else view.layout(l, offsetY + (rect.top * scale).toInt(), r, offsetY + (rect.bottom * scale).toInt())
        }
    }
}

/** The thin up or down arrow that tells which neighbouring page exists. */
internal class ChevronView(context: Context, private val up: Boolean) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = WatchWorkoutFace.SOFT; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    var tint: Int
        get() = paint.color
        set(value) { if (paint.color != value) { paint.color = value; invalidate() } }
    override fun onDraw(canvas: Canvas) {
        // The design draws a 24 x 12 glyph scaled to the view; strokes are 2.4 units of that glyph.
        val k = width / 24f
        paint.strokeWidth = 2.4f * k
        val path = Path()
        if (up) { path.moveTo(4 * k, 9.5f * k); path.lineTo(12 * k, 3 * k); path.lineTo(20 * k, 9.5f * k) }
        else { path.moveTo(4 * k, 2.5f * k); path.lineTo(12 * k, 9 * k); path.lineTo(20 * k, 2.5f * k) }
        canvas.drawPath(path, paint)
    }
}

/**
 * The rest-time control: a rounded bar with a "10초" knob. Pushing the knob right adds ten seconds each time,
 * left removes ten and the knob springs back; tapping the left or right end does the same.
 */
internal class JogBar(context: Context) : View(context) {
    var accent = WatchWorkoutFace.YELLOW
    var stopwatch = false
    var showingCountdown = false
        set(value) { if (field == value) return; field = value; updateDescription(); invalidate() }
    var centerLabel = context.getString(R.string.watch_step_10s)
        set(value) {
            if (field == value) return
            field = value
            updateDescription()
            invalidate()
        }
    private fun updateDescription() {
        contentDescription = when {
            stopwatch -> context.getString(R.string.watch_jog_hold_desc, centerLabel)
            !showingCountdown -> context.getString(R.string.watch_jog_rest_10s_desc)
            else -> context.getString(R.string.watch_jog_left_10s_desc, centerLabel)
        }
    }
    var labelOpacity = 1f
        set(value) { if (field == value) return; field = value; invalidate() }
    var onStep: (Int) -> Unit = {}
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WatchWorkoutFace.CARD }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WatchWorkoutFace.MUTED; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var offset = 0f
    private var startX = 0f
    private var moved = false
    private var armed = true
    private var back: ValueAnimator? = null

    fun stopUiAnimation() {
        back?.cancel()
        offset = 0f
        invalidate()
    }

    private fun u() = width / 336f // the bar is 336 design units wide (design 4a)

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (stopwatch) return false
        if (!isEnabled) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { back?.cancel(); startX = e.x; moved = false; armed = true; parent?.requestDisallowInterceptTouchEvent(true); return true }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - startX
                if (abs(dx) > slop) moved = true
                if (!moved) return true
                offset = dx.coerceIn(-70f * u(), 70f * u())
                if (armed && abs(offset) >= 48f * u()) {
                    armed = false
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onStep(if (offset > 0) 10 else -10)
                } else if (!armed && abs(offset) <= 22f * u()) armed = true
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!moved && e.actionMasked == MotionEvent.ACTION_UP) {
                    val third = width / 3f
                    val delta = when { e.x < third -> -10; e.x > width - third -> 10; else -> 0 }
                    if (delta != 0) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); onStep(delta); nudge(delta) }
                    performClick()
                }
                springBack()
            }
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    private fun nudge(delta: Int) { offset = (if (delta > 0) 26f else -26f) * u(); invalidate() }

    private fun springBack() {
        back?.cancel()
        back = ValueAnimator.ofFloat(offset, 0f).apply {
            duration = 160; interpolator = PathInterpolator(.4f, 0f, .2f, 1f)
            addUpdateListener { offset = it.animatedValue as Float; invalidate() }; start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val k = u()
        val cy = height / 2f
        // Design 4a: an 80-unit bar with 22-unit corners; the sign glyphs are 46 units, set 26 units from the ends.
        canvas.drawRoundRect(RectF(0f, cy - 40 * k, width.toFloat(), cy + 40 * k), 22 * k, 22 * k, track)
        glyph.textSize = 46 * k
        // A line-height:1 box of size S centred on the bar puts the baseline 0.841 S below its top: 15.7 units under the centre.
        val gy = cy + 15.7f * k
        glyph.textAlign = Paint.Align.LEFT; if (!stopwatch) canvas.drawText("−", 26 * k, gy, glyph)
        glyph.textAlign = Paint.Align.RIGHT; if (!stopwatch) canvas.drawText("+", width - 26 * k, gy, glyph)
        val active = abs(offset) > 1f
        knob.color = if (active) accent else WatchWorkoutFace.CONTROL
        label.color = if (active) Color.rgb(36, 26, 0) else if (showingCountdown) WatchWorkoutFace.SAGE else WatchWorkoutFace.WHITE
        label.alpha = (255 * labelOpacity).toInt().coerceIn(0, 255)
        label.textSize = 36 * k
        val cx = width / 2f + offset
        canvas.drawRoundRect(RectF(cx - 70 * k, cy - 34 * k, cx + 70 * k, cy + 34 * k), 17 * k, 17 * k, knob)
        canvas.drawText(centerLabel, cx, cy + 12.3f * k, label)
    }
}

/** Lower half of the bezel: five zone bands and a pointer driven by the actual heart rate. */
internal class ZoneBar(context: Context) : View(context) {
    private val emphasis = FloatArray(5)
    private var fraction = 0f
    private var markerOpacity = 0f
    private var transition: ValueAnimator? = null
    private var lastHeart = 0
    var zone = 0
        private set

    fun bind(heart: Int) {
        if (lastHeart == heart) return
        lastHeart = heart
        zone = WatchWorkoutFace.zone(heart)
        contentDescription = if (zone == 0) context.getString(R.string.watch_hr_zone_none) else context.getString(R.string.watch_hr_zone, zone)
        transition?.cancel()
        val start = emphasis.copyOf()
        val from = fraction
        val fromOpacity = markerOpacity
        val target = FloatArray(5) { if (it + 1 == zone) 1f else 0f }
        val to = WatchWorkoutFace.zoneGaugeFraction(heart)
        val opacity = if (zone == 0) 0f else 1f
        fun apply(f: Float) {
            emphasis.indices.forEach { i -> emphasis[i] = start[i] + (target[i] - start[i]) * f }
            fraction = from + (to - from) * f
            markerOpacity = fromOpacity + (opacity - fromOpacity) * f
            invalidate()
        }
        if (!isAttachedToWindow || width == 0 || !ValueAnimator.areAnimatorsEnabled()) { apply(1f); return }
        transition = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320L
            interpolator = PathInterpolator(.2f, 0f, 0f, 1f)
            addUpdateListener { apply(it.animatedValue as Float) }
            start()
        }
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val k = minOf(width, height) / 432f
        val ox = (width - 432f * k) / 2f
        val oy = (height - 432f * k) / 2f
        canvas.save(); canvas.translate(ox, oy); canvas.scale(k, k)
        val oval = RectF(22f, 22f, 410f, 410f)
        paint.style = Paint.Style.STROKE; paint.strokeCap = Paint.Cap.ROUND; paint.strokeWidth = 10f
        for (i in 0 until 5) {
            paint.color = WatchWorkoutFace.zoneColor(ZONE_SAMPLE_BPM[i])
            paint.alpha = (64 + 191 * emphasis[i]).roundToInt()
            canvas.drawArc(oval, 178.5f - i * 36f, -33f, false, paint)
        }
        if (markerOpacity > 0f) {
            val angle = Math.toRadians((180f - 180f * fraction).toDouble())
            val x = 216f + 194f * kotlin.math.cos(angle).toFloat()
            val y = 216f + 194f * kotlin.math.sin(angle).toFloat()
            paint.style = Paint.Style.FILL
            paint.color = Color.BLACK; paint.alpha = (255 * markerOpacity).roundToInt()
            canvas.drawCircle(x, y, 10f, paint)
            paint.color = WatchWorkoutFace.BONE; paint.alpha = (255 * markerOpacity).roundToInt()
            canvas.drawCircle(x, y, 7f, paint)
        }
        canvas.restore()
    }
    fun stopUiAnimation() { transition?.end(); transition = null }

    override fun onDetachedFromWindow() {
        stopUiAnimation()
        super.onDetachedFromWindow()
    }
    private companion object { val ZONE_SAMPLE_BPM = intArrayOf(100, 120, 140, 160, 180) }
}

/** The set editor: the current set while measuring, or the set just finished / the next one while resting. */
internal class EditPageView(context: Context) : Grid432(context) {
    enum class Mode { MEASURE, REST }
    enum class Field { REPS, WEIGHT }
    var onDelta: (Field, Int) -> Unit = { _, _ -> }
    var onKeypad: (Field) -> Unit = {}
    var onFinish: () -> Unit = {}
    var onSegment: (Int) -> Unit = {}

    private var mode = Mode.MEASURE
    private val handler = Handler(Looper.getMainLooper())
    val clock = text(13f, WatchWorkoutFace.WHITE, medium = true)
    val name = text(15f, WatchWorkoutFace.WHITE, bold = true)
    val sub = text(11f, WatchWorkoutFace.MUTED)
    val segPrevious = text(10f, WatchWorkoutFace.WHITE, bold = true)
    val segNext = text(10f, WatchWorkoutFace.MUTED, medium = true)
    private val segTrack = View(context).apply { background = round(WatchWorkoutFace.CARD, 12) }
    val finish = text(12f, Color.rgb(23, 22, 18), bold = true).apply { background = round(WatchWorkoutFace.BONE, 14) }
    val chevronDown = ChevronView(context, false)
    private val repsRow = Row(Field.REPS)
    private val weightRow = Row(Field.WEIGHT)
    val repsValue get() = repsRow.value
    val weightValue get() = weightRow.value

    private fun round(color: Int, radiusUnits: Int) = android.graphics.drawable.GradientDrawable().apply {
        setColor(color); cornerRadius = radiusUnits * density * 0.5f * (resources.displayMetrics.widthPixels.coerceAtLeast(1) / 432f) * 2f / density
    }

    private inner class Row(val field: Field) {
        val value = text(15.5f, WatchWorkoutFace.WHITE, medium = true).apply {
            background = round(WatchWorkoutFace.CARD, 12); isClickable = true; isFocusable = true
            setOnClickListener { onKeypad(field) }
        }
        val buttons = listOf(-5, -1, 1, 5).map { delta ->
            text(11f, WatchWorkoutFace.BONE).apply { typeface = Typeface.create(Typeface.DEFAULT, 600, false) }.also { b ->
                b.text = when (delta) { -5 -> "−5"; -1 -> "−"; 1 -> "+"; else -> "+5" }
                b.background = round(if (abs(delta) == 5) WatchWorkoutFace.LARGE_STEP else WatchWorkoutFace.CONTROL, 12)
                b.isClickable = true; b.isFocusable = true
                b.contentDescription = context.getString(
                    if (field == Field.REPS) R.string.watch_edit_reps_prefix else R.string.watch_edit_weight_prefix,
                    b.text.toString(),
                )
                b.setOnClickListener { onDelta(field, delta) }
                holdToRepeat(b) { onDelta(field, delta) }
            }
        }
    }

    /** A long press keeps repeating the step, quickly enough to cover a large change. */
    fun stopUiAnimations() {
        handler.removeCallbacksAndMessages(null)
    }

    private fun holdToRepeat(view: View, step: () -> Unit) {
        var repeating = false
        val tick = object : Runnable { override fun run() { repeating = true; step(); handler.postDelayed(this, 90) } }
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { repeating = false; v.isPressed = true; handler.postDelayed(tick, 450); true }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(tick); v.isPressed = false
                    if (!repeating) v.performClick(); true
                }
                MotionEvent.ACTION_CANCEL -> { handler.removeCallbacks(tick); v.isPressed = false; true }
                else -> true
            }
        }
    }

    init {
        setBackgroundColor(Color.BLACK)
        segPrevious.setOnClickListener { onSegment(0) }; segNext.setOnClickListener { onSegment(1) }
        finish.setOnClickListener { onFinish() }
        applyMode(Mode.MEASURE)
    }

    fun applyMode(newMode: Mode) {
        mode = newMode
        val measure = newMode == Mode.MEASURE
        clock.visibility = if (measure) GONE else VISIBLE
        name.visibility = if (measure) VISIBLE else GONE
        segTrack.visibility = if (measure) GONE else VISIBLE
        segPrevious.visibility = segTrack.visibility; segNext.visibility = segTrack.visibility
        finish.visibility = if (measure) VISIBLE else GONE
        // Baselines from the design sheet (top + 0.841 x size).
        placeText(clock, 116, 316, 63.9f); placeText(name, 63, 369, 83.2f, fit = true)
        placeText(sub, 52, 380, if (measure) 116.5f else 94.5f)
        sub.typeface = if (measure) Typeface.DEFAULT else Typeface.create("sans-serif-medium", Typeface.NORMAL)
        place(segTrack, 50, 108, 382, 152); place(segPrevious, 54, 112, 214, 148); place(segNext, 218, 112, 378, 148)
        val firstTop = if (measure) 134 else 166; val secondTop = if (measure) 206 else 238
        layoutRow(repsRow, firstTop); layoutRow(weightRow, secondTop)
        place(finish, 76, 298, 356, 362)
        place(chevronDown, 199, 398, 233, 415)
    }

    private fun layoutRow(row: Row, top: Int) {
        val h = 62
        var x = 38
        place(row.buttons[0], x, top, x + 62, top + h); x += 70
        place(row.buttons[1], x, top, x + 62, top + h); x += 70
        place(row.value, x, top, x + 76, top + h); x += 84
        place(row.buttons[2], x, top, x + 62, top + h); x += 70
        place(row.buttons[3], x, top, x + 62, top + h)
    }

    /** Shows a value as a large number with a small unit, e.g. 12 회, 20 kg, 105 kg. */
    private fun show(view: TextView, number: String, unit: String) {
        view.text = SpannableStringBuilder(number).apply {
            // The design keeps 4 units between the number and its unit.
            val gap = length; append(Moment.GAP); setSpan(GapSpan(4f / 31f), gap, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val start = length
            append(unit)
            setSpan(RelativeSizeSpan(0.52f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(WatchWorkoutFace.MUTED), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    fun bindMeasure(exercise: String, setNumber: Int, reps: String, weight: String, finishText: String, canFinish: Boolean, weightUnit: String = "kg") {
        name.text = exercise; sub.text = context.getString(R.string.watch_edit_set_sub, setNumber); sub.setTextColor(WatchWorkoutFace.MUTED)
        show(repsRow.value, reps, context.getString(R.string.watch_unit_reps_short)); show(weightRow.value, weight, weightUnit)
        finish.text = finishText; finish.alpha = if (canFinish) 1f else .4f; finish.isEnabled = canFinish
    }

    fun bindRest(left: String, clockText: String, previousLabel: String, nextLabel: String, selected: Int, reps: String, weight: String, weightUnit: String = "kg") {
        clock.text = clockText
        sub.text = left; sub.setTextColor(WatchWorkoutFace.YELLOW)
        segPrevious.text = previousLabel; segNext.text = nextLabel
        val onFirst = selected == 0
        segPrevious.setTextColor(if (onFirst) WatchWorkoutFace.BONE else WatchWorkoutFace.MUTED)
        segNext.setTextColor(if (onFirst) WatchWorkoutFace.MUTED else WatchWorkoutFace.SAGE)
        segPrevious.typeface = Typeface.create(Typeface.DEFAULT, if (onFirst) 700 else 500, false)
        segNext.typeface = Typeface.create(Typeface.DEFAULT, if (onFirst) 500 else 700, false)
        segPrevious.background = if (onFirst) round(WatchWorkoutFace.PREVIOUS_SELECTED, 9) else null
        segNext.background = if (onFirst) null else round(WatchWorkoutFace.SAGE_WASH, 9)
        show(repsRow.value, reps, context.getString(R.string.watch_unit_reps_short)); show(weightRow.value, weight, weightUnit)
    }
}

/** The page below the counter while measuring: heart rate with its zone, workout time and finished sets. */
internal class AuxPageView(context: Context) : Grid432(context) {
    val zoneBar = place(ZoneBar(context), 0, 0, 432, 432)
    val clock = placeText(text(13f, WatchWorkoutFace.WHITE, medium = true), 116, 316, 63.9f)
    val elapsed = placeText(text(18f, WatchWorkoutFace.BONE, medium = true), 82, 204, 140f)
    val sets = placeText(text(18f, WatchWorkoutFace.BONE, medium = true), 228, 350, 140f)
    private val elapsedLabel = placeText(text(9f, WatchWorkoutFace.MUTED), 82, 204, 101f).apply { text = context.getString(R.string.watch_elapsed_label) }
    private val setsLabel = placeText(text(9f, WatchWorkoutFace.MUTED), 228, 350, 101f).apply { text = context.getString(R.string.watch_completed_sets_label) }
    private val verticalRule = place(View(context).apply { setBackgroundColor(WatchWorkoutFace.HAIRLINE) }, 215, 88, 217, 148)
    private val horizontalRule = place(View(context).apply { setBackgroundColor(WatchWorkoutFace.HAIRLINE) }, 86, 165, 346, 167)
    val heartRate = placeText(text(48f, WatchWorkoutFace.BONE, medium = true).apply { letterSpacing = -3f / 96f }, 142, 338, 280f, fit = true)
    private val heart = place(HeartView(context), 91, 226, 133, 268)
    val zoneLabel = placeText(text(12f, WatchWorkoutFace.MUTED, medium = true), 116, 316, 345f)
    val chevronUp = place(ChevronView(context, true), 199, 14, 233, 31)
    private var colorTransition: ValueAnimator? = null
    init { setBackgroundColor(Color.BLACK) }
    fun stopUiAnimations() {
        colorTransition?.end(); colorTransition = null
        zoneBar.stopUiAnimation()
        heart.show(0)
    }

    override fun onDetachedFromWindow() {
        stopUiAnimations()
        super.onDetachedFromWindow()
    }

    fun bind(heart: Int, elapsedText: String, finishedSets: Int, clockText: String) {
        clock.text = clockText
        val zone = WatchWorkoutFace.zone(heart)
        val color = if (zone == 0) WatchWorkoutFace.MUTED else WatchWorkoutFace.zoneColor(heart)
        heartRate.text = if (heart > 0) heart.toString() else "—"
        heartRate.contentDescription = if (heart > 0) "$heart bpm" else context.getString(R.string.watch_hr_none)
        heartRate.setTextColor(if (heart > 0) WatchWorkoutFace.BONE else WatchWorkoutFace.MUTED)
        this.heart.show(heart)
        if (zoneBar.zone != zone) {
            colorTransition?.cancel()
            if (isAttachedToWindow && ValueAnimator.areAnimatorsEnabled()) {
                colorTransition = ValueAnimator.ofArgb(zoneLabel.currentTextColor, color).apply {
                    duration = 320L
                    interpolator = PathInterpolator(.2f, 0f, 0f, 1f)
                    addUpdateListener { zoneLabel.setTextColor(it.animatedValue as Int) }
                    start()
                }
            } else zoneLabel.setTextColor(color)
        }
        zoneLabel.text = if (zone == 0) "" else zoneLabel.context.getString(R.string.watch_hr_zone, zone)
        zoneBar.bind(heart)
        elapsed.text = elapsedText; sets.text = finishedSets.toString()
    }
}
