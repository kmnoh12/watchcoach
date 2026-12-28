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
        fun variants(): List<Array<Any>> = listOf(192, 216, 227, 240).flatMap { dp ->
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

    @Test fun cardio() {
        assumeTrue(System.getenv("SCREEN_SURVEY") != null)
        assumeTrue(System.getenv("SCREEN_SURVEY_ONLY")?.let { Regex(it).containsMatchIn(variant) } ?: true)
        RuntimeEnvironment.setQualifiers("ko-rKR-w${dp}dp-h${dp}dp-round-xhdpi")
        RuntimeEnvironment.setFontScale(font)
        val (controller, root) = launch()
        shot(root, "watch_home")
        WatchWorkoutOutbox(app).receivePhoneHello(listOf("1", "phone", "0", "WORKOUT_CONTROL_V1"))
        val pager = views(root).filterIsInstance<WatchPager>().single()
        val names = dev.kyungmin.watchcoach.core.CardioMachine.entries.zip(listOf("러닝머신", "인클라인 러닝머신", "천국의 계단", "실내 자전거", "계단 오르내리기")).toMap()
        for (machine in dev.kyungmin.watchcoach.core.CardioMachine.entries) {
            val settings = dev.kyungmin.watchcoach.core.CardioSettings(machine, speedTenths = 45,
                gradeHalves = 30, watts = if (machine.name == "BIKE") 120 else 0)
            val stairwell = machine.name == "STAIRWELL"
            val session = CardioSession(settings, 70.0, 100, 0, java.util.UUID.randomUUID().toString(),
                steps = if (machine.name == "BIKE") null else 1240, climbedM = 30.0.takeIf { stairwell },
                descendedM = 12.0.takeIf { stairwell })
            state(running = true, name = names.getValue(machine), reps = 0, target = 0) {
                putExtra("exerciseId", machine.exerciseId)
                putExtra("holdExercise", true)
                putExtra("holdElapsedMs", 754000L)
                putExtra("cardioSettings", settings.encode())
                putExtra("cardioRecord", session.record(754000).encode())
            }
            idle(500)
            shot(root, "cardio_active_" + machine.name)
            if (stairwell) {
                val subtitle = views(root).filterIsInstance<WatchWorkoutFace>().single().subtitle.text.toString()
                org.junit.Assert.assertFalse(subtitle.endsWith("·"))
            }
            pager.show(-1)
            shot(root, "cardio_edit_" + machine.name)
            pager.show(0)
        }
        for ((name, paused, connected) in listOf(Triple("paused", true, true), Triple("disconnected", false, false))) {
            val settings = dev.kyungmin.watchcoach.core.CardioSettings(dev.kyungmin.watchcoach.core.CardioMachine.INCLINE)
            state(running = !paused, paused = paused, name = "인클라인 러닝머신", reps = 0, target = 0, phase = if (paused) "PAUSED" else "WORKING") {
                putExtra("exerciseId", settings.machine.exerciseId); putExtra("paired", connected)
                putExtra("holdExercise", true); putExtra("holdElapsedMs", 6_254_000L)
                putExtra("cardioSettings", settings.encode())
                putExtra("cardioRecord", CardioSession(settings, 70.0, 100, 0, java.util.UUID.randomUUID().toString(), steps = 11_240).record(6_254_000).encode())
            }
            idle(500)
            shot(root, "cardio_" + name)
        }
        controller.pause().stop().destroy()
    }

    @Test fun linkedSets() {
        WatchWorkoutOutbox(app).receivePhoneHello(listOf("1", "phone", "0", "WORKOUT_CONTROL_V1"))
        val (controller, root) = launch()
        state(running = true, name = "케이블 익스터널 로테이션")
        idle(500)
        shot(root, "first")
        state(resting = true, setId = "set-2", phase = "RESTING", name = "덤벨 컬") {
            putExtra("restSeconds", 15)
            putExtra("restEndAtMs", System.currentTimeMillis() + 15_000)
        }
        idle(2_000)
        shot(root, "move")
        state(running = true, setId = "set-2", name = "덤벨 컬", reps = 0)
        idle(500)
        shot(root, "second")
        controller.pause().stop().destroy()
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

    /** Every state of the rest, other-side, timed and manual boards, plus the counting screen they must not touch. */
    @Test fun boards() {
        assumeTrue(System.getenv("SCREEN_SURVEY") != null)
        WatchWorkoutOutbox(app).receivePhoneHello(listOf("1", "phone", "0", "WORKOUT_CONTROL_V1"))
        val (controller, root) = launch()
        val stored = mapOf("leg_press" to "머신 레그 프레스", "single_arm_chest_supported_dumbbell_row" to "원암 체스트 서포티드 덤벨 로우",
            "concentration_curl" to "컨센트레이션 컬", "dumbbell_curl" to "덤벨 바이셉 컬", "standing_leg_curl" to "스탠딩 레그컬",
            "pull_up" to "풀업", "plank" to "플랭크")
        fun tap() {
            val at = android.os.SystemClock.uptimeMillis()
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val event = android.view.MotionEvent.obtain(at, at, action, px / 2f, px * .08f, 0)
                controller.get().dispatchTouchEvent(event); event.recycle()
            }
            idle()
        }
        /** As left alone: the wake from the last tap is over (its clock is the wall clock, which tests cannot idle away). */
        fun dimmed(name: String) {
            MainActivity::class.java.getDeclaredField("restWakeUntilMs").apply { isAccessible = true }.setLong(controller.get(), 0L)
            MainActivity::class.java.getDeclaredMethod("updateUi").apply { isAccessible = true }.invoke(controller.get())
            idle(300); shot(root, name)
        }
        fun send(name: String, id: String, phase: String, running: Boolean = false, resting: Boolean = false, paused: Boolean = false,
            paired: Boolean = true, weight: Double = 55.0, target: Int = 10, reps: Int = 7, set: Int = 2, heart: Int = 112,
            wait: Long = 1_200, extras: Intent.() -> Unit = {}) {
            state(running = running, resting = resting, paused = paused, setIndex = set, reps = reps, target = target, weight = weight,
                phase = phase, heartRate = heart, setId = "s-$name") {
                putExtra("exerciseId", id).putExtra("exerciseName", stored[id] ?: id).putExtra("paired", paired)
                extras()
            }
            // A tap above the clock closes the "set done" moment and lights the screen; a long wait dims it again.
            idle(wait); tap(); idle(300); shot(root, name)
        }
        fun worked(id: String) = state(running = true, extras = { putExtra("exerciseId", id) })
        fun rest(name: String, id: String = "leg_press", from: String = id, weight: Double = 55.0, paired: Boolean = true,
            wait: Long = 1_200, paused: Boolean = false, extras: Intent.() -> Unit = {}) {
            worked(from)
            send(name, id, "RESTING", resting = !paused, paused = paused, paired = paired, weight = weight, wait = wait) {
                if (paused) { putExtra("restPaused", true); putExtra("pausedRestRemainingMs", 60_000L) }
                extras()
            }
        }
        val long = "single_arm_chest_supported_dumbbell_row"
        rest("rest_1_fresh")
        dimmed("rest_2_dimmed")
        rest("rest_3_paused", paused = true)
        rest("rest_4_disconnected", paired = false)
        rest("rest_5_next_long_name", id = long, from = "leg_press", weight = 102.5)
        rest("rest_6_one_arm", id = long, weight = 22.5)
        rest("rest_7_bodyweight", id = "pull_up", weight = 0.0)
        rest("rest_8_hold", id = "plank", weight = 0.0) { putExtra("holdExercise", true); putExtra("holdTargetSeconds", 45) }
        rest("rest_9_long_name_disconnected", id = long, from = "leg_press", paired = false)

        val curl = "concentration_curl"; val leg = "standing_leg_curl"
        fun side(name: String, id: String = curl, phase: String = "OTHER_SIDE_WORKING", paired: Boolean = true, paused: Boolean = false,
            hold: Boolean = false, left: Long = -1L) =
            send(name, id, if (paused) "PAUSED" else phase, paired = paired, paused = paused, weight = 12.5) {
                putExtra("unilateralStage", phase); putExtra("manualRequired", phase == "OTHER_SIDE_WORKING")
                putExtra("holdExercise", hold); putExtra("holdElapsedMs", if (hold) 12_000L else -1L); putExtra("holdTargetSeconds", 45)
                putExtra("setClockRemaining", left); putExtra("setClockTotal", 60_000L)
            }
        side("side_2_no_timer")
        side("side_3_countdown", left = 42_000L)
        dimmed("side_3_dimmed")
        side("side_4_hold", hold = true)
        side("side_6_leg_no_timer", id = leg)
        side("side_7_leg_countdown_disconnected", id = leg, left = 42_000L, paired = false)
        side("side_8_no_timer_disconnected", paired = false)
        side("side_9_paused", left = 42_000L, paused = true)

        fun manual(name: String, id: String = "leg_press", paired: Boolean = true, paused: Boolean = false, reps: Int = 10,
            weight: Double = 120.0, lost: Boolean = false, extras: Intent.() -> Unit = {}) =
            send(name, id, if (paused) "PAUSED" else "WORKING", running = !paused, paused = paused, paired = paired, reps = reps, weight = weight) {
                putExtra("manualRequired", !lost); putExtra("sensorLost", lost); extras()
            }
        manual("manual_1")
        manual("manual_2_no_count", reps = 0)
        val manualFace = views(root).filterIsInstance<WatchWorkoutFace>().single()
        repeat(8) { manualFace.stepUp.performClick() }; idle(300); shot(root, "manual_7_counted")
        manual("manual_3_long_one_arm", id = long, weight = 102.5)
        manual("manual_4_disconnected", paired = false)
        manual("manual_5_paused", paused = true)
        manual("manual_6_sensor_lost", id = "dumbbell_curl", lost = true, reps = 0)
        manual("timed_1_countdown", weight = 40.0) { putExtra("setClockRemaining", 42_000L); putExtra("setClockTotal", 60_000L) }
        manual("timed_2_hold", id = "plank", weight = 0.0) { putExtra("holdExercise", true); putExtra("holdElapsedMs", 12_000L); putExtra("holdTargetSeconds", 45) }

        send("counting_1", "dumbbell_curl", "WORKING", running = true, weight = 12.0)
        send("counting_2_disconnected", "dumbbell_curl", "WORKING", running = true, weight = 12.0, paired = false)
        controller.pause().stop().destroy()
    }
}
