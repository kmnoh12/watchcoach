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
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.TextView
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

    /** Shrinks [view] horizontally when its text would otherwise overflow its placed box. */
    protected fun fitWidth(view: TextView) { fitting += view }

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
            val box = positions[view]?.width()?.times(scale)?.toInt()?.minus(view.compoundPaddingLeft + view.compoundPaddingRight)?.toFloat()
            if (view in fitting && box != null && box > 2f && px > 0f) {
                val target = box - 2f
                // Measured with a copy: a size written to the view's own paint keeps setTextSize from redoing its line.
                val probe = android.text.TextPaint(view.paint).apply { textSize = px }
                val wanted = android.text.Layout.getDesiredWidth(view.text, probe)
                if (wanted > target) {
                    px *= target / wanted * 0.96f
                    probe.textSize = px
                    val retry = android.text.Layout.getDesiredWidth(view.text, probe)
                    if (retry > target) px *= target / retry * 0.96f
                }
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

private val UNCHOSEN = Color.rgb(21, 21, 21)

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
    private val pausePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    /** True while opening the editor paused automatic rep counting; drawn quietly with no extra text. */
    var countingPaused = false
        set(value) { if (field != value) { field = value; invalidate() } }
    val clock = text(13f, WatchWorkoutFace.WHITE, medium = true)
    val name = text(18f, WatchWorkoutFace.BOARD_WHITE, bold = true)
    val sub = text(11f, WatchWorkoutFace.MUTED)
    val segPrevious = text(10f, WatchWorkoutFace.WHITE, bold = true)
    val segNext = text(10f, WatchWorkoutFace.MUTED, medium = true)
    private val segTrack = View(context).apply { background = round(WatchWorkoutFace.CARD, 12) }
    val finish = text(15f, WatchWorkoutFace.SAGE, bold = true).apply {
        background = round(WatchWorkoutFace.BOARD_BUTTON, 28); isClickable = true; isFocusable = true
    }
    val chevronDown = ChevronView(context, false)
    private var selected = Field.REPS
    private var shownSet = -1
    private var repsNumber = ""
    private var weightNumber = ""
    // Two chips choose what to change; one big number with − and + changes it, like the rest screen.
    private val repsChip = chip(Field.REPS)
    private val weightChip = chip(Field.WEIGHT)
    val repsValue get() = repsChip
    val weightValue get() = weightChip
    private val number = text(56f, WatchWorkoutFace.SAGE, bold = true).apply {
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        isClickable = true; isFocusable = true
        setOnClickListener { onKeypad(selected) }
    }
    private val minus = stepButton("−", -1)
    private val plus = stepButton("+", 1)

    fun stepSelected(delta: Int) = onDelta(selected, delta)

    private fun chip(field: Field) = text(14f, WatchWorkoutFace.BOARD_MUTED, bold = true).apply {
        isClickable = true; isFocusable = true
        // The first tap chooses the value, a tap on the chosen one opens the keypad.
        setOnClickListener { if (selected == field) onKeypad(field) else { selected = field; showSelection() } }
    }

    private fun stepButton(symbol: String, delta: Int) = text(24f, WatchWorkoutFace.BOARD_WHITE, bold = true).apply {
        text = symbol; background = round(WatchWorkoutFace.BOARD_BUTTON, 28); isClickable = true; isFocusable = true
        setOnClickListener { onDelta(selected, delta) }
        holdToRepeat(this) { onDelta(selected, delta) }
    }

    /** The drawn chip sits low in its view, so that the touch area above it is 48 dp on a small screen too. */
    private fun chipBackground(chosen: Boolean): android.graphics.drawable.Drawable {
        val scale = resources.displayMetrics.widthPixels / 432f
        return android.graphics.drawable.InsetDrawable(round(if (chosen) WatchWorkoutFace.BOARD_BUTTON else UNCHOSEN, 18),
            (3 * scale).roundToInt(), (20 * scale).roundToInt(), (3 * scale).roundToInt(), (4 * scale).roundToInt())
    }

    private fun showSelection() {
        val reps = selected == Field.REPS
        listOf(repsChip to reps, weightChip to !reps).forEach { (chip, chosen) ->
            chip.background = chipBackground(chosen)
            chip.setTextColor(if (chosen) WatchWorkoutFace.SAGE else WatchWorkoutFace.BOARD_MUTED)
        }
        number.text = if (reps) repsNumber else weightNumber
        listOf(minus, plus).forEach {
            it.contentDescription = if (!number.isClickable) {
                (if (reps) repsChip else weightChip).text.toString() + " " + it.text
            } else context.getString(
                if (reps) R.string.watch_edit_reps_prefix else R.string.watch_edit_weight_prefix, it.text.toString())
        }
    }

    private fun round(color: Int, radiusUnits: Int) = android.graphics.drawable.GradientDrawable().apply {
        setColor(color); cornerRadius = radiusUnits * density * 0.5f * (resources.displayMetrics.widthPixels.coerceAtLeast(1) / 432f) * 2f / density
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
        setWillNotDraw(false)
        segPrevious.setOnClickListener { onSegment(0) }; segNext.setOnClickListener { onSegment(1) }
        finish.setOnClickListener { onFinish() }
        applyMode(Mode.MEASURE)
        showSelection()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (mode != Mode.MEASURE || !countingPaused) return
        val side = minOf(width, height).toFloat()
        if (side <= 0f) return
        val k = side / 432f
        val ox = (width - side) / 2f
        val oy = (height - side) / 2f
        // Subtle yellow rim accent + crisp pause bars where the clock is hidden in measure-edit mode.
        pausePaint.style = Paint.Style.STROKE
        pausePaint.strokeWidth = 6f * k
        pausePaint.strokeCap = Paint.Cap.ROUND
        pausePaint.color = WatchWorkoutFace.YELLOW
        pausePaint.alpha = 180
        val r = 209f * k
        canvas.drawArc(RectF(width / 2f - r, height / 2f - r, width / 2f + r, height / 2f + r), -108f, 36f, false, pausePaint)
        pausePaint.style = Paint.Style.FILL
        pausePaint.alpha = 235
        val barTop = oy + 32f * k
        val barBottom = oy + 50f * k
        val barRadius = 1.6f * k
        canvas.drawRoundRect(RectF(ox + 207f * k, barTop, ox + 213f * k, barBottom), barRadius, barRadius, pausePaint)
        canvas.drawRoundRect(RectF(ox + 219f * k, barTop, ox + 225f * k, barBottom), barRadius, barRadius, pausePaint)
        pausePaint.alpha = 255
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
        placeText(clock, 116, 316, WatchWorkoutFace.CLOCK_BASELINE); placeText(name, 63, 369, 88f, fit = true)
        placeText(sub, 52, 380, if (measure) 116.5f else 90f)
        number.isClickable = true
        weightChip.visibility = VISIBLE
        sub.typeface = if (measure) Typeface.DEFAULT else Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val segTop = 102
        place(segTrack, 50, segTop, 382, segTop + 44); place(segPrevious, 54, segTop + 4, 214, segTop + 40); place(segNext, 218, segTop + 4, 378, segTop + 40)
        // While resting the previous / next switch takes a row of its own, so the editor sits lower.
        val chipTop = if (measure) 108 else 132
        place(repsChip, 93, chipTop, 213, chipTop + 80); place(weightChip, 219, chipTop, 339, chipTop + 80)
        val stepTop = if (measure) 192 else 216
        place(minus, 30, stepTop, 118, stepTop + 88); place(plus, 314, stepTop, 402, stepTop + 88)
        placeText(number, 122, 310, stepTop + 78f, fit = true)
        place(finish, 105, 297, 327, 379)
        fitWidth(repsChip); fitWidth(weightChip); fitWidth(finish)
        place(chevronDown, 199, WatchWorkoutFace.CHEVRON_DOWN_TOP, 233, WatchWorkoutFace.CHEVRON_DOWN_TOP + WatchWorkoutFace.CHEVRON_HEIGHT)
    }

    /** Speed and grade (or level and watts) in the places of reps and weight; a single value stands alone in the middle. */
    fun bindCardio(exercise: String, setNumber: Int, first: String, second: String?, firstNumber: String, secondNumber: String?,
                   finishText: String, canFinish: Boolean) {
        bindSet(exercise, setNumber, finishText, canFinish)
        number.isClickable = false // Changed in steps; there is no keypad for it.
        repsNumber = firstNumber; weightNumber = secondNumber.orEmpty()
        repsChip.text = first; weightChip.text = second.orEmpty()
        if (second == null) {
            selected = Field.REPS
            weightChip.visibility = GONE
            place(repsChip, 156, 108, 276, 188)
        }
        showSelection()
    }

    private fun show(reps: String, weight: String, weightUnit: String) {
        repsNumber = reps; weightNumber = weight
        val language = context.resources.configuration.locales[0].language
        val repsSeparator = if (language in setOf("ko", "ja", "zh")) "" else " "
        val weightSeparator = if (language in setOf("ko", "en")) "" else " "
        repsChip.text = reps + repsSeparator + context.countText(R.plurals.watch_unit_reps_short, reps.toIntOrNull() ?: 0)
        weightChip.text = weight + weightSeparator + weightUnit
        showSelection()
    }

    fun bindMeasure(exercise: String, setNumber: Int, reps: String, weight: String, finishText: String, canFinish: Boolean, weightUnit: String = "kg", countingPaused: Boolean = false) {
        this.countingPaused = countingPaused
        bindSet(exercise, setNumber, finishText, canFinish)
        show(reps, weight, weightUnit)
    }

    private fun bindSet(exercise: String, setNumber: Int, finishText: String, canFinish: Boolean) {
        if (setNumber != shownSet) { shownSet = setNumber; selected = Field.REPS }
        name.text = exercise; sub.text = context.getString(R.string.watch_edit_set_sub, setNumber); sub.setTextColor(WatchWorkoutFace.MUTED)
        finish.text = finishText; requestLayout(); finish.alpha = if (canFinish) 1f else .4f; finish.isEnabled = canFinish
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
        show(reps, weight, weightUnit)
    }
}

/** The page below the counter while measuring: heart rate with its zone, workout time and finished sets. */
internal class AuxPageView(context: Context) : Grid432(context) {
    val zoneBar = place(ZoneBar(context), 0, 0, 432, 432)
    val clock = placeText(text(13f, WatchWorkoutFace.WHITE, medium = true), 116, 316, WatchWorkoutFace.CLOCK_BASELINE)
    val elapsed = placeText(text(18f, WatchWorkoutFace.BONE, medium = true), 82, 204, 140f)
    val sets = placeText(text(18f, WatchWorkoutFace.BONE, medium = true), 228, 350, 140f)
    private val elapsedLabel = placeText(text(9f, WatchWorkoutFace.MUTED), 82, 204, 101f).apply { text = context.getString(R.string.watch_elapsed_label) }
    private val setsLabel = placeText(text(9f, WatchWorkoutFace.MUTED), 228, 350, 101f).apply { text = context.getString(R.string.watch_completed_sets_label) }
    private val verticalRule = place(View(context).apply { setBackgroundColor(WatchWorkoutFace.HAIRLINE) }, 215, 88, 217, 148)
    private val horizontalRule = place(View(context).apply { setBackgroundColor(WatchWorkoutFace.HAIRLINE) }, 86, 165, 346, 167)
    val heartRate = placeText(text(48f, WatchWorkoutFace.BONE, medium = true).apply { letterSpacing = -3f / 96f }, 142, 338, 280f, fit = true)
    private val heart = place(HeartView(context), 91, 226, 133, 268)
    val zoneLabel = placeText(text(12f, WatchWorkoutFace.MUTED, medium = true), 116, 316, 345f)
    val chevronUp = place(ChevronView(context, true), 199, WatchWorkoutFace.CHEVRON_UP_TOP, 233, WatchWorkoutFace.CHEVRON_UP_TOP + WatchWorkoutFace.CHEVRON_HEIGHT)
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
