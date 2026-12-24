package dev.kyungmin.watchcoach.phone

import android.content.res.Configuration
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * A fold or resize must not rebuild the calibration camera: the recording, its rep counter and the auto-start
 * state live in the Activity. No camera frames here; the real fold needs a device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CalibrationCameraFoldTest {
    private fun field(activity: CalibrationCameraActivity, name: String) =
        CalibrationCameraActivity::class.java.getDeclaredField(name).apply { isAccessible = true }

    @Test fun recordingProgressSurvivesFoldAndResize() {
        RuntimeEnvironment.setQualifiers("ko-rKR-w360dp-h780dp-port-xhdpi")
        val intent = android.content.Intent(RuntimeEnvironment.getApplication(), CalibrationCameraActivity::class.java)
            .putExtra("exerciseId", "dumbbell_curl").putExtra("exerciseName", "덤벨 컬")
        val controller = Robolectric.buildActivity(CalibrationCameraActivity::class.java, intent).create().start().resume().visible()
        val activity = controller.get()
        try {
            val preview = field(activity, "preview").get(activity) as View
            val overlay = field(activity, "overlay").get(activity)
            val finalizer = field(activity, "finalizer\$delegate").get(activity)
            field(activity, "autoStartArmed").set(activity, false)
            field(activity, "frameIndex").set(activity, 217L)
            fun change(edit: Configuration.() -> Unit) =
                controller.configurationChange(Configuration(controller.get().resources.configuration).apply(edit))
            fun window(width: Int, height: Int, size: Int, dpi: Int = 320): Configuration.() -> Unit = {
                screenWidthDp = width
                screenHeightDp = height
                smallestScreenWidthDp = minOf(width, height)
                orientation = if (width > height) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
                screenLayout = (screenLayout and Configuration.SCREENLAYOUT_SIZE_MASK.inv()) or size
                densityDpi = dpi
            }
            listOf(
                window(830, 900, Configuration.SCREENLAYOUT_SIZE_LARGE, 340),
                window(360, 780, Configuration.SCREENLAYOUT_SIZE_NORMAL),
                window(360, 374, Configuration.SCREENLAYOUT_SIZE_SMALL),
            ).forEach { edit ->
                change(edit)
                assertSame(activity, controller.get())
                assertSame(preview, field(activity, "preview").get(activity))
                assertSame(overlay, field(activity, "overlay").get(activity))
                assertSame(finalizer, field(activity, "finalizer\$delegate").get(activity))
                assertEquals(false, field(activity, "autoStartArmed").get(activity))
                assertEquals(217L, field(activity, "frameIndex").get(activity))
            }
            // The check can fail: a change the Activity does not declare does rebuild it.
            change { fontScale = 1.5f }
            assertNotSame(activity, controller.get())
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
