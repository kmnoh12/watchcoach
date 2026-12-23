package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.io.File
import java.time.Duration
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Watch-size survey (not a regression test): main watch screens on small and large round faces at normal and large
 * system font, clipped to the circle, with cut-off texts listed. Runs only with SCREEN_SURVEY=<output folder>.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class WearScreenSurveyTest(private val variant: String, private val dp: Int, private val font: Float) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<Array<Any>> = listOf(192, 216, 227).flatMap { dp ->
            listOf(1.0f, 1.3f).map { font -> arrayOf<Any>("watch${dp}_f${(font * 10).toInt()}", dp, font) }
        }
    }

    private val app get() = RuntimeEnvironment.getApplication()
    private val px get() = dp * 2

    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()

    private fun idle(ms: Long = 0) {
        if (ms > 0) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) else shadowOf(Looper.getMainLooper()).idle()
    }

    private fun shot(root: View, screen: String) {
        root.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, px, px)
        val square = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        Canvas(square).apply { drawColor(android.graphics.Color.BLACK); root.draw(this) }
        val round = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        Canvas(round).apply {
            drawColor(0xFFFF00FF.toInt())
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val layer = saveLayer(0f, 0f, px.toFloat(), px.toFloat(), null)
            drawCircle(px / 2f, px / 2f, px / 2f, paint)
            paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
            drawBitmap(square, 0f, 0f, paint)
            restoreToCount(layer)
        }
        val dir = File(System.getenv("SCREEN_SURVEY"), variant).apply { mkdirs() }
        File(dir, "$screen.png").outputStream().use { round.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val cut = views(root).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.filter { view ->
            val layout = view.layout ?: return@filter false
            (0 until layout.lineCount).any { layout.getEllipsisCount(it) > 0 } ||
                layout.height > view.height - view.compoundPaddingTop - view.compoundPaddingBottom + 2
        }.map { "CUT\t$variant\t$screen\t${it.text.toString().replace('\n', ' ')}" }
        File(dir, "$screen.txt").writeText(cut.joinToString("\n"))
    }

    private fun state(setId: String = "set-1", running: Boolean = false, resting: Boolean = false, paused: Boolean = false,
        setIndex: Int = 0, reps: Int = 8, target: Int = 12, weight: Double = 20.0, name: String = "덤벨 컬",
        phase: String = "WORKING", session: String = "survey", heartRate: Int = 112, extras: Intent.() -> Unit = {}) {
        app.sendBroadcast(Intent(WearWorkoutService.ACTION_STATE).setPackage(app.packageName)
            .putExtra("session", session).putExtra("setId", setId).putExtra("attemptId", "a-$setId")
            .putExtra("exerciseId", if (name == "케이블 익스터널 로테이션") "external_rotation" else "dumbbell_curl").putExtra("exerciseName", name).putExtra("paired", true)
            .putExtra("running", running).putExtra("resting", resting).putExtra("paused", paused)
            .putExtra("setIndex", setIndex).putExtra("reps", reps).putExtra("targetReps", target).putExtra("weightKg", weight)
            .putExtra("heartRate", heartRate).putExtra("restSeconds", 90)
            .putExtra("restEndAtMs", if (resting) System.currentTimeMillis() + 70_000 else 0L)
            .putExtra("phase", phase).apply(extras))
        idle()
    }

    private fun launch(): Pair<org.robolectric.android.controller.ActivityController<MainActivity>, View> {
        assumeTrue(System.getenv("SCREEN_SURVEY") != null)
        assumeTrue(System.getenv("SCREEN_SURVEY_ONLY")?.let { Regex(it).containsMatchIn(variant) } ?: true)
        RuntimeEnvironment.setQualifiers("${System.getenv("SCREEN_SURVEY_LANG") ?: "ko-rKR"}-w${dp}dp-h${dp}dp-round-xhdpi")
        RuntimeEnvironment.setFontScale(font)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        return controller to controller.get().findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
    }

    @Test fun workoutPages() {
        assumeTrue(System.getenv("SCREEN_SURVEY") != null)
        WatchWorkoutOutbox(app).receivePhoneHello(listOf("1", "phone", "0", "WORKOUT_CONTROL_V1"))
        val (controller, root) = launch()
        shot(root, "01_idle")
        val pager = views(root).filterIsInstance<WatchPager>().single()
        state(running = true)
        idle(500); shot(root, "02_counting")
        pager.show(-1); shot(root, "03_edit")
        pager.show(1); shot(root, "04_aux"); pager.show(0)
        state(name = "케이블 익스터널 로테이션", running = true, reps = 105, target = 100, weight = 102.5, phase = "MANUAL_PENDING")
        idle(500); shot(root, "05_counting_extreme")
        state(running = true, reps = 0, phase = "BASELINE"); idle(1_500); shot(root, "06_preparing")
        state(running = true, paused = true); idle(500); shot(root, "07_paused")
        state(resting = true, setId = "set-2", setIndex = 1, phase = "RESTING"); idle(4_000); shot(root, "08_rest")
        state(resting = true, setId = "set-2", setIndex = 1, phase = "RESTING") {
            putExtra("restPaused", true); putExtra("pausedRestRemainingMs", 60_000L)
        }
        idle(1_000); shot(root, "08b_rest_paused")
        controller.pause().stop().destroy()
    }

    @Test fun setDone() {
        val (controller, root) = launch()
        state(running = true, reps = 5, weight = 62.5, name = "케이블 익스터널 로테이션")
        state(running = false, reps = 5, weight = 62.5, name = "케이블 익스터널 로테이션", phase = "READY") {
            putExtra("recordSetId", "set-1"); putExtra("recordKind", "HEAVIEST_WEIGHT")
            putExtra("recordWeightKg", 62.5); putExtra("recordPreviousWeightKg", 60.0)
        }
        idle(2_000); shot(root, "09_set_done_record")
        controller.pause().stop().destroy()
    }

    @Test fun calibration() {
        val (controller, root) = launch()
        fun step(phase: String, reps: Int) = state(session = "calibration-1", setId = "", running = true, reps = reps, target = 5, phase = phase) {
            putExtra("preparationHoldMs", 0L); putExtra("preparationHoldTargetMs", 3_000L); putExtra("phoneCameraRecording", true)
        }
        step("BASELINE", 0); idle(100); shot(root, "10_calibration_prepare")
        step("CONTROLLED_REPS", 3); idle(500); shot(root, "11_calibration_count")
        controller.pause().stop().destroy()
    }

    @Test fun result() {
        assumeTrue(System.getenv("SCREEN_SURVEY") != null)
        app.getSharedPreferences("watch-home", android.content.Context.MODE_PRIVATE).edit()
            .putString("completedSession", "sample").putLong("completedAt", 1L).putBoolean("showCompletion", true)
            .putString("completedSummary", WatchHomeStore.Summary(2_530_000L, 18, 8_420.0, 121, 2).encode()).commit()
        val (controller, root) = launch()
        shot(root, "12_result")
        controller.pause().stop().destroy()
    }
}
