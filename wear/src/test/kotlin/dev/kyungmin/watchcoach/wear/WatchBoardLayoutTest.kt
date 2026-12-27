package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.time.Duration
import kotlin.math.hypot
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The rest, other-side, timed and manual screens on small and large round faces, Korean and German. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class WatchBoardLayoutTest(private val language: String, private val dp: Int, private val font: Float) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}-{2}")
        fun variants(): List<Array<Any>> = listOf("ko-rKR", "de-rDE").flatMap { language ->
            listOf(192, 216, 227).map { arrayOf<Any>(language, it, if (language == "de-rDE") 1.3f else 1f) }
        }
    }

    private val app get() = RuntimeEnvironment.getApplication()
    private val px get() = dp * 2
    private lateinit var root: View
    private lateinit var face: WatchWorkoutFace

    private fun idle(ms: Long = 1_000) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun layout() {
        root.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, px, px)
    }
    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()

    private fun state(id: String, phase: String, running: Boolean = false, resting: Boolean = false, paired: Boolean = true,
        extras: Intent.() -> Unit = {}) {
        app.sendBroadcast(Intent(WearWorkoutService.ACTION_STATE).setPackage(app.packageName)
            .putExtra("session", "s").putExtra("setId", "set").putExtra("attemptId", "a").putExtra("paired", paired)
            .putExtra("exerciseId", id).putExtra("exerciseName", id).putExtra("running", running).putExtra("resting", resting)
            .putExtra("paused", false).putExtra("setIndex", 2).putExtra("reps", 10).putExtra("targetReps", 10).putExtra("weightKg", 102.5)
            .putExtra("restSeconds", 90).putExtra("restEndAtMs", if (resting) System.currentTimeMillis() + 70_000 else 0L)
            .putExtra("phase", phase).apply(extras))
        idle(); layout()
    }

    private fun buttons() = listOf(face.stepDown, face.stepUp, face.restPause, face.restSkip).filter { it.visibility == View.VISIBLE }

    private fun check(screen: String) {
        val tag = "$language $dp $screen"
        val radius = px / 2f
        val ring = radius * (205.5f / 216f)
        for (button in buttons()) {
            // The ring check is about what is drawn; the touch area may reach further out on a small screen.
            val unit = px / 432f
            val drawn = button.drawn
            val l = button.left + (drawn?.left ?: 0f) * unit; val r = if (drawn == null) button.right.toFloat() else button.left + drawn.right * unit
            val t = button.top + (drawn?.top ?: 0f) * unit; val b = if (drawn == null) button.bottom.toFloat() else button.top + drawn.bottom * unit
            val corner = (if (drawn == null) 20f else 28f) * unit
            assertTrue("$tag: a button is ${button.height}px high, under 48dp", button.height >= 96 - 1)
            assertTrue("$tag: a button is ${button.width}px wide, under 48dp", button.width >= 96 - 3)
            for (x in listOf(l + corner, r - corner)) for (y in listOf(t + corner, b - corner))
                assertTrue("$tag: a button touches the ring", hypot(x - radius, y - radius) + corner <= ring)
        }
        val all = buttons()
        for (a in all) for (b in all) if (a !== b) assertFalse("$tag: buttons overlap",
            a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom)
        val lines = listOf(face.clock, face.title, face.value, face.subtitle, face.goal, face.hint, face.target, face.heartRate)
            .filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }
        fun ink(view: TextView) = android.graphics.Rect().also {
            view.paint.getTextBounds(view.text.toString(), 0, view.text.length, it)
            val half = view.layout.getLineWidth(0) / 2f
            it.set((view.left + view.width / 2f - half).toInt(), view.top + view.baseline + it.top,
                (view.left + view.width / 2f + half).toInt(), view.top + view.baseline + it.bottom)
        }
        for (line in lines) {
            val box = ink(line)
            // The arbitrary German exercise name may end in an ellipsis; nothing else may.
            if (line !== face.title && line !== face.subtitle) assertEquals("$tag: \"${line.text}\" is cut", 0, line.layout.getEllipsisCount(0))
            for (button in all) assertFalse("$tag: \"${line.text}\" runs into a button",
                box.left < button.right && button.left < box.right && box.top < button.bottom - 2 && button.top + 2 < box.bottom)
        }
        for (a in lines) for (b in lines) if (a !== b && a !== face.target && a !== face.heartRate && b !== face.target && b !== face.heartRate) {
            val x = ink(a); val y = ink(b)
            assertFalse("$tag: \"${a.text}\" overlaps \"${b.text}\"", x.left < y.right && y.left < x.right && x.top < y.bottom - 1 && y.top + 1 < x.bottom)
        }
    }

    private fun places() = buttons().map { listOf(it.left, it.top, it.right, it.bottom) }

    @Test fun everyBoardFitsAndTheOtherSideSharesTheRestLayout() {
        RuntimeEnvironment.setQualifiers("$language-w${dp}dp-h${dp}dp-round-xhdpi")
        RuntimeEnvironment.setFontScale(font)
        WatchWorkoutOutbox(app).receivePhoneHello(listOf("1", "phone", "0", "WORKOUT_CONTROL_V1"))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            root = controller.get().findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
            face = views(root).filterIsInstance<WatchWorkoutFace>().single()
            val long = "single_arm_chest_supported_dumbbell_row"

            state("leg_press", "RESTING", resting = true)
            assertEquals(WatchBoard.REST, face.board); check("rest")
            assertEquals(4, buttons().size)
            val rest = places()
            val time = listOf(face.value.left, face.value.baseline + face.value.top)
            state(long, "RESTING", resting = true); check("rest long name")
            state(long, "RESTING", resting = true, paired = false); check("rest disconnected")
            // Switching exercises while disconnected puts 3 lines above the buttons; clock and time must stay clear.
            state("leg_press", "WORKING", running = true)
            state(long, "RESTING", resting = true, paired = false); check("rest changed exercise disconnected")

            // Large decimal weights (e.g. 102.5 kg) must shrink to fit the editor value box without ellipsis.
            val editor = EditPageView(app).apply {
                applyMode(EditPageView.Mode.REST)
                bindRest("휴식 0:45", "02:05", "방금 1세트", "다음 2세트", 1, "105", "102.5", "kg")
                measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY))
                layout(0, 0, px, px)
            }
            assertEquals("$language $dp edit weight cut", 0, editor.weightValue.layout.getEllipsisCount(0))
            assertEquals("$language $dp edit reps cut", 0, editor.repsValue.layout.getEllipsisCount(0))

            for (id in listOf("concentration_curl", "standing_leg_curl")) {
                for (paired in listOf(true, false)) {
                    state(id, "AWAITING_OTHER_SIDE", paired = paired); assertEquals(WatchBoard.REST, face.board); check("$id awaiting $paired")
                    assertEquals("an old waiting snapshot asks nothing", listOf(face.restSkip), buttons())
                    state(id, "OTHER_SIDE_WORKING", paired = paired); check("$id working $paired")
                    assertEquals("skip alone is centred", listOf(face.restSkip), buttons())
                    assertEquals(px / 2f, face.restSkip.left + face.restSkip.drawn!!.centerX() * px / 432f, 2f)
                    state(id, "OTHER_SIDE_WORKING", paired = paired) { putExtra("setClockRemaining", 42_000L); putExtra("setClockTotal", 60_000L) }
                    check("$id countdown $paired")
                    assertEquals(rest, places())
                    assertEquals("the time stays where the rest has it", time, listOf(face.value.left, face.value.baseline + face.value.top))
                    assertEquals("the other arm is not a rest: aqua", WatchWorkoutFace.SAGE, face.value.currentTextColor)
                    state(id, "OTHER_SIDE_WORKING", paired = paired) { putExtra("holdExercise", true); putExtra("holdElapsedMs", 12_000L) }
                    check("$id hold $paired")
                    assertEquals("no ten-second steps on a stopwatch", rest.takeLast(2), places())
                }
            }

            state("leg_press", "WORKING", running = true) { putExtra("manualRequired", true) }
            assertEquals(WatchBoard.MANUAL, face.board); check("manual")
            state(long, "WORKING", running = true, paired = false) { putExtra("manualRequired", true) }; check("manual long disconnected")
            assertEquals("a hand-typed set starts from the target", "10", face.value.text.toString())
            state("leg_press", "WORKING", running = true) { putExtra("manualRequired", true); putExtra("setClockRemaining", 42_000L); putExtra("setClockTotal", 60_000L) }
            assertEquals(WatchBoard.TIMED, face.board); check("timed")
            state("plank", "WORKING", running = true) { putExtra("holdExercise", true); putExtra("holdElapsedMs", 12_000L) }; check("timed hold")

            state("dumbbell_curl", "PAUSED") { putExtra("paused", true); putExtra("reps", 0) }
            assertEquals("paused before the first rep is still getting ready",
                controller.get().getString(R.string.watch_ready), face.value.text.toString())
            state("dumbbell_curl", "PAUSED") { putExtra("paused", true); putExtra("reps", 4) }
            assertEquals("4", face.value.text.toString())

            state("dumbbell_curl", "WORKING", running = true)
            assertEquals("counting keeps its own screen", WatchBoard.NONE, face.board)
            assertTrue(buttons().isEmpty())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun plusAndMinusOnAManualSetChangeTheRecordedCount() {
        RuntimeEnvironment.setQualifiers("$language-w${dp}dp-h${dp}dp-round-xhdpi")
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            root = controller.get().findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
            face = views(root).filterIsInstance<WatchWorkoutFace>().single()
            state("leg_press", "WORKING", running = true) { putExtra("manualRequired", true) }
            face.stepUp.performClick(); face.stepUp.performClick(); face.stepDown.performClick()
            idle()
            assertEquals("11", face.value.text.toString())
            while (shadowOf(app).nextStartedService != null) Unit
            face.restPause.performClick()
            val submit = generateSequence { shadowOf(app).nextStartedService }.single { it.getStringExtra("command") == "MANUAL_SUBMIT" }
            val command = dev.kyungmin.watchcoach.core.ManualSetCommand.fromEnvelope(
                dev.kyungmin.watchcoach.core.WireCodec.decode(submit.getStringExtra("payload")!!))
            assertEquals(11, command.performedReps)
        } finally { controller.pause().stop().destroy() }
    }
}
