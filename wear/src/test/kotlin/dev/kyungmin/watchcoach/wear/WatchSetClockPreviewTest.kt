package dev.kyungmin.watchcoach.wear
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

import java.io.File
import java.time.Duration

/** Renders the set-clock screens (manual exercises and one-arm opposite side) next to a rest clock for visual review. */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.LooperMode(org.robolectric.annotation.LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w216dp-h216dp-round-xhdpi")
class WatchSetClockPreviewTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun measure(root: View) {
        root.measure(View.MeasureSpec.makeMeasureSpec(432, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(432, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 432, 432)
    }
    private fun shot(root: View, name: String) {
        measure(root)
        // Force a full software capture, including unchanged labels cached by the native renderer.
        descendants(root).forEach { it.invalidate() }
        val bitmap = Bitmap.createBitmap(432, 432, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val face = descendants(root).filterIsInstance<WatchWorkoutFace>().first()
        if (name.startsWith("setclock-") && face.setTiming) {
            // The other side looks like the rest (set, weight and reps under the name); a timed set keeps them above the time.
            val line = if (name == "setclock-other-side") face.subtitle else face.goal
            if (name == "setclock-other-side") assertEquals(WatchBoard.REST, face.board)
            assertTrue("$name: the set's values sit above the time",
                line.top + line.baseline < face.value.top + face.value.baseline - face.value.textSize * .75f)
            assertEquals(View.VISIBLE, face.value.visibility)
            assertEquals("The values must be fully visible", 0, line.layout.getEllipsisCount(0))
            val values = if (name.startsWith("setclock-hold-")) "40kg × 0:30" else "40kg × 12회"
            assertTrue("$name: ${line.text}", line.text.toString().endsWith(values))
            assertEquals("완료", face.restPause.caption)
            assertEquals("A stopwatch takes no ten-second steps", if (name.startsWith("setclock-hold-")) View.GONE else View.VISIBLE, face.stepDown.visibility)
            assertEquals(View.GONE, face.hint.visibility.takeIf { face.hint.text.isNotEmpty() } ?: View.GONE)
            assertEquals(View.GONE, face.bpm.visibility)
            assertEquals(View.GONE, face.heartRate.visibility)
            for (button in listOf(face.stepDown, face.stepUp, face.restPause, face.restSkip).filter { it.visibility == View.VISIBLE }) {
                assertTrue("$name: at least 48dp high", button.height >= 96)
                val radius = face.width / 2f
                val drawn = button.drawn
                val corner = if (drawn == null) 20f else 28f
                val l = button.left + (drawn?.left ?: 0f); val r = if (drawn == null) button.right.toFloat() else button.left + drawn.right
                val t = button.top + (drawn?.top ?: 0f); val b = if (drawn == null) button.bottom.toFloat() else button.top + drawn.bottom
                for (x in listOf(l + corner, r - corner)) for (y in listOf(t + corner, b - corner)) {
                    assertTrue("Buttons must stay clear of the round ring", kotlin.math.hypot(x - radius, y - radius) + corner < radius - 10f)
                }
            }
        }
        val file = File("build/outputs/watch-preview/$name.png").apply { parentFile?.mkdirs() }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }
    private fun idle(ms: Long = 0) {
        if (ms > 0) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) else shadowOf(Looper.getMainLooper()).idle()
    }
    private fun state(exerciseId: String, name: String, phase: String, running: Boolean, resting: Boolean = false,
        restEndAtMs: Long = 0L, extras: Intent.() -> Unit = {}) {
        app.sendBroadcast(Intent(WearWorkoutService.ACTION_STATE).setPackage(app.packageName)
            .putExtra("session", "preview").putExtra("setId", "set-2").putExtra("attemptId", "a-2")
            .putExtra("exerciseId", exerciseId).putExtra("exerciseName", name).putExtra("paired", true)
            .putExtra("running", running).putExtra("resting", resting).putExtra("paused", false)
            .putExtra("setIndex", 1).putExtra("reps", 0).putExtra("targetReps", 12).putExtra("weightKg", 40.0)
            .putExtra("heartRate", 0).putExtra("restSeconds", 90).putExtra("restEndAtMs", restEndAtMs)
            .putExtra("phase", phase).apply(extras))
        idle()
    }
    private fun start(): Pair<org.robolectric.android.controller.ActivityController<MainActivity>, View> {
        WatchWorkoutOutbox(app).receivePhoneHello(listOf("1", "phone", "0", "WORKOUT_CONTROL_V1"))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val root = controller.get().findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        measure(root)
        return controller to root
    }

    private fun requests() = generateSequence { shadowOf(app).nextStartedService }.filter {
        it.getStringExtra(WearWorkoutService.EXTRA_COMMAND) == "WORKOUT_CONTROL_SUBMIT"
    }.map { dev.kyungmin.watchcoach.core.WatchWorkoutControl.decode(it.getStringExtra("payload")!!) }.toList()

    @Test fun controlsReuseCommandsAndDisconnectedButtonsAreDisabled() {
        val (controller, root) = start()
        try {
            val face = descendants(root).filterIsInstance<WatchWorkoutFace>().first()
            state("leg_press", "레그 프레스", "WORKING", running = true) {
                putExtra("manualRequired", true); putExtra("setClockRemaining", 45_000L)
            }
            measure(root)
            assertTrue(face.restPause.isEnabled)
            face.stepDown.performClick(); face.stepUp.performClick(); face.restPause.performClick()
            val commands = requests()
            assertEquals(org.robolectric.shadows.ShadowLog.getLogsForTag("WatchMainActivity").toString(), listOf(-10, 10), commands.take(2).map { it.deltaSeconds })
            assertEquals(dev.kyungmin.watchcoach.core.WatchWorkoutAction.COMPLETE_MANUAL_SET, commands.last().action)
            state("single_arm_cable_reverse_fly", "원암", "OTHER_SIDE_WORKING", running = false) {
                putExtra("setClockRemaining", 38_000L); putExtra("weightKg", Double.NaN)
            }
            assertTrue(face.subtitle.text.toString().endsWith("· 12회"))
            face.restPause.performClick(); face.restSkip.performClick()
            assertEquals(listOf(dev.kyungmin.watchcoach.core.WatchWorkoutAction.COMPLETE_OTHER_SIDE,
                dev.kyungmin.watchcoach.core.WatchWorkoutAction.FINISH_WATCH_SIDE_ONLY), requests().map { it.action })
            state("single_arm_cable_reverse_fly", "원암", "OTHER_SIDE_WORKING", running = false) {
                putExtra("setClockRemaining", 38_000L); putExtra("paused", true)
            }
            measure(root)
            assertTrue("Paused opposite-side buttons must remain separate", face.restPause.right < face.restSkip.left)
            assertFalse(face.restPause.isEnabled); assertFalse(face.restSkip.isEnabled)
            state("leg_press", "레그 프레스", "WORKING", running = true) {
                putExtra("manualRequired", true); putExtra("setClockRemaining", 45_000L); putExtra("paired", false)
            }
            assertFalse(face.restPause.isEnabled); assertFalse(face.stepDown.isEnabled)
            assertEquals(.4f, face.restPause.alpha)
            face.restPause.onClick(); face.stepUp.onClick()
            assertTrue(requests().isEmpty())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun disabledAnimationsSwitchImmediately() {
        android.provider.Settings.Global.putFloat(app.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        val (controller, root) = start()
        try {
            state("leg_press", "레그 프레스", "WORKING", running = true) {
                putExtra("manualRequired", true); putExtra("setClockRemaining", 45_000L)
            }
            state("leg_press", "레그 프레스", "RESTING", false, true, System.currentTimeMillis() + 60_000L)
            val face = descendants(root).filterIsInstance<WatchWorkoutFace>().first()
            assertEquals(1f, face.setRestProgress)
            assertEquals(1f, face.value.scaleX)
            assertEquals(0f, face.value.translationY)
            assertTrue(face.subtitle.text.toString().endsWith("40kg × 12회"))
            assertEquals("휴식", face.goal.text.toString())
            assertNull(face.restPause.caption)
            assertEquals(0f, face.restPause.translationY)
            assertEquals(0f, face.restSkip.translationY)
            assertEquals("+10", face.stepUp.caption)
        } finally {
            controller.pause().stop().destroy()
            android.provider.Settings.Global.putFloat(app.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    @Test fun renderSetClockScreens() {
        val (controller, root) = start()
        state("leg_press", "레그 프레스", "WORKING", running = true) {
            putExtra("manualRequired", true); putExtra("setClockRemaining", 45_000L); putExtra("setClockTotal", 70_000L)
        }
        idle(300); shot(root, "setclock-manual-45s")
        state("leg_press", "레그 프레스", "WORKING", running = true) {
            putExtra("manualRequired", true); putExtra("setClockRemaining", 8_000L); putExtra("setClockTotal", 70_000L)
        }
        idle(300); shot(root, "setclock-manual-8s")
        state("leg_press", "레그 프레스", "WORKING", running = true) {
            putExtra("manualRequired", true); putExtra("setIndex", 0)
            putExtra("setClockRemaining", 45_000L); putExtra("setClockTotal", 70_000L)
        }
        idle(300); shot(root, "setclock-first-set-history-45s")
        state("leg_press", "레그 프레스", "WORKING", running = true) {
            putExtra("manualRequired", true); putExtra("setIndex", 0)
            putExtra("setClockRemaining", 41_000L); putExtra("setClockTotal", 41_000L)
        }
        idle(300); shot(root, "setclock-first-set-default-41s")
        state("single_arm_cable_reverse_fly", "원암 케이블 리버스 플라이", "OTHER_SIDE_WORKING", running = false) {
            putExtra("setClockRemaining", 38_000L); putExtra("setClockTotal", 55_000L)
        }
        idle(300); shot(root, "setclock-other-side")
        assertTrue(descendants(root).filterIsInstance<WatchWorkoutFace>().first().setTiming)
        android.provider.Settings.Global.putFloat(app.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        android.animation.ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 1f)
        // Only a set on the watch side fades into the rest; the other side already has the rest's layout.
        state("leg_press", "레그 프레스", "WORKING", running = true) {
            putExtra("manualRequired", true); putExtra("setClockRemaining", 45_000L); putExtra("setClockTotal", 70_000L)
        }
        idle(300)
        state("leg_press", "레그 프레스", "RESTING", running = false, resting = true, restEndAtMs = System.currentTimeMillis() + 62_000L)
        val face = descendants(root).filterIsInstance<WatchWorkoutFace>().first()
        val morph = WatchWorkoutFace::class.java.getDeclaredField("setRestAnimator").apply { isAccessible = true }.get(face)
        assertNotNull(org.robolectric.shadows.ShadowLog.getLogsForTag("WatchMainActivity").joinToString { "${it.msg}: ${it.throwable?.stackTraceToString()}" }, morph)
        morph as android.animation.ValueAnimator
        // Seek the real animator so exported intermediate frames have repeatable timestamps.
        morph.currentPlayTime = 100
        assertTrue("Must capture a genuine intermediate frame: ${face.setRestProgress}", face.setRestProgress > 0f && face.setRestProgress < 1f)
        shot(root, "set-to-rest-100ms")
        morph.currentPlayTime = 200; shot(root, "set-to-rest-200ms")
        morph.currentPlayTime = 400; shot(root, "rest-for-comparison")
        controller.pause().stop().destroy()
    }
    @Test fun renderHoldStopwatchAndCompletion() {
        val (controller, root) = start()
        try {
            for (seconds in listOf(0, 18, 45)) {
                state("plate_pinch", "플레이트 핀치", "WORKING", running = true) {
                    putExtra("holdExercise", true); putExtra("holdTargetSeconds", 30)
                    putExtra("holdElapsedMs", seconds * 1000L); putExtra("manualRequired", true)
                }
                shot(root, "setclock-hold-${seconds}s")
                val face = descendants(root).filterIsInstance<WatchWorkoutFace>().first()
                assertEquals("0:%02d".format(seconds), face.value.text.toString())
                assertEquals(View.GONE, face.stepUp.visibility)
                assertTrue(requests().isEmpty())
            }
            val face = descendants(root).filterIsInstance<WatchWorkoutFace>().first()
            face.restPause.performClick()
            assertEquals(dev.kyungmin.watchcoach.core.WatchWorkoutAction.COMPLETE_MANUAL_SET, requests().single().action)
            state("plate_pinch", "플레이트 핀치", "RESTING", false, true, System.currentTimeMillis() + 60_000L)
            idle(500); shot(root, "setclock-hold-rest")
            assertFalse(face.setTiming)
        } finally { controller.pause().stop().destroy() }
    }

}
