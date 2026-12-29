package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioRecord
import dev.kyungmin.watchcoach.core.CardioSettings
import dev.kyungmin.watchcoach.core.WearSync
import dev.kyungmin.watchcoach.core.WeightUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "en-rUS-w216dp-h216dp-round-xhdpi")
class CardioPagesTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun oldPhoneWithPoundsStillUsesMetricForItsTreadmill() {
        val exercise = CardioMachine.TREADMILL.exerciseId
        val command = WearSync.richCommand("START", "session", exercise, "Treadmill", 0, 0, null, 0)
        fun parse(payload: String) = WearCommandService.commandIntent(app, "START", WearSync.parse(payload))
        assertEquals("kg", parse(command).getStringExtra("weightUnit"))
        val old = WearSync.withWeightUnits(command, WeightUnit.LB)
        assertEquals("kg", parse(old).getStringExtra("weightUnit"))
        val current = parse(WearSync.withTreadmillMiles(old))
        assertEquals("lb", current.getStringExtra("weightUnit"))
        assertEquals(CardioSettings(CardioMachine.TREADMILL), CardioSettings.decode(current.getStringExtra("cardioSettings")!!))
    }

    @Test fun watchRendersMilesAndBezelMovesByATenth() = renderWatch("us", miles = true)

    @Test
    @Config(qualifiers = "ko-rKR-w216dp-h216dp-round-xhdpi")
    fun watchRendersMetric() = renderWatch("ko", miles = false)

    private fun renderWatch(region: String, miles: Boolean) {
        WatchWorkoutOutbox(app).receivePhoneHello(listOf("1", "phone", "0", "WORKOUT_CONTROL_V1"))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
            val settings = CardioSettings(CardioMachine.INCLINE)
            val attempt = UUID.randomUUID().toString()
            val record = CardioRecord(attempt, System.currentTimeMillis() - 600_000, 600_000, settings, 650, 120, 135)
            app.sendBroadcast(Intent(WearWorkoutService.ACTION_STATE).setPackage(app.packageName)
                .putExtra("session", "preview").putExtra("setId", "set-1").putExtra("attemptId", attempt)
                .putExtra("exerciseId", settings.machine.exerciseId)
                .putExtra("exerciseName", if (miles) "Incline Treadmill" else "인클라인 러닝머신")
                .putExtra("paired", true).putExtra("running", true).putExtra("phase", "WORKING")
                .putExtra("holdExercise", true).putExtra("holdElapsedMs", 63_000L)
                .putExtra("cardioSettings", settings.encode()).putExtra("cardioRecord", record.encode())
                .putExtra("weightUnit", if (miles) "lb" else "kg").putExtra("cardioPaceTenths", 70))
            shadowOf(Looper.getMainLooper()).idle()
            layout(root)
            val face = children(root).filterIsInstance<WatchWorkoutFace>().single()
            assertTrue(face.subtitle.text.toString().contains(if (miles) "4.2 mph" else "4.0 km/h"))
            assertEquals(0, face.subtitle.layout.getEllipsisCount(0))
            if (miles) assertTrue(face.target.text.toString().contains("0.41 mi"))
            capture(root, "$region-watch")
            val pager = children(root).filterIsInstance<WatchPager>().single()
            pager.show(-1)
            layout(root)
            val edit = children(root).filterIsInstance<EditPageView>().single()
            val expected = if (miles) "2.5 mph" else "4.0 km/h"
            assertTrue(edit.repsValue.text.toString().contains(expected))
            capture(root, "$region-watch-edit")
            if (miles) {
                val event = MotionEvent.obtain(0, 0, MotionEvent.ACTION_SCROLL, 1,
                    arrayOf(MotionEvent.PointerProperties().apply { id = 0 }),
                    arrayOf(MotionEvent.PointerCoords().apply { setAxisValue(MotionEvent.AXIS_SCROLL, -1f) }),
                    0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_ROTARY_ENCODER, 0)
                try { assertTrue(activity.onGenericMotionEvent(event)) } finally { event.recycle() }
                assertTrue(edit.repsValue.text.toString().contains("2.6 mph"))
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun layout(view: View) {
        val size = View.MeasureSpec.makeMeasureSpec(432, View.MeasureSpec.EXACTLY)
        view.measure(size, size)
        view.layout(0, 0, 432, 432)
    }

    private fun children(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(children(view.getChildAt(i)))
    }

    private fun capture(root: View, name: String) {
        val directory = System.getenv("CARDIO_MILES_SCREENSHOTS") ?: return
        children(root).forEach { it.invalidate() }
        val bitmap = Bitmap.createBitmap(432, 432, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
