package dev.kyungmin.watchcoach.phone

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import dev.kyungmin.watchcoach.phone.ui.CameraOpenState
import dev.kyungmin.watchcoach.phone.ui.DesignedWorkoutResult
import dev.kyungmin.watchcoach.phone.ui.ResultCameraView
import dev.kyungmin.watchcoach.phone.ui.ResultUi
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

/** The camera is refused on the result screen: the system photo picker opens instead, and the card takes its photo. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h740dp-mdpi")
class DesignedWorkoutResultCameraRefusedTest {
    private lateinit var screen: ActivityController<ComponentActivity>
    private val activity get() = screen.get()

    @Before fun open() {
        screen = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activity.setContent { DesignedWorkoutResult(ResultUi("등·이두", "", emptyList(), "", sessionId = "none"), {}, {}) }
        idle()
    }

    // Compose keeps one main-thread dispatcher for every test here: leave nothing queued on it.
    @After fun close() { screen.pause().stop().destroy(); idle() }

    private fun idle() {
        repeat(30) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); Thread.sleep(5) }
    }

    private fun tap(view: View, x: Float, y: Float) {
        val at = android.os.SystemClock.uptimeMillis()
        for ((action, time) in listOf(MotionEvent.ACTION_DOWN to at, MotionEvent.ACTION_UP to at + 40)) {
            MotionEvent.obtain(at, time, action, x, y, 0).also { view.dispatchTouchEvent(it); it.recycle() }
        }
        idle()
    }

    private fun camera(): ResultCameraView {
        fun find(view: View): ResultCameraView? = view as? ResultCameraView
            ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { find(group.getChildAt(it)) } }
        return requireNotNull(find(activity.window.decorView))
    }

    private fun draw() = camera().let { view ->
        view.draw(android.graphics.Canvas(Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)))
    }

    /** Taps the photo button in the header and refuses the camera; returns what opens next. */
    private fun refuseCamera(): Intent {
        val button = camera().cardBounds
        tap(activity.window.decorView, button.center.x, button.center.y)
        val asked = shadowOf(activity).lastRequestedPermission
        assertArrayEquals(arrayOf(Manifest.permission.CAMERA), asked.requestedPermissions)
        shadowOf(activity).nextStartedActivityForResult
        activity.onRequestPermissionsResult(asked.requestCode, asked.requestedPermissions, intArrayOf(PackageManager.PERMISSION_DENIED))
        idle()
        return shadowOf(activity).nextStartedActivityForResult.intent
    }

    @Test fun thePickedPhotoFillsTheCardWithoutTheCamera() {
        val picker = refuseCamera()
        assertEquals(MediaStore.ACTION_PICK_IMAGES, picker.action)
        val file = File(activity.cacheDir, "picked.png")
        file.outputStream().use { out ->
            Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(90, 120, 160)) }
                .compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        shadowOf(activity).receiveResult(picker, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
        idle(); draw()
        assertEquals(CameraOpenState.OPEN, camera().currentOpenState)
        assertNull("nothing binds a camera that may not be used", camera().isBoundFront)

        // The photo's top left button closes: there is no camera to take it again with.
        val view = camera()
        var frameX = 0f; var frameY = 0f
        ResultCameraView::class.java.getDeclaredField("frame").apply { isAccessible = true }
            .let { (it.get(view) as android.graphics.RectF).let { frame -> frameX = frame.left + 30; frameY = frame.top + 29 } }
        tap(view, frameX, frameY)
        assertEquals(CameraOpenState.CLOSED, view.currentOpenState)
        assertNull(view.isBoundFront)
    }

    @Test fun closingThePickerLeavesTheResultAsItWas() {
        val picker = refuseCamera()
        shadowOf(activity).receiveResult(picker, Activity.RESULT_CANCELED, null)
        idle()
        assertEquals(CameraOpenState.CLOSED, camera().currentOpenState)
        assertNull(camera().isBoundFront)
    }
}
