package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Looper
import android.view.View
import dev.kyungmin.watchcoach.core.WatchWorkoutControl
import dev.kyungmin.watchcoach.core.WatchWorkoutAction
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** The other arm is never a question: it waits with a skip, also for an old AWAITING snapshot. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ko-rKR-w216dp-h216dp-round-xhdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class OneArmDecisionVisibilityReproTest {
    private val app get() = RuntimeEnvironment.getApplication()
    @Before fun avoidAnimationClockAdvances() {
        // Keep Handler deadlines deterministic; completion-cover durations stay unchanged.
        android.provider.Settings.Global.putFloat(app.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
    }
    private fun state(running: Boolean, phase: String, exerciseId: String = "single_arm_cable_reverse_fly") {
        app.sendBroadcast(Intent(WearWorkoutService.ACTION_STATE).setPackage(app.packageName)
            .putExtra("session", "s").putExtra("setId", "set").putExtra("attemptId", "a")
            .putExtra("exerciseId", exerciseId).putExtra("exerciseName", "원암 케이블 리버스 플라이")
            .putExtra("paired", true).putExtra("running", running).putExtra("resting", false).putExtra("paused", false)
            .putExtra("setIndex", 0).putExtra("reps", 12).putExtra("targetReps", 12)
            .putExtra("phase", phase))
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun field(activity: MainActivity, name: String): Any? = MainActivity::class.java
        .getDeclaredField(name).apply { isAccessible = true }.get(activity)

    @Test fun legExercisesNameTheOtherLegAndTheTextFitsTheRoundScreen() {
        WatchWorkoutOutbox(app).receivePhoneHello(listOf("1", "phone", "0", "WORKOUT_CONTROL_V1"))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val root = controller.get().findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
            val face = field(controller.get(), "face") as WatchWorkoutFace
            fun render(name: String) {
                root.measure(View.MeasureSpec.makeMeasureSpec(432, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(432, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, 432, 432)
                System.getenv("SIDE_SHOTS")?.let { dir ->
                    val bitmap = android.graphics.Bitmap.createBitmap(432, 432, android.graphics.Bitmap.Config.ARGB_8888)
                    root.draw(android.graphics.Canvas(bitmap))
                    java.io.File(dir, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                }
                for (text in listOf(face.value, face.subtitle)) {
                    val half = text.paint.measureText(text.text.toString()) / 2
                    // The glyphs, not their taller box, must stay inside the circle: check the edge farther from the centre.
                    val ink = android.graphics.Rect().also { text.paint.getTextBounds(text.text.toString(), 0, text.text.length, it) }
                    val line = text.top + text.baseline
                    val dy = maxOf(kotlin.math.abs(line + ink.top - 216f), kotlin.math.abs(line + ink.bottom - 216f)).coerceAtMost(216f)
                    assertTrue("$name '${text.text}' is $half wide", half <= kotlin.math.sqrt(216f * 216f - dy * dy))
                }
            }
            state(true, "WORKING", "standing_leg_curl")
            state(false, "AWAITING_OTHER_SIDE", "standing_leg_curl")
            assertEquals("반대쪽 다리", face.value.text.toString()); assertEquals("nothing to choose", View.GONE, face.restPause.visibility)
            render("leg-awaiting")
            state(false, "OTHER_SIDE_WORKING", "standing_leg_curl")
            assertEquals("반대쪽 다리 건너뛰기", face.restSkip.caption)
            render("leg-working")
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun automaticOtherSideWaitsWithoutQuestionOrTimeoutAndOffersExplicitSkip() {
        WatchWorkoutOutbox(app).receivePhoneHello(listOf("1", "phone", "0", "WORKOUT_CONTROL_V1"))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            state(true, "WORKING")
            state(false, "READY")
            state(false, "OTHER_SIDE_WORKING")
            val face = field(controller.get(), "face") as WatchWorkoutFace
            assertEquals(View.GONE, (field(controller.get(), "setDoneLayer") as View).visibility)
            assertEquals(View.VISIBLE, face.restSkip.visibility)
            assertEquals("반대손 건너뛰기", face.restSkip.caption)
            assertEquals(View.GONE, face.restPause.visibility)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(180_000))
            fun requests() = generateSequence { shadowOf(app).nextStartedService }.filter {
                it.getStringExtra(WearWorkoutService.EXTRA_COMMAND) == "WORKOUT_CONTROL_SUBMIT"
            }.map { WatchWorkoutControl.decode(it.getStringExtra("payload")!!) }.toList()
            assertTrue("Unobserved opposite arm cannot be completed by inactivity", requests().isEmpty())
            face.restSkip.onClick?.invoke()
            assertEquals(listOf(WatchWorkoutAction.FINISH_WATCH_SIDE_ONLY), requests().map { it.action })
        } finally { controller.pause().stop().destroy() }
    }
}
