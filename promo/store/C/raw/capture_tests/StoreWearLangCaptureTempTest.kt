package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioSettings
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

/** 스토어 시안 C의 여섯 언어 워치 화면 세 장. 숫자는 한국어 캡처와 같고 운동 이름은 앱이 번역한다. */
abstract class StoreWearLangCapture(private val lang: String, private val px: Int = 450, private val tag: String = "") {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun outDir() = File("../promo/store/C/raw/wear").apply { mkdirs() }

    private fun idle(ms: Long = 0) {
        if (ms > 0) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        else shadowOf(Looper.getMainLooper()).idle()
    }

    private fun saveSquare(root: View, name: String) {
        root.measure(
            View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, px, px)
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply {
            drawColor(android.graphics.Color.BLACK)
            root.draw(this)
        }
        File(outDir(), "wear_${lang}_${name}${tag}.png").outputStream().use {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun sendState(
        setId: String = "set-1",
        exerciseId: String = "dumbbell_curl",
        exerciseName: String = "덤벨 바이셉 컬",
        running: Boolean = false,
        resting: Boolean = false,
        paused: Boolean = false,
        setIndex: Int = 1,
        reps: Int = 8,
        target: Int = 12,
        weight: Double = 14.0,
        heartRate: Int = 124,
        phase: String = "WORKING",
        extras: Intent.() -> Unit = {},
    ) {
        app.sendBroadcast(
            Intent(WearWorkoutService.ACTION_STATE).setPackage(app.packageName)
                .putExtra("session", "store-wear")
                .putExtra("setId", setId)
                .putExtra("attemptId", "a-$setId")
                .putExtra("exerciseId", exerciseId)
                .putExtra("exerciseName", exerciseName)
                .putExtra("paired", true)
                .putExtra("running", running)
                .putExtra("resting", resting)
                .putExtra("paused", paused)
                .putExtra("setIndex", setIndex)
                .putExtra("reps", reps)
                .putExtra("targetReps", target)
                .putExtra("weightKg", weight)
                .putExtra("heartRate", heartRate)
                .putExtra("restSeconds", 90)
                .putExtra("restEndAtMs", if (resting) System.currentTimeMillis() + 70_000L else 0L)
                .putExtra("phase", phase)
                .apply(extras),
        )
        idle()
    }

    @Test
    fun captureWearScreens() {
        // 워치 시계를 한국어 캡처와 같은 14:22로 맞춘다
        java.time.LocalTime.now().second.let { if (it > 40) Thread.sleep((61 - it) * 1000L) }
        val utc = java.time.LocalTime.now(java.time.ZoneOffset.UTC)
        val ahead = Math.floorMod(14 * 60 + 22 - utc.hour * 60 - utc.minute, 1440).let { if (it > 14 * 60) it - 1440 else it }
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("GMT%s%02d:%02d".format(if (ahead < 0) "-" else "+", Math.abs(ahead) / 60, Math.abs(ahead) % 60)))
        WatchWorkoutOutbox(app).receivePhoneHello(listOf("1", "phone", "0", "WORKOUT_CONTROL_V1"))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val root = controller.get().findViewById<ViewGroup>(android.R.id.content).getChildAt(0)

        // 1) Active rep counting (matches phone 06_watch_phone: hammer_curl 8/12, 14kg, HR 124)
        sendState(
            setId = "set-ham-3", exerciseId = "hammer_curl", exerciseName = "",
            running = true, resting = false, setIndex = 2, reps = 7, target = 10, weight = 14.0,
            heartRate = 118, phase = "WORKING",
        )
        idle(500)
        saveSquare(root, "01_counting")

        // 2) Rest timer (flat_bench next set 60kg x 10, 70s remaining)
        sendState(
            setId = "set-press-3", exerciseId = "arnold_press", exerciseName = "",
            running = false, resting = true, setIndex = 2, reps = 0, target = 10, weight = 20.0,
            heartRate = 114, phase = "RESTING",
        )
        idle(1_200)
        // Tap top once to dismiss set-done flash and wake rest controls cleanly
        val at = android.os.SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val event = android.view.MotionEvent.obtain(at, at, action, px / 2f, px * 0.08f, 0)
            controller.get().dispatchTouchEvent(event)
            event.recycle()
        }
        idle(300)
        saveSquare(root, "02_rest")

        // 3) Treadmill: 12:34, 6.5 km/h, 3%
        val settings = CardioSettings(CardioMachine.TREADMILL, speedTenths = 65, gradeHalves = 6)
        val attempt = java.util.UUID.randomUUID().toString()
        sendState(setId = "set-run-1", exerciseId = settings.machine.exerciseId, exerciseName = "", running = true, setIndex = 0, reps = 0, heartRate = 118) {
            putExtra("attemptId", attempt)
            putExtra("holdExercise", true)
            putExtra("holdElapsedMs", 754_000L)
            putExtra("cardioSettings", settings.encode())
            putExtra("cardioRecord", dev.kyungmin.watchcoach.core.CardioRecord(attempt, System.currentTimeMillis() - 754_000, 754_000, settings, 1420, 91, 118).encode())
        }
        idle(300)
        saveSquare(root, "03_cardio")

        controller.pause().stop().destroy()
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "de-rDE-w225dp-h225dp-round-1280dpi")
class StoreWearLangDeTempTest : StoreWearLangCapture("de", 1800, "_hi")

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "es-rES-w225dp-h225dp-round-1280dpi")
class StoreWearLangEsTempTest : StoreWearLangCapture("es", 1800, "_hi")

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-rJP-w225dp-h225dp-round-1280dpi")
class StoreWearLangJaTempTest : StoreWearLangCapture("ja", 1800, "_hi")

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "pt-rBR-w225dp-h225dp-round-1280dpi")
class StoreWearLangPtTempTest : StoreWearLangCapture("pt-BR", 1800, "_hi")

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "zh-rCN-w225dp-h225dp-round-1280dpi")
class StoreWearLangHansTempTest : StoreWearLangCapture("zh-Hans", 1800, "_hi")

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "zh-rTW-w225dp-h225dp-round-1280dpi")
class StoreWearLangHantTempTest : StoreWearLangCapture("zh-Hant", 1800, "_hi")
