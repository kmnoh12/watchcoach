package dev.kyungmin.watchcoach.phone.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class ResultCameraTransitionTest {
    @get:Rule
    val compose = createComposeRule()

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
    }

    private fun makeCameraView(): Pair<ResultCameraView, TestLifecycleOwner> {
        val context = RuntimeEnvironment.getApplication()
        val owner = TestLifecycleOwner()
        val view = ResultCameraView(context, owner)
        val w = 1080
        val h = 2400
        view.cardBounds = Rect(740f, 30f, 1020f, 150f)
        view.cardFade = 1f
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, w, h)
        return view to owner
    }

    private fun advanceMainLooper(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    @Test
    fun stageBasePreviewSizeIsFixedAcrossRatiosAndTransformMatchesImageRect() {
        val stage = computeStageGeometry(viewWidth = 1080, viewHeight = 2400, density = 3f)
        for (ratio in ResultPhotoRatio.entries) {
            val geom = computeFrameGeometry(
                stage = stage,
                cardLeft = 740f, cardTop = 30f, cardRight = 1020f, cardBottom = 150f,
                progress = 1f,
                frameRatio = ratio.frameHeight,
                imageRatio = ratio.imageWidth,
            )
            assertEquals(geom.image.width(), stage.basePreviewWidth * geom.previewScaleX, 0.5f)
            assertEquals(geom.image.height(), stage.basePreviewHeight * geom.previewScaleY, 0.5f)
            assertEquals(geom.image.centerX(), stage.basePreviewCenterX + geom.previewTranslationX, 0.5f)
            assertEquals(geom.image.centerY(), stage.basePreviewCenterY + geom.previewTranslationY, 0.5f)
        }
        val portraitGeom = computeFrameGeometry(
            stage, 740f, 30f, 1020f, 150f, 1f,
            ResultPhotoRatio.PORTRAIT.frameHeight, ResultPhotoRatio.PORTRAIT.imageWidth,
        )
        val squareGeom = computeFrameGeometry(
            stage, 740f, 30f, 1020f, 150f, 1f,
            ResultPhotoRatio.SQUARE.frameHeight, ResultPhotoRatio.SQUARE.imageWidth,
        )
        assertEquals(1f, portraitGeom.previewScaleX, 0.01f)
        assertEquals(0.75f, squareGeom.previewScaleX, 0.01f)
    }

    @Test
    fun closeFromAnyRatioConvergesToCardCenterWithoutVerticalJump() {
        val stage = computeStageGeometry(viewWidth = 1080, viewHeight = 2400, density = 3f)
        val cardLeft = 740f
        val cardTop = 30f
        val cardRight = 1020f
        val cardBottom = 150f
        val cardCenterX = (cardLeft + cardRight) / 2f
        val cardCenterY = (cardTop + cardBottom) / 2f
        for (ratio in ResultPhotoRatio.entries) {
            val closed = computeFrameGeometry(
                stage, cardLeft, cardTop, cardRight, cardBottom,
                progress = 0f, frameRatio = ratio.frameHeight, imageRatio = ratio.imageWidth,
            )
            assertEquals(cardCenterX, closed.frame.centerX(), 0.5f)
            assertEquals(cardCenterY, closed.frame.centerY(), 0.5f)
            assertEquals(cardRight - cardLeft, closed.frame.width(), 0.5f)
        }
    }

    @Test
    fun directInterpolationPortraitToOriginalKeepsSafeHeightStationary() {
        val from = ResultPhotoRatio.PORTRAIT.metrics()
        val to = ResultPhotoRatio.ORIGINAL.metrics()
        listOf(0f, 0.25f, 0.5f, 0.75f, 1f).forEach { t ->
            val mid = interpolateRatioMetricsDirect(from, to, t)
            assertEquals(4f / 3f, mid.safeHeight, 0.0001f)
        }
    }

    @Test
    fun horizontalSwipeDeltaAndTargetResolutionBehaveNaturally() {
        // Dragging left (negative dx) moves forward from 9:16 (0) -> 1:1 (1)
        val halfLeft = applyRatioSwipeDelta(startPosition = 0f, dx = -150f, swipeSpanPx = 300f)
        assertEquals(0.5f, halfLeft, 0.001f)

        // Edge overscroll is rubber-banded
        val overRight = applyRatioSwipeDelta(startPosition = 0f, dx = 300f, swipeSpanPx = 300f)
        assertEquals(-0.25f, overRight, 0.001f)
        val overLeft = applyRatioSwipeDelta(startPosition = 2f, dx = -300f, swipeSpanPx = 300f)
        assertEquals(2.25f, overLeft, 0.001f)

        // Quick flick left advances even on tiny travel
        assertEquals(1, resolveSwipeTargetRatio(0, 0.1f, velocityXPxPerSec = -1600f, flingThresholdPxPerSec = 1000f))
        // Quick flick right reverses
        assertEquals(0, resolveSwipeTargetRatio(1, 0.9f, velocityXPxPerSec = 1600f, flingThresholdPxPerSec = 1000f))
        // Short slow drag snaps back
        assertEquals(0, resolveSwipeTargetRatio(0, 0.2f, velocityXPxPerSec = 0f, flingThresholdPxPerSec = 1000f))
        // Deliberate >30% drag advances
        assertEquals(1, resolveSwipeTargetRatio(0, 0.35f, velocityXPxPerSec = 0f, flingThresholdPxPerSec = 1000f))
    }

    @Test
    fun focusPointMappingMatchesFixedPreviewLocalCoordinates() {
        val image = RectF(100f, 200f, 900f, 1266.67f)
        val (cx, cy) = mapTouchToPreviewLocal(image.centerX(), image.centerY(), image, 1200, 1600)
        assertEquals(600f, cx, 0.5f)
        assertEquals(800f, cy, 0.5f)
        val (lx, ly) = mapTouchToPreviewLocal(image.left, image.top, image, 1200, 1600)
        assertEquals(0f, lx, 0.5f)
        assertEquals(0f, ly, 0.5f)
    }

    @Test
    fun fastBlurBitmapBlursSharpBoundaryWithoutCrash() {
        val src = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        for (y in 0 until 24) for (x in 0 until 24) {
            src.setPixel(x, y, if (x < 12) Color.BLACK else Color.WHITE)
        }
        val blurred = fastBlurBitmap(src, radius = 4)
        val edgePixel = blurred.getPixel(12, 12)
        val red = Color.red(edgePixel)
        assertTrue("Expected softened midpoint at boundary, got red=$red", red in 40..220)
        src.recycle()
        blurred.recycle()
    }

    @Test
    fun coordinatorSkipsRedundantBindsHandlesRapidFlipsAndRollsBackFailure() {
        val coord = CameraBindingCoordinator()
        assertTrue(coord.beginBind())
        assertFalse(coord.completeBind(success = true, attemptedFront = false))
        assertEquals(false, coord.boundFront)

        // Already bound to rear: redundant bind is skipped
        assertFalse(coord.beginBind())

        // Rapid double flip while binding: queues follow-up and ends on rear
        assertTrue(coord.requestFlip()) // desired = true, inFlight = true
        assertFalse(coord.requestFlip()) // desired = false, pendingRebind = true
        assertTrue(coord.completeBind(success = true, attemptedFront = true)) // must follow up to rear
        assertFalse(coord.completeBind(success = true, attemptedFront = false))
        assertEquals(false, coord.boundFront)
        assertFalse(coord.desiredFront)

        // Failed flip rolls back desiredFront
        assertTrue(coord.requestFlip())
        assertFalse(coord.completeBind(success = false, attemptedFront = true))
        assertEquals(false, coord.boundFront)
        assertFalse(coord.desiredFront)
    }

    @Test
    fun coordinatorCloseBehaviorAvoidsRebindOnBackAndPreservesRatioOnInterrupt() {
        val coord = CameraBindingCoordinator()
        assertTrue(coord.beginBind())
        coord.completeBind(success = true, attemptedFront = false)

        val open1 = coord.requestOpen()
        assertTrue(open1.accepted)
        assertTrue(open1.resetRatio)
        assertFalse(open1.needsBind)
        assertTrue(coord.onOpenAnimationSettled())

        // Close while on back camera -> interrupt with open -> must NOT reset ratio
        assertTrue(coord.requestClose())
        val reopen = coord.requestOpen()
        assertTrue(reopen.accepted)
        assertFalse(reopen.resetRatio)
        assertTrue(coord.onOpenAnimationSettled())

        // Complete close while on back camera -> NO rebind, only limitFps
        assertTrue(coord.requestClose())
        val settledBack = coord.onCloseAnimationSettled()
        assertFalse(settledBack.shouldRebindToBack)
        assertTrue(settledBack.shouldLimitFps)

        // Reopen, flip to front, then close -> MUST rebind back to rear after hidden
        coord.requestOpen()
        coord.onOpenAnimationSettled()
        assertTrue(coord.requestFlip())
        coord.completeBind(success = true, attemptedFront = true)
        assertTrue(coord.requestClose())
        val settledFront = coord.onCloseAnimationSettled()
        assertTrue(settledFront.shouldRebindToBack)
        assertFalse(coord.desiredFront)
    }

    @Test
    fun ratioTapAndHorizontalSwipeNeverTriggerRequestLayout() {
        val (view, _) = makeCameraView()
        var bindCalls = 0
        view.cameraBinderOverride = { _, done -> bindCalls++; done(true) }
        view.bind()
        view.simulateStreamState(PreviewView.StreamState.STREAMING)
        view.open()
        advanceMainLooper(500)
        assertEquals(CameraOpenState.OPEN, view.currentOpenState)

        val baseLayouts = view.layoutRequestCount
        val initialScaleX = view.previewView.scaleX

        // 1) Tap to switch 9:16 -> 1:1
        view.chooseRatio(1)
        advanceMainLooper(450)
        assertEquals(1, view.currentRatioIndex)
        assertEquals(baseLayouts, view.layoutRequestCount)
        assertTrue(
            "Expected preview scaleX to shrink from $initialScaleX to ~0.75, got ${view.previewView.scaleX}",
            view.previewView.scaleX < initialScaleX - 0.1f,
        )

        // 2) Tap to switch 1:1 -> 3:4
        view.chooseRatio(2)
        advanceMainLooper(450)
        assertEquals(2, view.currentRatioIndex)
        assertEquals(baseLayouts, view.layoutRequestCount)

        // 3) Horizontal swipe right -> back to 1:1
        val downAt = SystemClock.uptimeMillis()
        val y = 900f
        view.onTouchEvent(MotionEvent.obtain(downAt, downAt, MotionEvent.ACTION_DOWN, 300f, y, 0))
        view.onTouchEvent(MotionEvent.obtain(downAt, downAt + 20, MotionEvent.ACTION_MOVE, 360f, y, 0))
        view.onTouchEvent(MotionEvent.obtain(downAt, downAt + 50, MotionEvent.ACTION_MOVE, 650f, y, 0))
        view.onTouchEvent(MotionEvent.obtain(downAt, downAt + 70, MotionEvent.ACTION_UP, 700f, y, 0))
        advanceMainLooper(450)
        assertEquals(1, view.currentRatioIndex)
        assertEquals(baseLayouts, view.layoutRequestCount)

        // 4) CardBounds scroll updates while open or closed never call requestLayout
        view.cardBounds = Rect(740f, 120f, 1020f, 240f)
        assertEquals(baseLayouts, view.layoutRequestCount)

        view.release()
    }

    @Test
    fun frontBackSwitchHoldsFreezeOverlayUntilNewStreamReadyAndClears() {
        val (view, _) = makeCameraView()
        val pendingBinds = mutableListOf<Pair<Boolean, (Boolean) -> Unit>>()
        view.cameraBinderOverride = { front, done -> pendingBinds += front to done }
        view.snapshotProviderOverride = {
            Bitmap.createBitmap(180, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.DKGRAY) }
        }
        view.bind()
        pendingBinds.removeAt(0).second(true)
        view.simulateStreamState(PreviewView.StreamState.STREAMING)
        view.open()
        advanceMainLooper(500)

        view.triggerSwitchCameraForTest()
        assertTrue(view.isSwitchingCamera)
        assertEquals(1f, view.currentSwitchOverlayAlpha, 0.001f)
        assertTrue(view.currentDesiredFront)

        // Hardware unbinds -> IDLE, bind finishes, still holding overlay before STREAMING
        view.simulateStreamState(PreviewView.StreamState.IDLE)
        pendingBinds.removeAt(0).second(true)
        advanceMainLooper(80)
        assertTrue(view.isSwitchingCamera)
        assertTrue(view.currentSwitchOverlayAlpha > 0.5f)
        assertEquals(true, view.isBoundFront)

        // Draw frame while overlay active (ensures no bitmap/canvas crash)
        val canvasBitmap = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(canvasBitmap))
        canvasBitmap.recycle()

        // New lens starts STREAMING -> settles 60ms -> fades overlay out smoothly
        view.simulateStreamState(PreviewView.StreamState.STREAMING)
        advanceMainLooper(400)
        assertFalse(view.isSwitchingCamera)
        assertEquals(0f, view.currentSwitchOverlayAlpha, 0.001f)

        view.release()
    }

    @Test
    fun closeFromSquarePreservesRatioDuringExitAndSkipsUnnecessaryBackRebind() {
        val (view, _) = makeCameraView()
        var bindCalls = 0
        var closedCalled = false
        view.onClosed = { closedCalled = true }
        view.cameraBinderOverride = { _, done -> bindCalls++; done(true) }
        view.bind()
        assertEquals(1, bindCalls)
        view.simulateStreamState(PreviewView.StreamState.STREAMING)
        view.open()
        advanceMainLooper(500)

        view.chooseRatio(1)
        advanceMainLooper(450)
        assertEquals(1, view.currentRatioIndex)

        val layoutsBeforeClose = view.layoutRequestCount
        view.close()
        // Immediately on close start, ratio must NOT snap back to 0!
        assertEquals(1, view.currentRatioIndex)
        assertEquals(CameraOpenState.CLOSING, view.currentOpenState)

        advanceMainLooper(500)
        assertTrue(closedCalled)
        assertEquals(CameraOpenState.CLOSED, view.currentOpenState)
        assertEquals(0, view.currentRatioIndex)
        assertEquals(layoutsBeforeClose, view.layoutRequestCount)
        // Already on back camera -> NO rebind!
        assertEquals(1, bindCalls)

        view.release()
    }

    @Test
    fun closeFromFrontCameraRebindsBackToRearAfterHidden() {
        val (view, _) = makeCameraView()
        val bindHistory = mutableListOf<Boolean>()
        view.cameraBinderOverride = { front, done -> bindHistory += front; done(true) }
        view.bind()
        view.simulateStreamState(PreviewView.StreamState.STREAMING)
        view.open()
        advanceMainLooper(500)

        view.triggerSwitchCameraForTest()
        view.simulateStreamState(PreviewView.StreamState.IDLE)
        view.simulateStreamState(PreviewView.StreamState.STREAMING)
        advanceMainLooper(400)
        assertEquals(listOf(false, true), bindHistory)

        view.close()
        advanceMainLooper(500)
        assertEquals(CameraOpenState.CLOSED, view.currentOpenState)
        assertEquals(listOf(false, true, false), bindHistory)
        assertEquals(false, view.isBoundFront)

        view.release()
    }

    @Test
    fun reopenMidCloseReversesSmoothlyWithoutResettingRatio() {
        val (view, _) = makeCameraView()
        view.cameraBinderOverride = { _, done -> done(true) }
        view.bind()
        view.simulateStreamState(PreviewView.StreamState.STREAMING)
        view.open()
        advanceMainLooper(500)
        view.chooseRatio(2)
        advanceMainLooper(450)
        assertEquals(2, view.currentRatioIndex)

        view.close()
        assertEquals(CameraOpenState.CLOSING, view.currentOpenState)
        assertEquals(2, view.currentRatioIndex)

        view.open()
        assertEquals(CameraOpenState.OPENING, view.currentOpenState)
        assertEquals(2, view.currentRatioIndex)
        advanceMainLooper(500)
        assertEquals(CameraOpenState.OPEN, view.currentOpenState)
        assertEquals(2, view.currentRatioIndex)

        view.release()
    }

    @Test
    fun coldStartVeilLiftsSmoothlyOnceStreamingStarts() {
        val (view, _) = makeCameraView()
        view.cameraBinderOverride = { _, done -> done(true) }
        view.open()
        assertEquals(1f, view.currentColdStartVeil, 0.001f)
        advanceMainLooper(500)
        assertEquals(CameraOpenState.OPEN, view.currentOpenState)
        assertEquals(1f, view.currentColdStartVeil, 0.001f)

        view.simulateStreamState(PreviewView.StreamState.STREAMING)
        advanceMainLooper(300)
        assertEquals(0f, view.currentColdStartVeil, 0.001f)

        view.release()
    }

    @Test
    fun rapidDoubleFlipOnViewStaysSyncedWithHardware() {
        val (view, _) = makeCameraView()
        val pending = mutableListOf<Pair<Boolean, (Boolean) -> Unit>>()
        view.cameraBinderOverride = { front, done -> pending += front to done }
        view.bind()
        pending.removeAt(0).second(true)
        view.simulateStreamState(PreviewView.StreamState.STREAMING)
        view.open()
        advanceMainLooper(500)

        view.triggerSwitchCameraForTest()
        view.triggerSwitchCameraForTest()
        assertEquals(1, pending.size)
        assertEquals(true, pending[0].first)
        assertFalse(view.currentDesiredFront)

        // First bind finishes -> automatically follows up to back lens
        pending.removeAt(0).second(true)
        assertEquals(1, pending.size)
        assertEquals(false, pending[0].first)
        pending.removeAt(0).second(true)
        view.simulateStreamState(PreviewView.StreamState.IDLE)
        view.simulateStreamState(PreviewView.StreamState.STREAMING)
        advanceMainLooper(400)
        assertEquals(false, view.isBoundFront)
        assertFalse(view.isSwitchingCamera)

        view.release()
    }

    @Test
    fun resultCameraViewMountsAndTransitionsCleanlyInsideComposeAndroidView() {
        val owner = TestLifecycleOwner()
        var camera: ResultCameraView? = null
        compose.setContent {
            AndroidView(
                factory = { ctx ->
                    ResultCameraView(ctx, owner).also { v ->
                        v.cardBounds = Rect(700f, 24f, 1000f, 140f)
                        v.cardFade = 1f
                        v.cameraBinderOverride = { _, done -> done(true) }
                        v.bind()
                        camera = v
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
        compose.waitForIdle()
        val view = requireNotNull(camera)
        view.simulateStreamState(PreviewView.StreamState.STREAMING)
        val layoutsBefore = view.layoutRequestCount
        view.open()
        advanceMainLooper(500)
        assertEquals(CameraOpenState.OPEN, view.currentOpenState)
        view.chooseRatio(1)
        advanceMainLooper(450)
        assertEquals(1, view.currentRatioIndex)
        view.close()
        advanceMainLooper(500)
        assertEquals(CameraOpenState.CLOSED, view.currentOpenState)
        assertEquals(layoutsBefore, view.layoutRequestCount)
        view.release()
    }
}
