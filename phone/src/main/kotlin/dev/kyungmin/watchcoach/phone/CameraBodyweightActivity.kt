package dev.kyungmin.watchcoach.phone

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Rational
import android.util.Size
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.camera.view.transform.CoordinateTransform
import androidx.camera.view.transform.ImageProxyTransformFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import dev.kyungmin.watchcoach.core.CameraBodySide
import dev.kyungmin.watchcoach.core.CameraLandmark
import dev.kyungmin.watchcoach.phone.ui.CameraBodyweightScreen
import dev.kyungmin.watchcoach.phone.ui.CameraBodyweightUiState
import java.util.concurrent.Executors

/**
 * Watch-free phone-camera bodyweight rep counting screen (beta: push-up variants + bodyweight squat).
 * Runs CameraX + MediaPipe [PoseLandmarker] strictly in memory (no video recording or file output)
 * and returns the measured rep count via [CameraBodyweightContract] on auto-end or manual finish.
 */
class CameraBodyweightActivity : ComponentActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private lateinit var request: CameraBodyweightLaunchRequest
    private lateinit var session: CameraBodyweightSession
    private lateinit var preview: PreviewView
    private lateinit var overlay: BodyweightPoseOverlay

    private var ui by mutableStateOf(CameraBodyweightUiState())

    private var provider: ProcessCameraProvider? = null
    private var analysis: ImageAnalysis? = null
    private var cameraPreview: Preview? = null
    private var pose: PoseLandmarker? = null

    @Volatile private var lensFacing = CameraSelector.LENS_FACING_FRONT
    @Volatile private var closing = false
    @Volatile private var lensEpochVersion = 0
    private var observedLensEpoch = -1
    private var lensOriginCameraNs = -1L
    private var lensTimelineBaseNs = 0L
    private var lastTimelineNs = -1L
    private var lastModelMs = -1L

    private var permissionBlocked = false
    private var resultDelivered = false
    private var pendingAutoEndResult: CameraBodyweightResult? = null
    private val finishAutoEndRunnable = Runnable {
        pendingAutoEndResult?.let(::deliverResultOnce)
    }

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            permissionBlocked = false
            ui = ui.copy(permissionNeeded = false, statusText = lab("카메라를 준비하는 중…", "Starting camera…"))
            startCameraPipeline()
        } else {
            permissionBlocked = !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
            ui = ui.copy(
                permissionNeeded = true,
                statusText = if (permissionBlocked) {
                    lab("설정 › 권한에서 카메라를 허용해 주세요", "Allow camera in Settings › Permissions")
                } else {
                    lab("자동 측정을 시작하려면 카메라 권한이 필요합니다", "Camera permission is required for auto count")
                },
            )
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        request = CameraBodyweightLaunchRequest.fromIntent(intent)
        session = CameraBodyweightSession(request)
        lensFacing = if (request.preferFrontCamera) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK

        preview = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        overlay = BodyweightPoseOverlay()

        ui = CameraBodyweightUiState(
            exerciseName = request.exerciseName.ifBlank { request.exerciseId },
            mode = session.mode,
            supported = session.supported,
            reps = 0,
            targetReps = request.targetReps,
            isFrontCamera = lensFacing == CameraSelector.LENS_FACING_FRONT,
            statusText = if (session.supported) {
                lab("카메라를 준비하는 중…", "Starting camera…")
            } else {
                lab("이 운동은 카메라 자동 측정(베타)을 지원하지 않습니다", "This exercise does not support camera auto count (beta)")
            },
            guidanceHint = CameraBodyweightGuidance.angleTipFor(session.mode),
        )

        setContent {
            CameraBodyweightScreen(
                ui = ui,
                preview = preview,
                overlay = overlay,
                onSwitchCamera = ::switchCamera,
                onManualComplete = ::finishManually,
                onCancel = ::cancelSession,
                onRequestPermission = ::requestCameraPermission,
                onCopyError = ::copyFailureReport,
            )
        }

        if (!session.supported) return

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCameraPipeline()
        } else {
            ui = ui.copy(
                permissionNeeded = true,
                statusText = lab("자동 측정을 시작하려면 카메라 권한이 필요합니다", "Camera permission is required for auto count"),
            )
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onResume() {
        super.onResume()
        if (session.supported && ui.permissionNeeded &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        ) {
            permissionBlocked = false
            ui = ui.copy(permissionNeeded = false, statusText = lab("카메라를 준비하는 중…", "Starting camera…"))
            startCameraPipeline()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val rotation = preview.display?.rotation ?: return
        cameraPreview?.targetRotation = rotation
        analysis?.targetRotation = rotation
    }

    override fun onStop() {
        val pending = pendingAutoEndResult
        if (pending != null && !resultDelivered) {
            main.removeCallbacks(finishAutoEndRunnable)
            deliverResultOnce(pending)
        }
        super.onStop()
    }

    override fun onDestroy() {
        closing = true
        main.removeCallbacks(finishAutoEndRunnable)
        analysis?.clearAnalyzer()
        runCatching { provider?.unbindAll() }
        worker.execute {
            runCatching { pose?.close() }
            pose = null
        }
        worker.shutdown()
        super.onDestroy()
    }

    private fun requestCameraPermission() {
        if (permissionBlocked) {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null),
                ),
            )
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun copyFailureReport() {
        val report = ui.failureReport ?: return
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText(lab("카메라 초기화 오류", "Camera init error"), report))
        Toast.makeText(this, lab("오류 정보를 복사했습니다", "Error info copied"), Toast.LENGTH_SHORT).show()
    }

    private fun startCameraPipeline() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (closing || isFinishing || isDestroyed) return@addListener
            runCatching {
                val cameraProvider = future.get()
                provider = cameraProvider
                val hasFront = runCatching { cameraProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) }.getOrDefault(false)
                val hasBack = runCatching { cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) }.getOrDefault(false)
                if (lensFacing == CameraSelector.LENS_FACING_FRONT && !hasFront && hasBack) {
                    lensFacing = CameraSelector.LENS_FACING_BACK
                } else if (lensFacing == CameraSelector.LENS_FACING_BACK && !hasBack && hasFront) {
                    lensFacing = CameraSelector.LENS_FACING_FRONT
                }
                ui = ui.copy(
                    isFrontCamera = lensFacing == CameraSelector.LENS_FACING_FRONT,
                    canSwitchCamera = hasFront && hasBack,
                )
                bindCameraUseCases(cameraProvider)
            }.onFailure { error ->
                val report = CameraInitializationFailure.save(this, "CAMERA_BIND", error)
                ui = ui.copy(
                    cameraReady = false,
                    failureReport = report,
                    statusText = lab("카메라를 시작하지 못했습니다. 오류 정보를 복사해 주세요", "Camera didn't start. Copy the error info"),
                )
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCameraUseCases(cameraProvider: ProcessCameraProvider) {
        val resolution = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(
                    Size(640, 480),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                ),
            )
            .build()
        val nextPreview = Preview.Builder()
            .setResolutionSelector(resolution)
            .build()
            .also { it.setSurfaceProvider(preview.surfaceProvider) }
        val nextAnalysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(resolution)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()

        analysis?.clearAnalyzer()
        cameraProvider.unbindAll()

        val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        val viewPort = ViewPort.Builder(
            Rational(3, 4),
            preview.display?.rotation ?: Surface.ROTATION_0,
        ).setScaleType(ViewPort.FIT).build()

        cameraProvider.bindToLifecycle(
            this,
            selector,
            UseCaseGroup.Builder()
                .setViewPort(viewPort)
                .addUseCase(nextPreview)
                .addUseCase(nextAnalysis)
                .build(),
        )
        cameraPreview = nextPreview
        analysis = nextAnalysis
        lensEpochVersion++

        worker.execute {
            if (closing) return@execute
            runCatching {
                if (pose == null) {
                    pose = PoseLandmarker.createFromOptions(
                        this,
                        PoseLandmarker.PoseLandmarkerOptions.builder()
                            .setBaseOptions(BaseOptions.builder().setModelAssetPath("pose_landmarker_lite.task").build())
                            .setRunningMode(RunningMode.VIDEO)
                            .setNumPoses(2)
                            .setMinPoseDetectionConfidence(0.6f)
                            .setMinPosePresenceConfidence(0.6f)
                            .setMinTrackingConfidence(0.6f)
                            .build(),
                    )
                }
                nextAnalysis.setAnalyzer(worker, ::analyzeFrame)
                main.post {
                    if (!closing && !resultDelivered) {
                        ui = ui.copy(
                            cameraReady = true,
                            failureReport = null,
                            statusText = CameraBodyweightGuidance.statusFor(session.latestSnapshot, session.mode),
                        )
                    }
                }
            }.onFailure { error ->
                val report = CameraInitializationFailure.save(this, "POSE_INIT", error)
                main.post {
                    if (!closing) {
                        ui = ui.copy(
                            cameraReady = false,
                            failureReport = report,
                            statusText = lab("관절 인식을 시작하지 못했습니다. 오류 정보를 복사해 주세요", "Joint detection didn't start. Copy the error info"),
                        )
                    }
                }
            }
        }
    }

    private fun switchCamera() {
        if (closing || resultDelivered || !session.supported || !ui.canSwitchCamera) return
        val cameraProvider = provider ?: return
        val target = if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
            CameraSelector.LENS_FACING_BACK
        } else {
            CameraSelector.LENS_FACING_FRONT
        }
        val selector = CameraSelector.Builder().requireLensFacing(target).build()
        if (!runCatching { cameraProvider.hasCamera(selector) }.getOrDefault(false)) return

        lensFacing = target
        ui = ui.copy(isFrontCamera = lensFacing == CameraSelector.LENS_FACING_FRONT)
        worker.execute {
            session.onCameraSwitched()
            val snap = session.latestSnapshot
            main.post {
                overlay.points = emptyList()
                overlay.activeSide = null
                overlay.invalidate()
                if (snap != null && !resultDelivered) {
                    ui = ui.copy(
                        reps = snap.reps,
                        phase = snap.phase,
                        notice = snap.notice,
                        ready = snap.ready,
                        stabilizationProgress = snap.stabilizationProgress.toFloat(),
                        statusText = CameraBodyweightGuidance.statusFor(snap, session.mode),
                    )
                }
            }
        }
        runCatching { bindCameraUseCases(cameraProvider) }.onFailure { error ->
            val report = CameraInitializationFailure.save(this, "CAMERA_BIND", error)
            ui = ui.copy(
                failureReport = report,
                statusText = lab("카메라 전환에 실패했습니다. 오류 정보를 복사해 주세요", "Failed to switch camera. Copy the error info"),
            )
        }
    }

    private fun analyzeFrame(image: ImageProxy) {
        var bitmap: Bitmap? = null
        try {
            if (closing || resultDelivered || session.finishedResult != null) return
            val landmarker = pose ?: return

            val timelineNs = normalizeMonotonicNs(image.imageInfo.timestamp)
            val modelMs = (timelineNs / 1_000_000L).let { ms ->
                if (ms <= lastModelMs) lastModelMs + 1L else ms
            }
            lastModelMs = modelMs

            val original = image.toBitmap()
            val rotation = image.imageInfo.rotationDegrees
            val crop = image.cropRect
            bitmap = if (rotation == 0 && crop == Rect(0, 0, original.width, original.height)) {
                original
            } else {
                Bitmap.createBitmap(
                    original,
                    crop.left,
                    crop.top,
                    crop.width(),
                    crop.height(),
                    Matrix().apply { postRotate(rotation.toFloat()) },
                    true,
                ).also { original.recycle() }
            }

            val sourceTransform = ImageProxyTransformFactory().apply {
                isUsingRotationDegrees = true
                isUsingCropRect = true
            }.getOutputTransform(image)

            val result = bitmap.withDetectorImage { mp -> landmarker.detectForVideo(mp, modelMs) }
            val normalized = result.landmarks().map { points ->
                points.map {
                    CameraLandmark(
                        x = it.x().toDouble(),
                        y = it.y().toDouble(),
                        z = it.z().toDouble(),
                        visibility = it.visibility().orElse(null)?.toDouble(),
                        presence = it.presence().orElse(null)?.toDouble(),
                    )
                }
            }
            val world = result.worldLandmarks().map { points ->
                points.map {
                    CameraLandmark(
                        x = it.x().toDouble(),
                        y = it.y().toDouble(),
                        z = it.z().toDouble(),
                        visibility = it.visibility().orElse(null)?.toDouble(),
                        presence = it.presence().orElse(null)?.toDouble(),
                    )
                }
            }

            val peopleCount = normalized.size
            val singleImage = if (peopleCount == 1) normalized.single() else null
            val singleWorld = if (peopleCount == 1 && world.size == 1) world.single() else null

            val outcome = session.onFrame(
                timestampNs = timelineNs,
                imageLandmarks = singleImage,
                worldLandmarks = singleWorld,
                peopleCount = peopleCount,
            )

            val frameWidth = bitmap.width
            val frameHeight = bitmap.height
            val snapshot = outcome.snapshot
            val completed = outcome.completedResult

            main.post {
                if (closing) return@post
                overlay.frameToView = preview.outputTransform?.let { target ->
                    Matrix().also { CoordinateTransform(sourceTransform, target).transform(it) }
                }
                overlay.points = singleImage.orEmpty()
                overlay.frameWidth = frameWidth
                overlay.frameHeight = frameHeight
                overlay.activeSide = snapshot?.activeSide
                overlay.ready = snapshot?.ready == true
                overlay.invalidate()

                if (outcome.repEvent != null) {
                    vibratePulse(REP_HAPTIC_MS)
                }
                if (snapshot != null && !resultDelivered) {
                    ui = ui.copy(
                        reps = snapshot.reps,
                        phase = snapshot.phase,
                        notice = snapshot.notice,
                        ready = snapshot.ready,
                        stabilizationProgress = snapshot.stabilizationProgress.toFloat(),
                        statusText = CameraBodyweightGuidance.statusFor(snapshot, session.mode),
                        autoEndText = completed?.let { CameraBodyweightGuidance.autoEndMessage(it.endMode, it.reps) },
                    )
                }
                if (completed != null && pendingAutoEndResult == null && !resultDelivered) {
                    pendingAutoEndResult = completed
                    vibratePulse(AUTO_END_HAPTIC_MS)
                    main.postDelayed(finishAutoEndRunnable, AUTO_END_FINISH_DELAY_MS)
                }
            }
        } catch (error: Throwable) {
            val report = CameraInitializationFailure.report("FRAME_PROCESSING", error)
            main.post {
                if (!closing && !resultDelivered) {
                    ui = ui.copy(
                        failureReport = report,
                        statusText = lab("카메라 프레임을 처리하지 못했습니다. 오류 정보를 확인해 주세요", "Couldn't process camera frames. Check the error info"),
                    )
                }
            }
        } finally {
            bitmap?.recycle()
            image.close()
        }
    }

    /**
     * Guarantees strictly increasing nanosecond timestamps across front/rear camera rebinds
     * even on devices where front and back camera sensors expose different timestamp origins.
     */
    private fun normalizeMonotonicNs(rawCameraNs: Long): Long {
        val currentEpoch = lensEpochVersion
        if (currentEpoch != observedLensEpoch || lensOriginCameraNs < 0L) {
            observedLensEpoch = currentEpoch
            lensOriginCameraNs = rawCameraNs
            lensTimelineBaseNs = if (lastTimelineNs >= 0L) lastTimelineNs + LENS_SWITCH_STEP_NS else 0L
        }
        val delta = (rawCameraNs - lensOriginCameraNs).coerceAtLeast(0L)
        val candidate = lensTimelineBaseNs + delta
        val monotonic = if (lastTimelineNs >= 0L && candidate <= lastTimelineNs) {
            lastTimelineNs + MIN_FRAME_STEP_NS
        } else {
            candidate
        }
        lastTimelineNs = monotonic
        return monotonic
    }

    private fun finishManually() {
        if (resultDelivered) return
        val existing = pendingAutoEndResult
        if (existing != null) {
            main.removeCallbacks(finishAutoEndRunnable)
            deliverResultOnce(existing)
            return
        }
        val result = session.completeManually() ?: return
        vibratePulse(AUTO_END_HAPTIC_MS)
        deliverResultOnce(result)
    }

    private fun cancelSession() {
        if (resultDelivered) return
        resultDelivered = true
        main.removeCallbacks(finishAutoEndRunnable)
        setResult(Activity.RESULT_CANCELED)
        finish()
    }

    private fun deliverResultOnce(result: CameraBodyweightResult) {
        if (resultDelivered) return
        resultDelivered = true
        pendingAutoEndResult = null
        main.removeCallbacks(finishAutoEndRunnable)
        setResult(Activity.RESULT_OK, result.toIntent())
        finish()
    }

    private fun vibratePulse(durationMs: Long) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (!vibrator.hasVibrator()) return
            vibrator.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    private inner class BodyweightPoseOverlay : View(this@CameraBodyweightActivity) {
        var frameToView: Matrix? = null
        var points: List<CameraLandmark> = emptyList()
        var frameWidth = 1
        var frameHeight = 1
        var activeSide: CameraBodySide? = null
        var ready: Boolean = false

        private val dp = resources.displayMetrics.density
        private val activeColor = Color.rgb(99, 214, 222)
        private val readyColor = Color.rgb(72, 224, 134)
        private val secondaryColor = Color.rgb(210, 218, 220)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = 3 * dp
            strokeCap = Paint.Cap.ROUND
        }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * dp
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val mapping = frameToView ?: return
            if (points.isEmpty()) return

            fun position(p: CameraLandmark) =
                floatArrayOf((p.x * frameWidth).toFloat(), (p.y * frameHeight).toFloat()).also(mapping::mapPoints)

            fun confidence(p: CameraLandmark) = minOf(p.visibility ?: 0.0, p.presence ?: 0.0)

            val activeJoints = when (activeSide) {
                CameraBodySide.LEFT -> setOf(11, 13, 15, 23, 25, 27)
                CameraBodySide.RIGHT -> setOf(12, 14, 16, 24, 26, 28)
                null -> emptySet()
            }
            val leadColor = if (ready) readyColor else activeColor
            val edges = listOf(
                11 to 12,
                11 to 13, 13 to 15,
                12 to 14, 14 to 16,
                11 to 23, 12 to 24, 23 to 24,
                23 to 25, 25 to 27,
                24 to 26, 26 to 28,
            )

            edges.forEach { (a, b) ->
                val first = points.getOrNull(a) ?: return@forEach
                val second = points.getOrNull(b) ?: return@forEach
                val c = minOf(confidence(first), confidence(second))
                if (c < 0.2) return@forEach
                val onActiveSide = a in activeJoints && b in activeJoints
                line.color = if (onActiveSide) leadColor else secondaryColor
                line.alpha = when {
                    c < 0.55 -> 65
                    onActiveSide -> 240
                    else -> 150
                }
                val aPoint = position(first)
                val bPoint = position(second)
                canvas.drawLine(aPoint[0], aPoint[1], bPoint[0], bPoint[1], line)
            }

            edges.flatMap { listOf(it.first, it.second) }.toSet().forEach { index ->
                val p = points.getOrNull(index) ?: return@forEach
                val c = confidence(p)
                if (c < 0.2) return@forEach
                val strong = c >= 0.55
                val onActiveSide = index in activeJoints
                dot.alpha = if (strong) 245 else 110
                ring.color = if (onActiveSide) leadColor else secondaryColor
                ring.alpha = if (strong) 255 else 110
                val radius = (if (strong && onActiveSide) 5f else if (strong) 4f else 3f) * dp
                val pt = position(p)
                canvas.drawCircle(pt[0], pt[1], radius, dot)
                canvas.drawCircle(pt[0], pt[1], radius, ring)
            }
        }
    }

    companion object {
        private const val AUTO_END_FINISH_DELAY_MS = 450L
        private const val REP_HAPTIC_MS = 28L
        private const val AUTO_END_HAPTIC_MS = 70L
        private const val LENS_SWITCH_STEP_NS = 50_000_000L
        private const val MIN_FRAME_STEP_NS = 1_000_000L
    }
}
