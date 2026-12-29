package dev.kyungmin.watchcoach.phone.ui


import dev.kyungmin.watchcoach.phone.R
import dev.kyungmin.watchcoach.phone.countText
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.Toast
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import dev.kyungmin.watchcoach.phone.ResultImageExport
import java.util.concurrent.Executors
import kotlin.math.*

/**
 * One fixed-size PreviewView survives the card/fullscreen transition and all ratio switches.
 * Layout size never mutates during animations (GPU scale/translation only), and front/back flips
 * crossfade through a blurred last-frame snapshot until the new CameraX stream is live.
 */
internal class ResultCameraView(context: Context, private val owner: LifecycleOwner) : FrameLayout(context) {
    private val d = resources.displayMetrics.density
    internal val previewView = PreviewView(context).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val iconPath = Path()
    private val typefaceRegular = Typeface.create("sans-serif", Typeface.NORMAL)
    private val typefaceBold = Typeface.create("sans-serif", Typeface.BOLD)
    private val recordRenderer = RecordBitmapRenderer(context, typefaceRegular, typefaceBold)
    private val worker = Executors.newSingleThreadExecutor()
    private val main = ContextCompat.getMainExecutor(context)
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val coordinator = CameraBindingCoordinator()
    private var provider: ProcessCameraProvider? = null
    private var capture: ImageCapture? = null
    private var camera: androidx.camera.core.Camera? = null
    private var focusAt = 0L
    private var focusX = 0f
    private var focusY = 0f
    private var ownUseCases: List<UseCase> = emptyList()
    private var progress = 0f
    private var blur = 1f
    private var appliedBlurRadius = -1f
    private var controls = 0f
    private var ratio = 0
    private var ratioMotion = 0f
    private var frameRatio = ResultPhotoRatio.PORTRAIT.frameHeight
    private var imageRatio = ResultPhotoRatio.PORTRAIT.imageWidth
    private var safeRatio = ResultPhotoRatio.PORTRAIT.safeHeight
    private var animation: ValueAnimator? = null
    private var ratioAnimation: ValueAnimator? = null
    private var switchBlurAnimator: ValueAnimator? = null
    private var switchRevealAnimator: ValueAnimator? = null
    private var flipIconAnimator: ValueAnimator? = null
    private var coldVeilAnimator: ValueAnimator? = null
    private var flashAt = 0L
    private var taking = false
    private var shotAt = 0L
    private var photoSaved = false
    private var exporting = false
    private var photo: Bitmap? = null
    /** A picked photo without camera permission: no camera behind it, so there is nothing to retake with. */
    private var photoOnly = false
    private var sample: Bitmap? = null
    private var sampleAt = 0L
    private var toneSampleAt = 0L
    private var blurredSample: Bitmap? = null
    private var closeSample: Bitmap? = null
    private var galleryThumb: Bitmap? = null
    private var switchFreeze: Bitmap? = null
    private var switchBlurred: Bitmap? = null
    private var switchingCamera = false
    private var sawIdleDuringSwitch = false
    private var bindCompletedForSwitch = false
    private var switchGeneration = 0
    private var switchOverlayAlpha = 0f
    private var switchBlurProgress = 0f
    private var flipIconRotation = 0f
    private var streamReady = false
    private var coldStartVeil = 0f
    private val tones = FloatArray(3) { 1f }
    private val targetTones = FloatArray(3) { 1f }
    private val startTones = FloatArray(3) { 1f }
    private var toneAt = 0L
    private val curve = PathInterpolator(.2f, .8f, .2f, 1f)
    private var stageGeometry: ResultCameraStageGeometry? = null
    private val frame = RectF()
    private val imageRect = RectF()
    private val clipPath = Path()
    private val taps = mutableListOf<Pair<RectF, () -> Unit>>()
    var onClosed: () -> Unit = {}
    var onGallery: () -> Unit = {}
    var presentation: ResultPresentation? = null
    var cardBounds: androidx.compose.ui.geometry.Rect = androidx.compose.ui.geometry.Rect.Zero
        set(value) {
            if (field == value) return
            field = value
            if (coordinator.isOpenOrTransitioning || progress > 0f || cardFade < 1f) {
                applyPreviewTransform()
                invalidate()
            }
        }
    var cardFade = 0f
        set(value) {
            if (field == value) return
            field = value
            if (coordinator.isOpenOrTransitioning || progress > 0f || value < 1f) invalidate()
        }

    // Internal hooks for deterministic Robolectric/unit verification.
    internal var layoutRequestCount = 0
        private set
    internal val currentRatioIndex: Int get() = ratio
    internal val currentRatioMotion: Float get() = ratioMotion
    internal val currentOpenState: CameraOpenState get() = coordinator.openState
    internal val currentSwitchOverlayAlpha: Float get() = switchOverlayAlpha
    internal val currentColdStartVeil: Float get() = coldStartVeil
    internal val isSwitchingCamera: Boolean get() = switchingCamera
    internal val isBoundFront: Boolean? get() = coordinator.boundFront
    internal val currentDesiredFront: Boolean get() = coordinator.desiredFront
    internal var cameraBinderOverride: ((front: Boolean, onComplete: (Boolean) -> Unit) -> Unit)? = null
    internal var snapshotProviderOverride: (() -> Bitmap?)? = null

    private val streamStateObserver = Observer<PreviewView.StreamState> { state ->
        onPreviewStreamStateChanged(state)
    }
    private val sampleTickRunnable = Runnable {
        if (coordinator.openState == CameraOpenState.OPEN && !coordinator.released) {
            if (!isAnimatingOrInteracting()) {
                val widthPx = imageRect.width().takeIf { it > 1f } ?: stageGeometry?.stageWidth ?: 1f
                refreshSample(widthPx)
            }
            scheduleNextSampleTick()
        }
    }
    private val switchFallbackRunnable = Runnable {
        if (switchingCamera && !sawIdleDuringSwitch) startSwitchReveal(delayMs = 0L)
    }
    private val switchSafetyTimeoutRunnable = Runnable {
        if (switchingCamera) startSwitchReveal(delayMs = 0L)
    }
    private val switchSettleRunnable = Runnable {
        if (switchingCamera) beginSwitchRevealFade()
    }
    private val coldVeilTimeoutRunnable = Runnable {
        if (coldStartVeil > 0f) liftColdStartVeil()
    }

    init {
        setWillNotDraw(false)
        addView(previewView, LayoutParams(1, 1))
        previewView.previewStreamState.observe(owner, streamStateObserver)
    }

    override fun requestLayout() {
        layoutRequestCount++
        super.requestLayout()
    }

    override fun onDetachedFromWindow() {
        removeScheduledCallbacks()
        super.onDetachedFromWindow()
    }

    private fun removeScheduledCallbacks() {
        mainHandler.removeCallbacks(sampleTickRunnable)
        mainHandler.removeCallbacks(switchFallbackRunnable)
        mainHandler.removeCallbacks(switchSafetyTimeoutRunnable)
        mainHandler.removeCallbacks(switchSettleRunnable)
        mainHandler.removeCallbacks(coldVeilTimeoutRunnable)
    }

    private fun scheduleNextSampleTick() {
        mainHandler.removeCallbacks(sampleTickRunnable)
        if (coordinator.openState == CameraOpenState.OPEN && !coordinator.released) {
            mainHandler.postDelayed(sampleTickRunnable, 450L)
        }
    }

    private fun isAnimatingOrInteracting(): Boolean =
        animation?.isRunning == true ||
            ratioAnimation?.isRunning == true ||
            switchBlurAnimator?.isRunning == true ||
            switchRevealAnimator?.isRunning == true ||
            dragging ||
            ratioDragging ||
            switchingCamera ||
            taking

    fun bind() {
        bindInternal(force = false)
    }

    private fun bindInternal(force: Boolean) {
        if (!coordinator.beginBind(force)) return
        executeBind(coordinator.desiredFront)
    }

    private fun executeBind(targetFront: Boolean) {
        cameraBinderOverride?.let { override ->
            override(targetFront) { ok ->
                if (!coordinator.released) onBindFinished(ok, targetFront)
            }
            return
        }
        val cached = provider
        if (cached != null) {
            bindWithProvider(cached, targetFront)
            return
        }
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (coordinator.released) return@addListener
            val p = runCatching { future.get() }.getOrNull()
            if (p == null) {
                toast(context.getString(R.string.result_camera_open_failed))
                onBindFinished(success = false, attemptedFront = targetFront)
            } else {
                provider = p
                bindWithProvider(p, targetFront)
            }
        }, main)
    }

    private fun bindWithProvider(p: ProcessCameraProvider, targetFront: Boolean) {
        if (coordinator.released) return
        val result = runCatching {
            if (ownUseCases.isNotEmpty()) p.unbind(*ownUseCases.toTypedArray())
            fun resolution(width: Int, height: Int) = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(
                    ResolutionStrategy(
                        android.util.Size(width, height),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                    ),
                ).build()
            val live = Preview.Builder()
                .setResolutionSelector(resolution(1280, 960))
                .build()
                .also { it.surfaceProvider = previewView.surfaceProvider }
            capture = ImageCapture.Builder()
                .setResolutionSelector(resolution(1920, 1440))
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()
            ownUseCases = listOf(live, capture!!)
            val group = UseCaseGroup.Builder()
                .addUseCase(live)
                .addUseCase(capture!!)
                .setViewPort(ViewPort.Builder(android.util.Rational(3, 4), android.view.Surface.ROTATION_0).build())
                .build()
            focusAt = 0L
            val selector = if (targetFront) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            camera = p.bindToLifecycle(owner, selector, group)
            limitFps(coordinator.openState == CameraOpenState.CLOSED)
        }
        if (result.isFailure) {
            toast(context.getString(R.string.result_camera_open_failed))
        }
        onBindFinished(success = result.isSuccess, attemptedFront = targetFront)
    }

    private fun onBindFinished(success: Boolean, attemptedFront: Boolean) {
        val needFollowUp = coordinator.completeBind(success, attemptedFront)
        if (needFollowUp) {
            executeBind(coordinator.desiredFront)
            return
        }
        if (switchingCamera) {
            if (!success) {
                startSwitchReveal(delayMs = 0L)
            } else {
                bindCompletedForSwitch = true
                mainHandler.removeCallbacks(switchFallbackRunnable)
                mainHandler.removeCallbacks(switchSafetyTimeoutRunnable)
                mainHandler.postDelayed(switchSafetyTimeoutRunnable, 900L)
                if (sawIdleDuringSwitch && streamReady) {
                    startSwitchReveal(delayMs = 60L)
                } else if (!sawIdleDuringSwitch) {
                    mainHandler.postDelayed(switchFallbackRunnable, 260L)
                }
            }
        }
    }

    internal fun simulateStreamState(state: PreviewView.StreamState) {
        onPreviewStreamStateChanged(state)
    }

    private fun onPreviewStreamStateChanged(state: PreviewView.StreamState) {
        if (coordinator.released) return
        when (state) {
            PreviewView.StreamState.IDLE -> {
                streamReady = false
                if (switchingCamera) {
                    sawIdleDuringSwitch = true
                    mainHandler.removeCallbacks(switchFallbackRunnable)
                }
            }
            PreviewView.StreamState.STREAMING -> {
                streamReady = true
                if (coldStartVeil > 0f) liftColdStartVeil()
                if (switchingCamera && bindCompletedForSwitch && sawIdleDuringSwitch) {
                    startSwitchReveal(delayMs = 60L)
                }
            }
        }
    }

    private fun switchCamera() {
        if (taking || exporting || photo != null || coordinator.released) return
        performTapHaptic()
        animateFlipIcon()
        startSwitchCover()
        if (coordinator.requestFlip()) {
            executeBind(coordinator.desiredFront)
        }
    }

    internal fun triggerSwitchCameraForTest() {
        switchCamera()
    }

    private fun animateFlipIcon() {
        flipIconAnimator?.cancel()
        val start = flipIconRotation
        val target = start + 180f
        flipIconAnimator = ValueAnimator.ofFloat(start, target).apply {
            duration = 300L
            interpolator = curve
            addUpdateListener {
                flipIconRotation = (it.animatedValue as Float) % 360f
                invalidate()
            }
            start()
        }
    }

    private fun captureFreezeBitmap(): Bitmap? {
        val raw = snapshotProviderOverride?.invoke() ?: previewView.bitmap ?: return null
        val maxW = 360
        if (raw.width <= maxW) return raw
        val targetH = (raw.height * maxW / raw.width).coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(raw, maxW, targetH, true)
        if (scaled !== raw) raw.recycle()
        return scaled
    }

    private fun startSwitchCover() {
        mainHandler.removeCallbacks(switchFallbackRunnable)
        mainHandler.removeCallbacks(switchSafetyTimeoutRunnable)
        mainHandler.removeCallbacks(switchSettleRunnable)
        switchRevealAnimator?.cancel()
        switchingCamera = true
        sawIdleDuringSwitch = false
        bindCompletedForSwitch = false
        val gen = ++switchGeneration
        if (switchFreeze == null) {
            val snap = captureFreezeBitmap()
            switchFreeze = snap
            switchBlurred?.recycle()
            switchBlurred = null
            if (snap != null) {
                val blurSource = Bitmap.createScaledBitmap(snap, 144, 192, true)
                val copyForWorker = if (blurSource === snap) snap.copy(Bitmap.Config.ARGB_8888, false) else blurSource
                runCatching {
                    worker.execute {
                        val blurred = runCatching { fastBlurBitmap(copyForWorker, 8) }.getOrNull()
                        copyForWorker.recycle()
                        main.execute {
                            if (coordinator.released || gen != switchGeneration || !switchingCamera) {
                                blurred?.recycle()
                                return@execute
                            }
                            switchBlurred?.recycle()
                            switchBlurred = blurred
                            invalidate()
                        }
                    }
                }.onFailure { copyForWorker.recycle() }
            }
        }
        switchOverlayAlpha = 1f
        val startBlur = switchBlurProgress
        switchBlurAnimator?.cancel()
        switchBlurAnimator = ValueAnimator.ofFloat(startBlur, 1f).apply {
            duration = 140L
            interpolator = curve
            addUpdateListener {
                switchBlurProgress = it.animatedValue as Float
                applyPreviewTransform()
                invalidate()
            }
            start()
        }
        applyPreviewTransform()
        invalidate()
    }

    private fun startSwitchReveal(delayMs: Long) {
        mainHandler.removeCallbacks(switchFallbackRunnable)
        mainHandler.removeCallbacks(switchSafetyTimeoutRunnable)
        mainHandler.removeCallbacks(switchSettleRunnable)
        if (!switchingCamera) return
        if (delayMs > 0L) {
            mainHandler.postDelayed(switchSettleRunnable, delayMs)
        } else {
            beginSwitchRevealFade()
        }
    }

    private fun beginSwitchRevealFade() {
        if (!switchingCamera || switchRevealAnimator?.isRunning == true) return
        switchBlurAnimator?.cancel()
        val startAlpha = switchOverlayAlpha
        switchRevealAnimator = ValueAnimator.ofFloat(startAlpha, 0f).apply {
            duration = 210L
            interpolator = curve
            var cancelled = false
            addUpdateListener {
                switchOverlayAlpha = it.animatedValue as Float
                applyPreviewTransform()
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) clearSwitchOverlay()
                }
            })
            start()
        }
    }

    private fun clearSwitchOverlay() {
        mainHandler.removeCallbacks(switchFallbackRunnable)
        mainHandler.removeCallbacks(switchSafetyTimeoutRunnable)
        mainHandler.removeCallbacks(switchSettleRunnable)
        switchingCamera = false
        sawIdleDuringSwitch = false
        bindCompletedForSwitch = false
        switchOverlayAlpha = 0f
        switchBlurProgress = 0f
        switchFreeze?.recycle(); switchFreeze = null
        switchBlurred?.recycle(); switchBlurred = null
        applyPreviewTransform()
        invalidate()
    }

    private fun liftColdStartVeil() {
        mainHandler.removeCallbacks(coldVeilTimeoutRunnable)
        if (coldStartVeil <= 0f || coldVeilAnimator?.isRunning == true) return
        val start = coldStartVeil
        coldVeilAnimator = ValueAnimator.ofFloat(start, 0f).apply {
            duration = 180L
            interpolator = curve
            addUpdateListener {
                coldStartVeil = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun release() {
        coordinator.release()
        removeScheduledCallbacks()
        animation?.cancel()
        ratioAnimation?.cancel()
        switchBlurAnimator?.cancel()
        switchRevealAnimator?.cancel()
        flipIconAnimator?.cancel()
        coldVeilAnimator?.cancel()
        velocity?.recycle(); velocity = null
        previewView.previewStreamState.removeObserver(streamStateObserver)
        provider?.unbind(*ownUseCases.toTypedArray())
        ownUseCases = emptyList()
        camera = null
        capture = null
        worker.shutdown()
        photo?.recycle(); photo = null
        sample?.recycle(); sample = null
        blurredSample?.recycle(); blurredSample = null
        closeSample?.recycle(); closeSample = null
        galleryThumb?.recycle(); galleryThumb = null
        switchFreeze?.recycle(); switchFreeze = null
        switchBlurred?.recycle(); switchBlurred = null
    }

    /** The resting preview stays invisible or heavily blurred, so run the camera at a low frame rate until opened. */
    @androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    private fun limitFps(low: Boolean) {
        val cam = camera ?: return
        runCatching {
            val options = androidx.camera.camera2.interop.CaptureRequestOptions.Builder()
            if (low) {
                options.setCaptureRequestOption(
                    android.hardware.camera2.CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                    android.util.Range(10, 15),
                )
            }
            androidx.camera.camera2.interop.Camera2CameraControl.from(cam.cameraControl)
                .setCaptureRequestOptions(options.build())
        }
    }

    fun open() {
        val transition = coordinator.requestOpen()
        if (!transition.accepted) return
        limitFps(false)
        if (transition.needsBind && !photoOnly) bindInternal(force = false)
        if (transition.resetRatio) {
            resetRatioImmediate()
        }
        if (!streamReady && photo == null) {
            coldStartVeil = 1f
            mainHandler.removeCallbacks(coldVeilTimeoutRunnable)
            mainHandler.postDelayed(coldVeilTimeoutRunnable, 1200L)
        } else {
            coldStartVeil = 0f
        }
        applyPreviewTransform()
        invalidate()
        animateOpen(forward = true)
    }

    fun close() {
        if (!coordinator.requestClose()) return
        ratioAnimation?.cancel()
        ratioDragging = false
        mainHandler.removeCallbacks(sampleTickRunnable)
        // Keep current ratio during close shrink so 1:1 / 3:4 never snaps abruptly before animating out.
        animateOpen(forward = false)
    }

    private fun resetRatioImmediate() {
        ratioAnimation?.cancel()
        ratioDragging = false
        ratio = 0
        ratioMotion = 0f
        val portrait = ResultPhotoRatio.PORTRAIT
        frameRatio = portrait.frameHeight
        imageRatio = portrait.imageWidth
        safeRatio = portrait.safeHeight
    }

    private fun animateOpen(forward: Boolean) {
        animation?.cancel()
        val fromProgress = progress
        val fromBlur = blur
        val fromControls = controls
        val targetProgress = if (forward) 1f else 0f
        val span = abs(targetProgress - fromProgress).coerceAtLeast(0.25f)
        val totalMs = (120L + (300f * span).toLong()).coerceIn(140L, 420L)
        animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = totalMs
            interpolator = LinearInterpolator()
            var cancelled = false
            addUpdateListener {
                val t = it.animatedValue as Float
                val eased = curve.getInterpolation(t)
                progress = mixFloat(fromProgress, targetProgress, eased)
                val elapsed = t * totalMs
                blur = if (forward) {
                    fromBlur * (1f - ((elapsed - totalMs * 0.25f) / (totalMs * 0.65f)).coerceIn(0f, 1f))
                } else {
                    mixFloat(fromBlur, 1f, (elapsed / (totalMs * 0.65f)).coerceIn(0f, 1f))
                }
                controls = if (forward) {
                    mixFloat(fromControls, 1f, ((elapsed - totalMs * 0.45f) / (totalMs * 0.55f)).coerceIn(0f, 1f))
                } else {
                    fromControls * (1f - (elapsed / (totalMs * 0.55f)).coerceIn(0f, 1f))
                }
                applyBlur()
                applyPreviewTransform()
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled || coordinator.released) return
                    if (forward) {
                        progress = 1f; blur = 0f; controls = 1f
                        applyBlur(); applyPreviewTransform(); invalidate()
                        coordinator.onOpenAnimationSettled()
                        scheduleNextSampleTick()
                    } else {
                        finishClose()
                    }
                }
            })
            start()
        }
    }

    private fun finishClose() {
        progress = 0f; blur = 1f; controls = 0f
        applyBlur()
        mainHandler.removeCallbacks(sampleTickRunnable)
        mainHandler.removeCallbacks(coldVeilTimeoutRunnable)
        coldVeilAnimator?.cancel()
        coldStartVeil = 0f
        clearSwitchOverlay()
        resetRatioImmediate()
        photo?.recycle(); photo = null
        photoSaved = false
        photoOnly = false
        val settled = coordinator.onCloseAnimationSettled()
        if (settled.shouldRebindToBack) {
            bindInternal(force = false)
        } else if (settled.shouldLimitFps) {
            limitFps(true)
        }
        applyPreviewTransform()
        invalidate()
        onClosed()
    }

    internal fun chooseRatio(index: Int) {
        val targetIndex = index.coerceIn(0, ResultPhotoRatio.entries.lastIndex)
        if (exporting) return
        if (targetIndex == ratio && ratioAnimation?.isRunning != true && abs(ratioMotion - targetIndex) < 0.001f) return
        performTapHaptic()
        animateToRatio(targetIndex, directInterpolation = true)
    }

    private fun animateToRatio(targetIndex: Int, directInterpolation: Boolean) {
        ratio = targetIndex
        ratioAnimation?.cancel()
        val target = ResultPhotoRatio.entries[targetIndex].metrics()
        val startTab = ratioMotion
        val startMetrics = ResultCameraRatioMetrics(frameRatio, imageRatio, safeRatio)
        val distance = abs(targetIndex - startTab)
        val durationMs = (160L + (140f * distance.coerceAtMost(2f)).toLong()).coerceIn(160L, 340L)
        ratioAnimation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = curve
            addUpdateListener {
                val t = it.animatedValue as Float
                ratioMotion = mixFloat(startTab, targetIndex.toFloat(), t)
                val next = if (directInterpolation) {
                    interpolateRatioMetricsDirect(startMetrics, target, t)
                } else {
                    interpolateRatioMetrics(ratioMotion)
                }
                frameRatio = next.frameHeight
                imageRatio = next.imageWidth
                safeRatio = next.safeHeight
                applyPreviewTransform()
                invalidate()
            }
            start()
        }
    }

    private fun ensureStageGeometry(): ResultCameraStageGeometry {
        val w = measuredWidth.takeIf { it > 0 } ?: width
        val h = measuredHeight.takeIf { it > 0 } ?: height
        return computeStageGeometry(w, h, d).also { stageGeometry = it }
    }

    private fun currentFrameGeometry(): ResultCameraFrameGeometry {
        val stage = stageGeometry ?: ensureStageGeometry()
        return computeFrameGeometry(
            stage = stage,
            cardLeft = cardBounds.left,
            cardTop = cardBounds.top,
            cardRight = cardBounds.right,
            cardBottom = cardBounds.bottom,
            progress = progress,
            frameRatio = frameRatio,
            imageRatio = imageRatio,
            frameOut = frame,
            imageOut = imageRect,
        )
    }

    private fun applyPreviewTransform() {
        val stage = stageGeometry ?: return
        val geom = computeFrameGeometry(
            stage = stage,
            cardLeft = cardBounds.left,
            cardTop = cardBounds.top,
            cardRight = cardBounds.right,
            cardBottom = cardBounds.bottom,
            progress = progress,
            frameRatio = frameRatio,
            imageRatio = imageRatio,
            frameOut = frame,
            imageOut = imageRect,
        )
        val switchScale = 1f - 0.015f * switchBlurProgress * switchOverlayAlpha
        previewView.scaleX = geom.previewScaleX * switchScale
        previewView.scaleY = geom.previewScaleY * switchScale
        previewView.translationX = geom.previewTranslationX
        previewView.translationY = geom.previewTranslationY
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val stage = computeStageGeometry(w, h, d)
        stageGeometry = stage
        previewView.measure(
            MeasureSpec.makeMeasureSpec(stage.basePreviewWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(stage.basePreviewHeight, MeasureSpec.EXACTLY),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val stage = computeStageGeometry(r - l, b - t, d)
        stageGeometry = stage
        previewView.layout(
            stage.basePreviewLeft,
            stage.basePreviewTop,
            stage.basePreviewLeft + stage.basePreviewWidth,
            stage.basePreviewTop + stage.basePreviewHeight,
        )
        previewView.pivotX = stage.basePreviewWidth / 2f
        previewView.pivotY = stage.basePreviewHeight / 2f
        applyPreviewTransform()
        applyBlur()
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (width == 0 || height == 0 || cardBounds.width == 0f) return
        val layerAlpha = (255f * mixFloat(1f - cardFade, 1f, progress)).roundToInt().coerceIn(0, 255)
        if (layerAlpha == 0) {
            // Allow TextureView one clipped draw while warming up so CameraX acquires its SurfaceTexture.
            if (!streamReady && !coordinator.released) {
                val warm = canvas.save()
                canvas.clipRect(0, 0, 1, 1)
                super.dispatchDraw(canvas)
                canvas.restoreToCount(warm)
            }
            return
        }
        taps.clear()
        val geom = currentFrameGeometry()
        val f = geom.frame
        val image = geom.image
        val cardShift = cardFade * 10 * d
        val cardScale = 1 - cardFade * .04f
        val card = RectF(
            cardBounds.left + cardBounds.width * (1 - cardScale) / 2,
            cardBounds.top + cardShift,
            cardBounds.right - cardBounds.width * (1 - cardScale) / 2,
            cardBounds.top + cardShift + cardBounds.height * cardScale,
        )
        val reveal = RectF(
            mixFloat(card.left, 0f, progress),
            mixFloat(card.top, 0f, progress),
            mixFloat(card.right, width.toFloat(), progress),
            mixFloat(card.bottom, height.toFloat(), progress),
        )
        val save = if (layerAlpha < 255) {
            canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), layerAlpha)
        } else {
            canvas.save()
        }
        clipPath.reset()
        clipPath.addRoundRect(
            reveal,
            ResultCameraRadius * d * (1 - progress),
            ResultCameraRadius * d * (1 - progress),
            Path.Direction.CW,
        )
        canvas.clipPath(clipPath)
        if (progress > 0f) canvas.drawColor(Color.BLACK)
        val clipped = canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(f, ResultCameraRadius * d, ResultCameraRadius * d, Path.Direction.CW)
        canvas.clipPath(clipPath)
        canvas.drawColor(Color.rgb(17, 17, 17))
        if (photo == null) {
            super.dispatchDraw(canvas)
            if (coldStartVeil > 0.001f) {
                canvas.drawColor(Color.argb((255f * coldStartVeil).roundToInt().coerceIn(0, 255), 17, 17, 17))
            }
            if (switchOverlayAlpha > 0.001f) {
                drawSwitchOverlay(canvas, image)
            }
        } else {
            canvas.drawBitmap(photo!!, null, image, paint.apply { alpha = 255 })
        }
        if (blur > 0f && (Build.VERSION.SDK_INT < 31 || photo != null)) {
            blurredSample?.let {
                canvas.drawBitmap(it, null, image, paint.apply { alpha = (255 * blur).toInt() })
            }
        }
        canvas.drawColor(Color.argb((255 * .45f * blur).toInt(), 0, 0, 0))
        val now = SystemClock.uptimeMillis()
        var needsNextFrame = false
        if (controls > 0f) {
            val sw = f.width()
            val safeHeight = sw * safeRatio
            val safe = RectF(f.left, f.centerY() - safeHeight / 2, f.right, f.centerY() + safeHeight / 2)
            if (updateTones(image, safe, now)) needsNextFrame = true
            recordRenderer.draw(canvas, safe, presentation, tones, controls)
        }
        val flashElapsed = now - flashAt
        if (flashAt != 0L && flashElapsed in 0..300) {
            val flashAlpha = (204 * if (flashElapsed < 45) flashElapsed / 45f else (300 - flashElapsed) / 255f)
                .toInt().coerceIn(0, 255)
            canvas.drawColor(Color.argb(flashAlpha, 255, 255, 255))
            needsNextFrame = true
        }
        drawFocus(canvas)
        drawZoom(canvas)
        canvas.restoreToCount(clipped)
        if (controls > 0f) {
            if (drawControls(canvas, f, image, now)) needsNextFrame = true
        }
        canvas.restoreToCount(save)
        if (needsNextFrame) postInvalidateOnAnimation()
    }

    private fun drawSwitchOverlay(canvas: Canvas, image: RectF) {
        val freeze = switchFreeze
        val blurred = switchBlurred
        val alpha = switchOverlayAlpha.coerceIn(0f, 1f)
        val blurMix = switchBlurProgress.coerceIn(0f, 1f)
        val switchScale = 1f - 0.015f * blurMix * alpha
        val scaledState = canvas.save()
        if (switchScale != 1f) canvas.scale(switchScale, switchScale, image.centerX(), image.centerY())
        if (freeze != null && !freeze.isRecycled) {
            val baseAlpha = (255f * alpha * if (blurred != null) (1f - blurMix * 0.7f) else 1f)
                .roundToInt().coerceIn(0, 255)
            paint.alpha = baseAlpha
            canvas.drawBitmap(freeze, null, image, paint)
        }
        if (blurred != null && !blurred.isRecycled && blurMix > 0.01f) {
            paint.alpha = (255f * alpha * blurMix).roundToInt().coerceIn(0, 255)
            canvas.drawBitmap(blurred, null, image, paint)
        }
        canvas.restoreToCount(scaledState)
        val veilAlpha = if (freeze == null) {
            (255f * 0.45f * alpha).roundToInt().coerceIn(0, 255)
        } else {
            (255f * 0.14f * alpha * blurMix).roundToInt().coerceIn(0, 255)
        }
        canvas.drawColor(Color.argb(veilAlpha, 17, 17, 17))
    }

    private fun text(
        canvas: Canvas,
        value: String,
        x: Float,
        y: Float,
        size: Float,
        color: Int,
        bold: Boolean = false,
        right: Boolean = false,
        opacity: Float = 1f,
    ) {
        paint.apply {
            this.color = color
            alpha = (255 * opacity).toInt()
            textSize = size
            typeface = if (bold) typefaceBold else typefaceRegular
            textAlign = if (right) Paint.Align.RIGHT else Paint.Align.LEFT
            style = Paint.Style.FILL
        }
        canvas.drawText(value, x, y - paint.fontMetrics.ascent, paint)
    }

    private var sampling = false
    private fun refreshSample(imageWidth: Float) {
        val now = SystemClock.uptimeMillis()
        if (sampling || isAnimatingOrInteracting() || now - sampleAt < 400L) return
        sampleAt = now
        val raw = photo ?: previewView.bitmap ?: return
        val scaled = Bitmap.createScaledBitmap(raw, 72, 96, false)
        val small = if (scaled === raw) scaled.copy(Bitmap.Config.ARGB_8888, false) else scaled
        if (raw !== photo && raw !== small) raw.recycle()
        sample?.recycle(); sample = small
        val widthPx = imageWidth.coerceAtLeast(1f)
        val needFullBlur = Build.VERSION.SDK_INT < 31 || photo != null
        val workerInput = small.copy(Bitmap.Config.ARGB_8888, false)
        sampling = true
        runCatching {
            worker.execute {
                val a = if (needFullBlur) {
                    runCatching { fastBlurBitmap(workerInput, (16f * d * 72f / widthPx).roundToInt().coerceAtLeast(2)) }.getOrNull()
                } else {
                    null
                }
                val b = runCatching { fastBlurBitmap(workerInput, (12f * d * 72f / widthPx).roundToInt().coerceAtLeast(2)) }.getOrNull()
                workerInput.recycle()
                main.execute {
                    sampling = false
                    if (coordinator.released) { a?.recycle(); b?.recycle(); return@execute }
                    if (a != null) { blurredSample?.recycle(); blurredSample = a }
                    if (b != null) { closeSample?.recycle(); closeSample = b }
                    invalidate()
                }
            }
        }.onFailure {
            workerInput.recycle()
            sampling = false
        }
    }

    /** Returns true while tone crossfade is still animating. */
    private fun updateTones(image: RectF, safe: RectF, now: Long): Boolean {
        if (now - toneSampleAt > 350L && !isAnimatingOrInteracting()) {
            toneSampleAt = now
            val bitmap = sample
            val data = presentation
            if (bitmap != null && !bitmap.isRecycled && data != null) {
                val areas = recordRenderer.regions(safe, data)
                val nextTones = FloatArray(3)
                areas.forEachIndexed { i, area ->
                    var sum = 0.0; var n = 0
                    for (yy in 0 until 96) for (xx in 0 until 72) {
                        if (area.contains(image.left + (xx + .5f) / 72 * image.width(), image.top + (yy + .5f) / 96 * image.height())) {
                            val p = bitmap.getPixel(xx, yy)
                            sum += .2126 * Color.red(p) + .7152 * Color.green(p) + .0722 * Color.blue(p)
                            n++
                        }
                    }
                    nextTones[i] = if (n > 0 && sum / n > 150) 0f else 1f
                }
                if (!nextTones.contentEquals(targetTones)) {
                    startTones.indices.forEach { startTones[it] = tones[it]; targetTones[it] = nextTones[it] }
                    toneAt = now
                }
            }
        }
        val elapsed = now - toneAt
        val rawT = (elapsed / 420f).coerceIn(0f, 1f)
        val t = curve.getInterpolation(rawT)
        tones.indices.forEach { tones[it] = mixFloat(startTones[it], targetTones[it], t) }
        return toneAt != 0L && elapsed in 0..420
    }

    /** Returns true if post-shot pop-in buttons still need animation frames. */
    private fun drawControls(c: Canvas, f: RectF, image: RectF, now: Long): Boolean {
        val stage = stageGeometry ?: ensureStageGeometry()
        val tabsY = stage.stageBottom + 6 * d
        val center = width / 2f
        val labels = ResultPhotoRatio.entries.map { it.label }
        paint.textSize = 13 * d; paint.typeface = typefaceBold
        val widths = labels.map { paint.measureText(it) + 4 * d }
        val centres = widths.indices.map { i -> widths.take(i).sum() + 24 * d * i + widths[i] / 2 }
        val lo = floor(ratioMotion).toInt().coerceIn(0, labels.lastIndex)
        val hi = (lo + 1).coerceAtMost(labels.lastIndex)
        val step = if (hi > lo) centres[hi] - centres[lo] else if (labels.size > 1) centres[1] - centres[0] else 0f
        val trackCenter = when {
            ratioMotion < 0f -> centres.first() + ratioMotion * step
            ratioMotion > labels.lastIndex -> centres.last() + (ratioMotion - labels.lastIndex) * step
            else -> centres[lo] + (centres[hi] - centres[lo]) * (ratioMotion - lo)
        }
        val shift = center - trackCenter
        labels.forEachIndexed { i, label ->
            val x = shift + centres[i]
            text(c, label, x - (widths[i] - 4 * d) / 2, tabsY, 13 * d, if (ratio == i) Color.WHITE else Color.rgb(143, 139, 130), true, opacity = controls)
            taps += RectF(x - widths[i] / 2 - 12 * d, tabsY - 4 * d, x + widths[i] / 2 + 12 * d, tabsY + 30 * d) to { chooseRatio(i) }
        }
        paint.color = Color.rgb(99, 214, 222); paint.alpha = (255 * controls).toInt(); c.drawCircle(center, tabsY + 25 * d, 2 * d, paint)
        val cy = tabsY + 34 * d + 33 * d
        fun circle(x: Float, radius: Float, color: Int, atY: Float = cy, opacity: Float = controls) {
            paint.color = color; paint.alpha = (255 * opacity).toInt(); paint.style = Paint.Style.FILL; c.drawCircle(x, atY, radius * d, paint)
        }
        val closeRect = RectF(f.left + 11 * d, f.top + 10 * d, f.left + 48.4f * d, f.top + 47.4f * d)
        val closeSave = c.save()
        clipPath.reset(); clipPath.addRoundRect(closeRect, 18.7f * d, 18.7f * d, Path.Direction.CW); c.clipPath(clipPath)
        val backdrop = c.save(); c.clipRect(frame)
        closeSample?.let {
            if (!it.isRecycled) c.drawBitmap(it, null, image, paint.apply { alpha = (255 * controls).toInt() })
        }
        c.restoreToCount(backdrop)
        c.drawColor(Color.argb((255 * .45f * controls).toInt(), 0, 0, 0)); c.restoreToCount(closeSave)
        paint.color = Color.WHITE; paint.alpha = (255 * controls).toInt(); paint.strokeWidth = 2 * d; paint.strokeCap = Paint.Cap.ROUND
        val cc = closeRect.centerX(); val yy = closeRect.centerY()
        var animating = false
        fun drawCross() {
            val a = 17.6f * d * 9 / 32
            c.drawLine(cc - a, yy - a, cc + a, yy + a, paint); c.drawLine(cc + a, yy - a, cc - a, yy + a, paint)
        }
        if (photo == null) {
            drawCross()
            taps += closeRect to { performTapHaptic(); close() }
            circle(center, 35f, Color.WHITE); circle(center, 31f, Color.BLACK); circle(center, 28f, Color.WHITE)
            taps += RectF(center - 40 * d, cy - 40 * d, center + 40 * d, cy + 40 * d) to { shoot() }
            val left = 55 * d; val thumb = RectF(left - 21 * d, cy - 21 * d, left + 21 * d, cy + 21 * d)
            paint.color = Color.rgb(28, 27, 25); c.drawRoundRect(thumb, 10 * d, 10 * d, paint)
            val thumbSave = c.save(); clipPath.reset(); clipPath.addRoundRect(thumb, 10 * d, 10 * d, Path.Direction.CW); c.clipPath(clipPath)
            galleryThumb?.let { c.drawBitmap(it, null, thumb, paint.apply { alpha = 255 }) }
                ?: drawIcon(c, 5, left, cy, 22 * d, Color.WHITE, controls)
            c.restoreToCount(thumbSave)
            paint.color = Color.argb((217 * controls).toInt(), 255, 255, 255); paint.style = Paint.Style.STROKE; paint.strokeWidth = 2 * d; c.drawRoundRect(thumb, 10 * d, 10 * d, paint); paint.style = Paint.Style.FILL
            taps += thumb to { performTapHaptic(); onGallery() }
            val right = width - 55 * d
            circle(right, 21f, Color.rgb(28, 27, 25))
            val flipSave = c.save()
            if (flipIconRotation != 0f) c.rotate(flipIconRotation, right, cy)
            drawIcon(c, 4, right, cy, 20 * d, Color.rgb(237, 232, 220), controls)
            c.restoreToCount(flipSave)
            taps += RectF(right - 25 * d, cy - 25 * d, right + 25 * d, cy + 25 * d) to { switchCamera() }
        } else {
            if (photoOnly) {
                drawCross()
                taps += closeRect to { if (!exporting) { performTapHaptic(); close() } }
            } else {
                val r = 9f * d; val oldCap = paint.strokeCap; val oldW = paint.strokeWidth
                paint.style = Paint.Style.STROKE; paint.strokeWidth = 3.6f * d; paint.strokeCap = Paint.Cap.BUTT
                c.drawArc(RectF(cc - r, yy - r, cc + r, yy + r), -51f, -294f, false, paint)
                paint.strokeWidth = oldW; paint.strokeCap = oldCap
                val endA = Math.toRadians(19.0)
                val ex = cc + r * cos(endA).toFloat(); val ey = yy + r * sin(endA).toFloat()
                clipPath.reset(); clipPath.moveTo(ex, ey - 8f * d); clipPath.lineTo(ex - 4.5f * d, ey); clipPath.lineTo(ex + 4.5f * d, ey); clipPath.close()
                paint.style = Paint.Style.FILL; c.drawPath(clipPath, paint)
                taps += closeRect to {
                    if (!exporting) {
                        performTapHaptic()
                        photo?.recycle(); photo = null; photoSaved = false; sampleAt = 0; invalidate()
                    }
                }
            }
            listOf(
                context.getString(R.string.result_camera_save),
                context.getString(R.string.result_instagram),
                context.getString(R.string.result_kakao),
                context.getString(R.string.result_more),
            ).forEachIndexed { i, label ->
                val x = width * (i + .5f) / 4
                val popProgress = ((now - shotAt - i * 30) / 280f).coerceIn(0f, 1f)
                if (popProgress < 1f) animating = true
                val pop = curve.getInterpolation(popProgress)
                val actionY = cy + 10 * d * (1 - pop)
                val opacity = controls * pop
                circle(x, 27f, if (i == 0) Color.rgb(99, 214, 222) else Color.rgb(28, 27, 25), actionY, opacity)
                drawIcon(c, if (i == 0 && photoSaved) 6 else i, x, actionY, 22 * d, if (i == 0) Color.rgb(4, 20, 14) else Color.rgb(237, 232, 220), opacity)
                paint.textSize = 11 * d; paint.typeface = typefaceRegular
                text(c, label, x - paint.measureText(label) / 2, actionY + 34 * d, 11 * d, Color.rgb(237, 232, 220), right = false, opacity = opacity)
                taps += RectF(x - width / 8, cy - 30 * d, x + width / 8, cy + 60 * d) to { export(i) }
            }
        }
        return animating
    }

    private fun drawIcon(c: Canvas, kind: Int, x: Float, y: Float, size: Float, color: Int, opacity: Float) {
        val state = c.save(); c.translate(x - size / 2, y - size / 2); c.scale(size / 24, size / 24)
        iconPaint.color = color
        iconPaint.alpha = (255 * opacity).toInt()
        fun path(vararg points: Float) {
            iconPath.reset()
            iconPath.moveTo(points[0], points[1])
            for (i in 2 until points.size step 2) iconPath.lineTo(points[i], points[i + 1])
            c.drawPath(iconPath, iconPaint)
        }
        when (kind) {
            0 -> { path(12f, 4f, 12f, 15f); path(7f, 10f, 12f, 15f, 17f, 10f); path(5f, 20f, 19f, 20f) }
            1 -> { c.drawRoundRect(4f, 4f, 20f, 20f, 5f, 5f, iconPaint); c.drawCircle(12f, 12f, 3.6f, iconPaint) }
            2 -> {
                iconPath.reset()
                iconPath.moveTo(12f, 5f)
                iconPath.cubicTo(7.6f, 5f, 4f, 7.7f, 4f, 11f)
                iconPath.cubicTo(4f, 13f, 5.4f, 14.8f, 7.6f, 15.9f)
                iconPath.lineTo(6.7f, 20f); iconPath.lineTo(11.2f, 17f); iconPath.lineTo(12f, 17f)
                iconPath.cubicTo(16.4f, 17f, 20f, 14.3f, 20f, 11f)
                iconPath.cubicTo(20f, 7.7f, 16.4f, 5f, 12f, 5f)
                c.drawPath(iconPath, iconPaint)
            }
            3 -> { c.drawCircle(6f, 12f, 2f, iconPaint); c.drawCircle(18f, 6f, 2f, iconPaint); c.drawCircle(18f, 18f, 2f, iconPaint); path(8f, 11f, 16f, 7f); path(8f, 13f, 16f, 17f) }
            4 -> { c.drawArc(4f, 3f, 20f, 19f, 180f, 150f, false, iconPaint); path(4f, 3f, 4f, 8f, 9f, 8f); c.drawArc(4f, 5f, 20f, 21f, 0f, 150f, false, iconPaint); path(20f, 21f, 20f, 16f, 15f, 16f) }
            6 -> path(5f, 12.5f, 9.5f, 17f, 19f, 7.5f)
            5 -> { c.drawRoundRect(3f, 4f, 21f, 20f, 2f, 2f, iconPaint); c.drawCircle(8f, 9f, 1.5f, iconPaint); path(4f, 18f, 10f, 12f, 14f, 16f, 17f, 13f, 21f, 17f) }
        }
        c.restoreToCount(state)
    }

    private var pinched = false
    private var zoomShown = 0f
    private var zoomAt = 0L
    /** Pinch zoom through the camera's own zoom range, so a phone that exposes its ultra-wide or telephoto as one logical camera switches lenses by itself. */
    private val scaleDetector = android.view.ScaleGestureDetector(context, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: android.view.ScaleGestureDetector): Boolean {
            val cam = camera ?: return true
            val state = cam.cameraInfo.zoomState.value ?: return true
            val next = (state.zoomRatio * detector.scaleFactor).coerceIn(state.minZoomRatio, state.maxZoomRatio)
            cam.cameraControl.setZoomRatio(next)
            zoomShown = next; zoomAt = SystemClock.uptimeMillis(); invalidate()
            return true
        }
    })
    private val zp = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun drawZoom(c: Canvas) {
        if (zoomAt == 0L || photo != null) return
        val t = SystemClock.uptimeMillis() - zoomAt
        if (t > 1300) { zoomAt = 0L; return }
        val alpha = if (t < 900) 1f else 1f - (t - 900) / 400f
        val label = "%.1f×".format(java.util.Locale.US, zoomShown)
        zp.textSize = 14f * d; zp.typeface = typefaceBold; zp.textAlign = Paint.Align.CENTER
        val w = zp.measureText(label) + 22f * d
        val cx = frame.centerX(); val cy = frame.top + 38f * d
        zp.style = Paint.Style.FILL; zp.color = Color.BLACK; zp.alpha = (115 * alpha).toInt()
        c.drawRoundRect(cx - w / 2, cy - 15f * d, cx + w / 2, cy + 15f * d, 10f * d, 10f * d, zp)
        zp.color = Color.WHITE; zp.alpha = (255 * alpha).toInt()
        c.drawText(label, cx, cy + 5f * d, zp)
        postInvalidateOnAnimation()
    }

    private var dragging = false
    private var ratioDragging = false
    private var gestureConsumed = false
    private var downX = 0f
    private var downY = 0f
    private var dragRange = 1f
    private var anchorY = 0f
    private var ratioDragAnchorX = 0f
    private var ratioDragStartMotion = 0f
    private var ratioDragStartIndex = 0
    private var velocity: android.view.VelocityTracker? = null
    private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop

    private fun applyBlur() {
        if (Build.VERSION.SDK_INT < 31) return
        val targetRadius = if (blur > 0.005f) 16f * d * blur else 0f
        val togglingZero = (targetRadius == 0f) != (appliedBlurRadius == 0f)
        if (appliedBlurRadius >= 0f && !togglingZero && abs(targetRadius - appliedBlurRadius) < 0.35f) return
        appliedBlurRadius = targetRadius
        previewView.setRenderEffect(
            if (targetRadius > 0f) RenderEffect.createBlurEffect(targetRadius, targetRadius, Shader.TileMode.CLAMP) else null,
        )
    }

    /** Finishes a finger-driven close: from wherever the stage is, glide to fully open or fully back on the card. */
    private fun settle(open: Boolean) {
        animation?.cancel()
        coordinator.settleDrag(open)
        val p0 = progress; val b0 = blur; val c0 = controls
        val pe = if (open) 1f else 0f; val be = if (open) 0f else 1f; val ce = if (open) 1f else 0f
        animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = (80 + 320 * abs(pe - p0)).toLong()
            interpolator = curve
            var cancelled = false
            addUpdateListener {
                val t = it.animatedValue as Float
                progress = mixFloat(p0, pe, t); blur = mixFloat(b0, be, t); controls = mixFloat(c0, ce, t)
                applyBlur(); applyPreviewTransform(); invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled || coordinator.released) return
                    if (open) {
                        progress = 1f; blur = 0f; controls = 1f
                        applyBlur(); applyPreviewTransform(); invalidate()
                        coordinator.onOpenAnimationSettled()
                        scheduleNextSampleTick()
                    } else {
                        finishClose()
                    }
                }
            })
            start()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!coordinator.isOpenOrTransitioning) return false
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            pinched = false; dragging = false; ratioDragging = false; gestureConsumed = false
            downX = event.x; downY = event.y
            velocity?.recycle(); velocity = android.view.VelocityTracker.obtain()
        }
        velocity?.addMovement(event)
        if (photo == null && !taking && !ratioDragging) {
            scaleDetector.onTouchEvent(event)
            if (event.pointerCount > 1 || scaleDetector.isInProgress) pinched = true
        }
        if (action == MotionEvent.ACTION_MOVE && !dragging && !ratioDragging && !pinched && !taking &&
            event.pointerCount == 1 && animation?.isRunning != true && controls >= 1f
        ) {
            val dy = event.y - downY
            val dx = event.x - downX
            if (photo == null && !switchingCamera && dy < -slop && -dy > abs(dx) * 1.2f) {
                dragging = true
                gestureConsumed = true
                anchorY = event.y
                dragRange = (frame.height() * 0.5f).coerceAtLeast(120f * d)
                coordinator.beginDragClose()
                mainHandler.removeCallbacks(sampleTickRunnable)
                parent?.requestDisallowInterceptTouchEvent(true)
            } else if (!exporting && abs(dx) > slop && abs(dx) > abs(dy) * 1.2f) {
                ratioDragging = true
                gestureConsumed = true
                ratioAnimation?.cancel()
                ratioDragAnchorX = event.x
                ratioDragStartMotion = ratioMotion
                ratioDragStartIndex = ratio
                parent?.requestDisallowInterceptTouchEvent(true)
            }
        }
        if (dragging) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                dragging = false
                velocity?.computeCurrentVelocity(1000)
                val vy = velocity?.yVelocity ?: 0f
                velocity?.recycle(); velocity = null
                val flingUp = vy < -700f * d
                val flingDown = vy > 700f * d
                settle(action == MotionEvent.ACTION_CANCEL || flingDown || (!flingUp && progress >= .6f))
                return true
            }
            val pull = (anchorY - event.y).coerceAtLeast(0f)
            progress = (1f - pull / dragRange).coerceIn(0f, 1f)
            controls = ((progress - .55f) / .45f).coerceIn(0f, 1f)
            blur = (1f - (progress - .45f) / .4f).coerceIn(0f, 1f)
            applyBlur(); applyPreviewTransform(); invalidate()
            return true
        }
        if (ratioDragging) {
            val span = (frame.width() * 0.45f).coerceAtLeast(120f * d)
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                ratioDragging = false
                velocity?.computeCurrentVelocity(1000)
                val vx = velocity?.xVelocity ?: 0f
                velocity?.recycle(); velocity = null
                val targetIndex = if (action == MotionEvent.ACTION_CANCEL) {
                    ratioDragStartIndex
                } else {
                    resolveSwipeTargetRatio(ratioDragStartIndex, ratioMotion, vx, 450f * d)
                }
                if (targetIndex != ratio) performTapHaptic()
                animateToRatio(targetIndex, directInterpolation = false)
                return true
            }
            ratioMotion = applyRatioSwipeDelta(ratioDragStartMotion, event.x - ratioDragAnchorX, span)
            val m = interpolateRatioMetrics(ratioMotion)
            frameRatio = m.frameHeight
            imageRatio = m.imageWidth
            safeRatio = m.safeHeight
            val nearest = ratioMotion.roundToInt().coerceIn(0, ResultPhotoRatio.entries.lastIndex)
            if (nearest != ratio) {
                ratio = nearest
                performTapHaptic()
            }
            applyPreviewTransform(); invalidate()
            return true
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            velocity?.recycle(); velocity = null
        }
        if (action == MotionEvent.ACTION_UP && !pinched && !gestureConsumed) {
            val hit = taps.lastOrNull { it.first.contains(event.x, event.y) }
            if (hit != null) hit.second.invoke() else focusAtPoint(event.x, event.y)
        }
        return true
    }

    /** Tap-to-focus like a camera app: autofocus, exposure and white balance are metered at the tapped point. */
    private fun focusAtPoint(x: Float, y: Float) {
        if (photo != null || taking || switchingCamera || controls < 1f || !frame.contains(x, y)) return
        val cam = camera ?: return
        performTapHaptic()
        runCatching {
            val (localX, localY) = mapTouchToPreviewLocal(x, y, imageRect, previewView.width, previewView.height)
            val point = previewView.meteringPointFactory.createPoint(localX, localY)
            val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE or FocusMeteringAction.FLAG_AWB)
                .setAutoCancelDuration(4, java.util.concurrent.TimeUnit.SECONDS).build()
            cam.cameraControl.startFocusAndMetering(action)
            focusX = x; focusY = y; focusAt = SystemClock.uptimeMillis(); invalidate()
        }
    }

    private fun drawFocus(c: Canvas) {
        if (focusAt == 0L || photo != null) return
        val t = SystemClock.uptimeMillis() - focusAt
        if (t > 1100) { focusAt = 0L; return }
        val settle = curve.getInterpolation((t / 220f).coerceIn(0f, 1f))
        val alpha = if (t < 700) 1f else 1f - (t - 700) / 400f
        val r = 31f * d * (1.3f - .3f * settle)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.6f * d; paint.color = Color.rgb(255, 255, 255); paint.alpha = (255 * alpha).toInt()
        c.drawCircle(focusX, focusY, r, paint)
        paint.style = Paint.Style.FILL; paint.alpha = (255 * alpha * .9f).toInt(); c.drawCircle(focusX, focusY, 2.2f * d, paint)
        postInvalidateOnAnimation()
    }

    private fun shoot() {
        val cap = capture ?: return
        if (taking || switchingCamera || coordinator.bindingInFlight) return
        performTapHaptic()
        taking = true
        val mirrorFront = coordinator.activeFront
        cap.takePicture(worker, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val result = runCatching {
                    val raw = image.toBitmap()
                    val matrix = Matrix().apply {
                        postRotate(image.imageInfo.rotationDegrees.toFloat())
                        if (mirrorFront) postScale(-1f, 1f)
                    }
                    val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
                    val normalized = normalize(rotated)
                    if (rotated !== normalized) rotated.recycle()
                    if (raw !== rotated && raw !== normalized) raw.recycle()
                    normalized
                }
                image.close()
                main.execute {
                    taking = false
                    result.onSuccess {
                        if (coordinator.released) {
                            it.recycle()
                        } else {
                            photo?.recycle(); photo = it; photoSaved = false
                            shotAt = SystemClock.uptimeMillis(); sampleAt = 0
                            galleryThumb?.recycle(); galleryThumb = thumbnail(it)
                            flashAt = SystemClock.uptimeMillis()
                            invalidate()
                        }
                    }.onFailure { toast(context.getString(R.string.result_camera_shot_failed)) }
                }
            }

            override fun onError(exception: ImageCaptureException) {
                main.execute { taking = false; toast(context.getString(R.string.result_camera_shot_failed)) }
            }
        })
    }

    /** Opens the stage straight on a picked photo, for a phone that may not use the camera. */
    fun openPhoto(bitmap: Bitmap) {
        photoOnly = true
        importPhoto(bitmap)
        open()
    }

    fun importPhoto(bitmap: Bitmap) {
        photo?.recycle()
        photo = normalize(bitmap)
        photoSaved = false
        shotAt = SystemClock.uptimeMillis()
        sampleAt = 0
        galleryThumb?.recycle()
        galleryThumb = thumbnail(photo!!)
        if (photo !== bitmap) bitmap.recycle()
        invalidate()
    }

    private fun thumbnail(bitmap: Bitmap): Bitmap {
        val scaled = Bitmap.createScaledBitmap(bitmap, 84, 112, false)
        return if (scaled === bitmap) scaled.copy(Bitmap.Config.ARGB_8888, false) else scaled
    }

    private fun normalize(bitmap: Bitmap): Bitmap {
        val w = min(bitmap.width, bitmap.height * 3 / 4); val h = w * 4 / 3
        return Bitmap.createBitmap(bitmap, (bitmap.width - w) / 2, (bitmap.height - h) / 2, w, h)
    }

    private fun export(target: Int) {
        if (exporting || ratioAnimation?.isRunning == true || ratioDragging) return
        val source = photo?.copy(Bitmap.Config.ARGB_8888, false) ?: return
        val data = presentation ?: run { source.recycle(); return }
        performTapHaptic()
        exporting = true
        val selected = ratio
        worker.execute {
            val rendered = runCatching {
                val outW = min(1440, if (selected == 0) source.height * 9 / 16 else source.width)
                val outH = when (selected) { 0 -> outW * 16 / 9; 1 -> outW; else -> outW * 4 / 3 }
                val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(out)
                val cropSpec = ResultPhotoRatio.entries[selected].crop(source.width, source.height)
                val crop = Rect(cropSpec.left, cropSpec.top, cropSpec.left + cropSpec.width, cropSpec.top + cropSpec.height)
                canvas.drawBitmap(source, crop, Rect(0, 0, outW, outH), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                val safeH = if (selected == 1) outW.toFloat() else outW * 4 / 3f
                val safe = RectF(0f, (outH - safeH) / 2, outW.toFloat(), (outH + safeH) / 2)
                val colors = FloatArray(3)
                val renderer = RecordBitmapRenderer(context, typefaceRegular, typefaceBold)
                renderer.regions(safe, data).forEachIndexed { i, r ->
                    var sum = 0.0; var n = 0
                    for (y in r.top.toInt().coerceAtLeast(0) until r.bottom.toInt().coerceAtMost(outH) step 8)
                        for (x in r.left.toInt().coerceAtLeast(0) until r.right.toInt().coerceAtMost(outW) step 8) {
                            val p = out.getPixel(x, y); sum += .2126 * Color.red(p) + .7152 * Color.green(p) + .0722 * Color.blue(p); n++
                        }
                    colors[i] = if (n > 0 && sum / n > 150) 0f else 1f
                }
                renderer.draw(canvas, safe, data, colors)
                out
            }
            source.recycle()
            main.execute {
                if (coordinator.released) { rendered.getOrNull()?.recycle(); return@execute }
                rendered.onSuccess { bitmap ->
                    if (target == 0) worker.execute {
                        val ok = ResultImageExport.save(context, bitmap, data.title); bitmap.recycle()
                        main.execute {
                            exporting = false; if (ok) photoSaved = true
                            toast(if (ok) context.getString(R.string.result_gallery_saved) else context.getString(R.string.result_photo_save_failed))
                        }
                    } else worker.execute {
                        val ok = ResultImageExport.share(context, bitmap, data.title, when (target) { 1 -> "com.instagram.android"; 2 -> "com.kakao.talk"; else -> null }, target == 1)
                        bitmap.recycle()
                        main.execute { exporting = false; if (!ok) toast(context.getString(R.string.result_share_failed)) }
                    }
                }.onFailure { exporting = false; toast(context.getString(R.string.result_image_failed)) }
            }
        }
    }

    private fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    private class RecordBitmapRenderer(
        private val context: Context,
        private val typefaceRegular: Typeface,
        private val typefaceBold: Typeface,
    ) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private fun photoStats(data: ResultPresentation): String {
            val stats = if (data.cardioOnly.isEmpty()) listOf(context.countText(
                R.plurals.result_photo_volume_sets, data.setCount, data.volumeWithUnit, data.setCount,
            )) else data.headline(context).drop(1).map { (value, unit, _) -> "$value $unit".trim() }
            if (data.cardioRows.isEmpty()) return stats.single()
            return (stats + listOfNotNull(
                "${data.kcal} kcal".takeIf { data.kcal != "—" && stats.none { it.endsWith("kcal") } },
                "${data.avgHeart} bpm".takeIf { data.avgHeart != "—" },
            )).joinToString(" · ")
        }

        private fun photoLines(data: ResultPresentation): List<String> =
            data.exercises.flatMap {
                if (it.cardio != null) listOf(it.name, it.best)
                else listOf(context.countText(R.plurals.result_photo_exercise_sets, it.sets.size, it.name, it.sets.size))
            }

        fun regions(safe: RectF, data: ResultPresentation): List<RectF> {
            val u = safe.width() / 100
            fun width(value: String, size: Float): Float {
                paint.textSize = size * u; paint.typeface = typefaceBold
                return paint.measureText(value)
            }
            val duration = data.minutes.toString()
            val unit = context.getString(R.string.unit_min_short)
            val title = dev.kyungmin.watchcoach.phone.DisplayLabels.title(context, data.title)
            val headWidth = maxOf(
                width("${data.photoDate} · $title", 2.8f),
                width(duration, 11.8f) + width(unit, 4.6f) + .5f * u,
                width(photoStats(data), 3.1f),
            )
            val markWidth = width("WATCHCOACH", 2.6f)
            val lines = photoLines(data)
            val listWidth = lines.maxOfOrNull { width(it, 3.1f) } ?: 0f
            return listOf(
                RectF(safe.left + 4.2f * u, safe.top + 4 * u, safe.left + 4.2f * u + headWidth, safe.top + 24.6f * u),
                RectF(safe.right - 3.6f * u - markWidth, safe.top + 4.2f * u, safe.right - 3.6f * u, safe.top + 7.84f * u),
                RectF(safe.right - 4.2f * u - listWidth, safe.bottom - 3.6f * u - lines.size * 4.805f * u, safe.right - 4.2f * u, safe.bottom - 3.6f * u),
            )
        }

        private fun text(canvas: Canvas, value: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean = false, right: Boolean = false, opacity: Float = 1f) {
            paint.apply {
                this.color = color; alpha = (255 * opacity).toInt(); textSize = size
                typeface = if (bold) typefaceBold else typefaceRegular
                textAlign = if (right) Paint.Align.RIGHT else Paint.Align.LEFT
                style = Paint.Style.FILL
            }
            canvas.drawText(value, x, y - paint.fontMetrics.ascent, paint)
        }

        private fun ink(t: Float): Int {
            val v = (11 + (255 - 11) * t).toInt().coerceIn(0, 255)
            return Color.rgb(v, v, (10 + 245 * t).toInt().coerceIn(0, 255))
        }

        fun draw(c: Canvas, safe: RectF, data: ResultPresentation?, colors: FloatArray, opacity: Float = 1f) {
            if (data == null) return
            val u = safe.width() / 100
            val x = safe.left + 4.2f * u; val y = safe.top + 4 * u
            val title = dev.kyungmin.watchcoach.phone.DisplayLabels.title(context, data.title)
            text(c, "${data.photoDate} · $title", x, y, 2.8f * u, ink(colors[0]), true, opacity = opacity)
            val duration = data.minutes.toString()
            val unit = context.getString(R.string.unit_min_short)
            text(c, duration, x, y + 4.92f * u, 11.8f * u, ink(colors[0]), true, opacity = opacity)
            paint.textSize = 11.8f * u; paint.typeface = typefaceBold
            val numWidth = paint.measureText(duration)
            text(c, unit, x + numWidth + .5f * u, y + 10.8f * u, 4.6f * u, ink(colors[0]), true, opacity = opacity)
            text(c, photoStats(data), x, y + 17.72f * u, 3.1f * u, ink(colors[0]), true, opacity = opacity)
            text(c, "WATCHCOACH", safe.right - 3.6f * u, y + .2f * u, 2.6f * u, ink(colors[1]), true, true, opacity * .85f)
            val line = 3.1f * u * 1.55f
            val lines = photoLines(data)
            lines.forEachIndexed { i, label ->
                text(c, label, safe.right - 4.2f * u, safe.bottom - 3.6f * u - line * (lines.size - i), 3.1f * u, ink(colors[2]), true, true, opacity)
            }
        }
    }
}
