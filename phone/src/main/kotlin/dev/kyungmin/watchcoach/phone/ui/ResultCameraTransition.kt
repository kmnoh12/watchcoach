package dev.kyungmin.watchcoach.phone.ui

import android.graphics.Bitmap
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Visual metrics for the current aspect ratio or intermediate swipe position. */
internal data class ResultCameraRatioMetrics(
    val frameHeight: Float,
    val imageWidth: Float,
    val safeHeight: Float,
)

internal fun ResultPhotoRatio.metrics(): ResultCameraRatioMetrics =
    ResultCameraRatioMetrics(frameHeight, imageWidth, safeHeight)

internal fun mixFloat(a: Float, b: Float, t: Float): Float = a + (b - a) * t

internal fun interpolateRatioMetrics(position: Float): ResultCameraRatioMetrics {
    val entries = ResultPhotoRatio.entries
    val maxIndex = entries.lastIndex
    val clamped = position.coerceIn(0f, maxIndex.toFloat())
    val lo = floor(clamped).toInt().coerceIn(0, maxIndex)
    val hi = min(lo + 1, maxIndex)
    val frac = clamped - lo
    val a = entries[lo]
    val b = entries[hi]
    return ResultCameraRatioMetrics(
        frameHeight = mixFloat(a.frameHeight, b.frameHeight, frac),
        imageWidth = mixFloat(a.imageWidth, b.imageWidth, frac),
        safeHeight = mixFloat(a.safeHeight, b.safeHeight, frac),
    )
}

internal fun interpolateRatioMetricsDirect(
    from: ResultCameraRatioMetrics,
    to: ResultCameraRatioMetrics,
    t: Float,
): ResultCameraRatioMetrics = ResultCameraRatioMetrics(
    frameHeight = mixFloat(from.frameHeight, to.frameHeight, t),
    imageWidth = mixFloat(from.imageWidth, to.imageWidth, t),
    safeHeight = mixFloat(from.safeHeight, to.safeHeight, t),
)

/** Converts horizontal finger travel into a continuous ratio-strip position with gentle edge rubber-banding. */
internal fun applyRatioSwipeDelta(
    startPosition: Float,
    dx: Float,
    swipeSpanPx: Float,
    maxIndex: Int = ResultPhotoRatio.entries.lastIndex,
): Float {
    val raw = startPosition - dx / swipeSpanPx.coerceAtLeast(1f)
    return when {
        raw < 0f -> (raw * 0.25f).coerceAtLeast(-0.25f)
        raw > maxIndex -> (maxIndex + (raw - maxIndex) * 0.25f).coerceAtMost(maxIndex + 0.25f)
        else -> raw
    }
}

/** Picks the snapped target ratio index when a horizontal ratio swipe ends. */
internal fun resolveSwipeTargetRatio(
    startIndex: Int,
    currentPosition: Float,
    velocityXPxPerSec: Float,
    flingThresholdPxPerSec: Float,
    maxIndex: Int = ResultPhotoRatio.entries.lastIndex,
): Int {
    if (velocityXPxPerSec < -flingThresholdPxPerSec) return (startIndex + 1).coerceAtMost(maxIndex)
    if (velocityXPxPerSec > flingThresholdPxPerSec) return (startIndex - 1).coerceAtLeast(0)
    val clamped = currentPosition.coerceIn(0f, maxIndex.toFloat())
    val delta = clamped - startIndex
    return when {
        abs(delta) >= 0.5f -> clamped.roundToInt().coerceIn(0, maxIndex)
        delta >= 0.30f -> (startIndex + 1).coerceAtMost(maxIndex)
        delta <= -0.30f -> (startIndex - 1).coerceAtLeast(0)
        else -> startIndex.coerceIn(0, maxIndex)
    }
}

/**
 * Stage geometry that depends ONLY on view dimensions and density.
 * PreviewView stays laid out at [basePreviewWidth] x [basePreviewHeight] so ratio changes and
 * open/close transitions never trigger requestLayout() or TextureView surface reallocation.
 */
internal data class ResultCameraStageGeometry(
    val stageWidth: Float,
    val stageHeight: Float,
    val stageTop: Float,
    val stageCenterX: Float,
    val stageCenterY: Float,
    val basePreviewWidth: Int,
    val basePreviewHeight: Int,
    val basePreviewLeft: Int,
    val basePreviewTop: Int,
) {
    val stageBottom: Float get() = stageTop + stageHeight
    val basePreviewCenterX: Float get() = basePreviewLeft + basePreviewWidth / 2f
    val basePreviewCenterY: Float get() = basePreviewTop + basePreviewHeight / 2f
}

internal data class ResultCameraFrameGeometry(
    val frame: RectF,
    val image: RectF,
    val previewScaleX: Float,
    val previewScaleY: Float,
    val previewTranslationX: Float,
    val previewTranslationY: Float,
)

internal fun computeStageGeometry(
    viewWidth: Int,
    viewHeight: Int,
    density: Float,
): ResultCameraStageGeometry {
    val w = (viewWidth - 22f * density).coerceAtLeast(1f)
    // Preserve the 9:16 stage; scale the complete camera composition on short screens.
    val scale = min(
        1f,
        (viewHeight - (ResultCameraTop + ResultCameraControls) * density) / (w * 16f / 9f),
    ).coerceAtLeast(0.1f)
    val stageWidth = w * scale
    val stageHeight = stageWidth * 16f / 9f
    val stageTop = ResultCameraTop * density
    val stageCenterX = viewWidth / 2f
    val stageCenterY = stageTop + stageHeight / 2f
    val basePreviewWidth = (stageWidth * ResultPhotoRatio.PORTRAIT.imageWidth).roundToInt().coerceAtLeast(1)
    val basePreviewHeight = (basePreviewWidth * 4f / 3f).roundToInt().coerceAtLeast(1)
    val basePreviewLeft = (stageCenterX - basePreviewWidth / 2f).roundToInt()
    val basePreviewTop = (stageCenterY - basePreviewHeight / 2f).roundToInt()
    return ResultCameraStageGeometry(
        stageWidth = stageWidth,
        stageHeight = stageHeight,
        stageTop = stageTop,
        stageCenterX = stageCenterX,
        stageCenterY = stageCenterY,
        basePreviewWidth = basePreviewWidth,
        basePreviewHeight = basePreviewHeight,
        basePreviewLeft = basePreviewLeft,
        basePreviewTop = basePreviewTop,
    )
}

internal fun computeFrameGeometry(
    stage: ResultCameraStageGeometry,
    cardLeft: Float,
    cardTop: Float,
    cardRight: Float,
    cardBottom: Float,
    progress: Float,
    frameRatio: Float,
    imageRatio: Float,
    frameOut: RectF = RectF(),
    imageOut: RectF = RectF(),
): ResultCameraFrameGeometry {
    val fw = stage.stageWidth
    val fh = fw * frameRatio
    val cardWidth = (cardRight - cardLeft).coerceAtLeast(0f)
    val cardHeight = (cardBottom - cardTop).coerceAtLeast(0f)
    val factor = if (fw > 0f && cardWidth > 0f) cardWidth / fw else 1f
    val f = mixFloat(factor, 1f, progress)
    val frameW = fw * f
    val frameH = fh * f
    val cx = if (cardWidth > 0f && cardHeight > 0f) {
        mixFloat((cardLeft + cardRight) / 2f, stage.stageCenterX, progress)
    } else {
        stage.stageCenterX
    }
    val cy = if (cardWidth > 0f && cardHeight > 0f) {
        mixFloat((cardTop + cardBottom) / 2f, stage.stageCenterY, progress)
    } else {
        stage.stageCenterY
    }
    frameOut.set(cx - frameW / 2f, cy - frameH / 2f, cx + frameW / 2f, cy + frameH / 2f)
    val iw = fw * imageRatio * f
    val ih = iw * 4f / 3f
    imageOut.set(cx - iw / 2f, cy - ih / 2f, cx + iw / 2f, cy + ih / 2f)
    val scaleX = iw / stage.basePreviewWidth.toFloat()
    val scaleY = ih / stage.basePreviewHeight.toFloat()
    val tx = cx - stage.basePreviewCenterX
    val ty = cy - stage.basePreviewCenterY
    return ResultCameraFrameGeometry(
        frame = frameOut,
        image = imageOut,
        previewScaleX = scaleX,
        previewScaleY = scaleY,
        previewTranslationX = tx,
        previewTranslationY = ty,
    )
}

/** Maps a touch point in ResultCameraView coordinates into the fixed-size PreviewView local space. */
internal fun mapTouchToPreviewLocal(
    x: Float,
    y: Float,
    image: RectF,
    previewWidth: Int,
    previewHeight: Int,
): Pair<Float, Float> {
    val localX = ((x - image.left) / image.width().coerceAtLeast(1f)) * previewWidth
    val localY = ((y - image.top) / image.height().coerceAtLeast(1f)) * previewHeight
    return localX to localY
}

internal enum class CameraOpenState { CLOSED, OPENING, OPEN, CLOSING }

/**
 * Pure state machine coordinating CameraX bind/rebind, lens switching, and open/close transitions.
 * Eliminates redundant unbind/rebind on close and prevents front/back desync under rapid taps.
 */
internal class CameraBindingCoordinator {
    var openState: CameraOpenState = CameraOpenState.CLOSED
        private set
    var boundFront: Boolean? = null
        private set
    var desiredFront: Boolean = false
        private set
    var bindingInFlight: Boolean = false
        private set
    private var pendingRebind: Boolean = false
    var released: Boolean = false
        private set

    val activeFront: Boolean get() = boundFront ?: desiredFront
    val isInteractive: Boolean get() = openState == CameraOpenState.OPENING || openState == CameraOpenState.OPEN
    val isOpenOrTransitioning: Boolean get() = openState != CameraOpenState.CLOSED

    /** Returns true if CameraX bindToLifecycle should actually execute now. */
    fun beginBind(force: Boolean = false): Boolean {
        if (released) return false
        if (bindingInFlight) {
            if (force || boundFront != desiredFront) pendingRebind = true
            return false
        }
        if (!force && boundFront == desiredFront) return false
        bindingInFlight = true
        pendingRebind = false
        return true
    }

    /** Toggles desired lens. Returns true if bind should run immediately, false if queued behind in-flight bind. */
    fun requestFlip(): Boolean {
        if (released) return false
        desiredFront = !desiredFront
        if (bindingInFlight) {
            pendingRebind = true
            return false
        }
        bindingInFlight = true
        pendingRebind = false
        return true
    }

    /**
     * Completes an in-flight bind attempt.
     * Returns true if another bind must start immediately because desiredFront changed while binding.
     */
    fun completeBind(success: Boolean, attemptedFront: Boolean): Boolean {
        bindingInFlight = false
        if (released) {
            pendingRebind = false
            return false
        }
        if (success) {
            boundFront = attemptedFront
        } else if (!pendingRebind) {
            desiredFront = boundFront ?: false
        }
        if (pendingRebind || (success && boundFront != desiredFront)) {
            pendingRebind = false
            if (boundFront != desiredFront) {
                bindingInFlight = true
                return true
            }
        }
        return false
    }

    data class OpenTransition(
        val accepted: Boolean,
        val resetRatio: Boolean,
        val needsBind: Boolean,
    )

    fun requestOpen(): OpenTransition {
        if (released || openState == CameraOpenState.OPENING || openState == CameraOpenState.OPEN) {
            return OpenTransition(accepted = false, resetRatio = false, needsBind = false)
        }
        val wasClosed = openState == CameraOpenState.CLOSED
        openState = CameraOpenState.OPENING
        val needsBind = boundFront == null && !bindingInFlight
        return OpenTransition(accepted = true, resetRatio = wasClosed, needsBind = needsBind)
    }

    fun onOpenAnimationSettled(): Boolean {
        if (openState != CameraOpenState.OPENING) return false
        openState = CameraOpenState.OPEN
        return true
    }

    fun requestClose(): Boolean {
        if (openState == CameraOpenState.CLOSED || openState == CameraOpenState.CLOSING) return false
        openState = CameraOpenState.CLOSING
        return true
    }

    fun beginDragClose(): Boolean {
        if (openState != CameraOpenState.OPEN) return false
        openState = CameraOpenState.CLOSING
        return true
    }

    fun settleDrag(open: Boolean): Boolean {
        if (released) return false
        openState = if (open) CameraOpenState.OPENING else CameraOpenState.CLOSING
        return true
    }

    data class CloseSettled(
        val shouldRebindToBack: Boolean,
        val shouldLimitFps: Boolean,
    )

    fun onCloseAnimationSettled(): CloseSettled {
        openState = CameraOpenState.CLOSED
        val needBackRebind = desiredFront || boundFront == true
        desiredFront = false
        return CloseSettled(
            shouldRebindToBack = needBackRebind,
            shouldLimitFps = !needBackRebind && boundFront != null,
        )
    }

    fun release() {
        released = true
        bindingInFlight = false
        pendingRebind = false
        openState = CameraOpenState.CLOSED
    }
}

/**
 * Fast 2-pass separable box blur on small ARGB_8888 bitmaps (<1 ms for 144x192).
 * Avoids deprecated RenderScript init stalls and works consistently across API 29-36 and tests.
 */
internal fun fastBlurBitmap(source: Bitmap, radius: Int): Bitmap {
    val w = source.width
    val h = source.height
    if (w <= 1 || h <= 1 || radius < 1) {
        return source.copy(Bitmap.Config.ARGB_8888, false)
    }
    val r = radius.coerceIn(1, 24)
    val pixels = IntArray(w * h)
    val temp = IntArray(w * h)
    source.getPixels(pixels, 0, w, 0, 0, w, h)
    val div = r * 2 + 1
    repeat(2) {
        // Horizontal pass: pixels -> temp
        for (y in 0 until h) {
            val row = y * w
            val first = pixels[row]
            var sr = ((first shr 16) and 0xFF) * (r + 1)
            var sg = ((first shr 8) and 0xFF) * (r + 1)
            var sb = (first and 0xFF) * (r + 1)
            for (i in 1..r) {
                val p = pixels[row + min(i, w - 1)]
                sr += (p shr 16) and 0xFF
                sg += (p shr 8) and 0xFF
                sb += p and 0xFF
            }
            for (x in 0 until w) {
                temp[row + x] = (0xFF shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                val add = pixels[row + min(x + r + 1, w - 1)]
                val sub = pixels[row + max(x - r, 0)]
                sr += ((add shr 16) and 0xFF) - ((sub shr 16) and 0xFF)
                sg += ((add shr 8) and 0xFF) - ((sub shr 8) and 0xFF)
                sb += (add and 0xFF) - (sub and 0xFF)
            }
        }
        // Vertical pass: temp -> pixels
        for (x in 0 until w) {
            val first = temp[x]
            var sr = ((first shr 16) and 0xFF) * (r + 1)
            var sg = ((first shr 8) and 0xFF) * (r + 1)
            var sb = (first and 0xFF) * (r + 1)
            for (i in 1..r) {
                val p = temp[min(i, h - 1) * w + x]
                sr += (p shr 16) and 0xFF
                sg += (p shr 8) and 0xFF
                sb += p and 0xFF
            }
            for (y in 0 until h) {
                pixels[y * w + x] = (0xFF shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                val add = temp[min(y + r + 1, h - 1) * w + x]
                val sub = temp[max(y - r, 0) * w + x]
                sr += ((add shr 16) and 0xFF) - ((sub shr 16) and 0xFF)
                sg += ((add shr 8) and 0xFF) - ((sub shr 8) and 0xFF)
                sb += (add and 0xFF) - (sub and 0xFF)
            }
        }
    }
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
        setPixels(pixels, 0, w, 0, 0, w, h)
    }
}
