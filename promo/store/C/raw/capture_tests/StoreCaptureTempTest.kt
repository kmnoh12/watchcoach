package dev.kyungmin.watchcoach.phone.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.view.View
import android.widget.ImageView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioSettings
import dev.kyungmin.watchcoach.core.ExerciseLog
import dev.kyungmin.watchcoach.core.LiveCardioPace
import dev.kyungmin.watchcoach.core.LoggedSet
import dev.kyungmin.watchcoach.core.WorkoutLog
import dev.kyungmin.watchcoach.phone.DisplayLabels
import dev.kyungmin.watchcoach.phone.LiveCardioPaceState
import dev.kyungmin.watchcoach.phone.LocaleFormat
import dev.kyungmin.watchcoach.phone.R
import dev.kyungmin.watchcoach.phone.WorkoutData
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

abstract class StoreCaptureBase(private val lang: String) {
    @get:Rule
    val compose = createComposeRule()

    private fun raw3d(name: String): File {
        val dir = listOf(File("../work/op-store2/raw/3d"), File("work/op-store2/raw/3d")).first { it.isDirectory }
        return File(dir, "$name.png").also { require(it.isFile) { "Missing 3D render: ${it.absolutePath}" } }
    }

    private fun image3dView(context: Context, name: String, scaleType: ImageView.ScaleType = ImageView.ScaleType.CENTER_CROP): View {
        val bmp = runCatching { BitmapFactory.decodeFile(raw3d(name).absolutePath) }.getOrNull()
        return ImageView(context).apply {
            if (bmp != null) setImageBitmap(bmp)
            addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ -> File("build/outputs/store_slots.txt").appendText("$lang $name ${r - l}x${b - t}\n") }
            this.scaleType = scaleType
            setBackgroundColor(if (name == "stats_body") 0xFF000000.toInt() else 0xFF34322E.toInt())
        }
    }

    private fun frame(tab: Int?, content: @Composable () -> Unit) {
        KTheme.palette = KPalette.Dark
        compose.setContent {
            Box(Modifier.fillMaxSize().background(KColors.Bg)) {
                Box(Modifier.fillMaxSize().padding(top = if (tab == 2) (if (lang == "ko") 38.dp else 65.dp) else 32.dp, bottom = 14.dp)) {
                    Box(Modifier.fillMaxSize().padding(bottom = if (tab != null && tab != 2) 84.dp else 0.dp)) { content() }
                    if (tab != null) Box(Modifier.align(Alignment.BottomCenter)) { FloatingTabBar(tab, true) {} }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun snap(screen: String) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/store_${lang}_${screen}.png")
    }

    private fun noActions(): WorkoutActions = java.lang.reflect.Proxy.newProxyInstance(
        WorkoutActions::class.java.classLoader, arrayOf(WorkoutActions::class.java),
    ) { proxy, method, args ->
        when (method.name) {
            "equals" -> proxy === args?.get(0)
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "NoActions"
            "onEditFinished" -> true
            else -> null
        }
    } as WorkoutActions

    @Test
    fun capture03SetsRest() {
        val context = RuntimeEnvironment.getApplication()
        val now = System.currentTimeMillis()
        val def = WorkoutData.catalog.first { it.id == "arnold_press" }
        fun set(uid: Int, label: String, kg: String, reps: Int, done: Boolean, prev: String?) =
            SetUi(uid, label, kg, reps, done, false, "", 90, false, null, prev)
        val sets = listOf(
            set(0, "1", "18", 12, true, "18×10"),
            set(1, "2", "20", 10, true, "18×10"),
            set(2, "3", "20", 10, false, "20×8"),
        )
        val exName = DisplayLabels.exerciseName(context, def)
        val exercise = ExerciseUi(
            id = def.id,
            name = exName,
            muscles = DisplayLabels.muscleLine(context, def.muscles),
            weighted = true, restSeconds = 90, targetReps = 10, performedReps = 22,
            completedWorkSets = 2, workSetCount = 3, currentSetIndex = 2, sets = sets,
            volumeDone = 416, volumeTarget = 616,
            history = HistoryUi(context.getString(R.string.workout_last_line, "18×10 · 18×10 · 20×8"), 520, null, null, false),
        )
        val set3 = context.getString(R.string.set_number_label, "3")
        val model = WorkoutUiModel(
            routineName = DisplayLabels.title(context, "어깨전문"),
            isPreview = false, paused = false,
            startedAtMs = now - 24 * 60_000L, pausedSinceMs = 0L, totalPausedMs = 0L,
            exerciseIndex = 0, exercises = listOf(exercise),
            restStartAtMs = now - 20_000L, restEndAtMs = now + 70_000L, pausedRestRemainingMs = 0L,
            nextSetText = "$exName $set3",
            restingSet = 0 to 1,
            nextSet = 0 to 2,
            nextSetShort = context.getString(R.string.rest_next_short, set3, "20kg × 10"),
        )
        frame(null) {
            val ctx = LocalContext.current
            ActiveWorkoutScreen(
                model, noActions(),
                LiveLine("", "t").also { it.setTextColor(0xFF63D6DE.toInt()) },
                LiveLine("", "t"),
                has3DModel = { false },
            ) { image3dView(ctx, "arnold_press_$lang") }
        }
        snap("03_sets_rest")
    }

    @Test
    fun capture06WatchPhone() {
        val context = RuntimeEnvironment.getApplication()
        val now = System.currentTimeMillis()
        val def = WorkoutData.catalog.first { it.id == "hammer_curl" }
        fun set(uid: Int, label: String, kg: String, reps: Int, done: Boolean, prev: String?) =
            SetUi(uid, label, kg, reps, done, false, "", 90, false, null, prev)
        val sets = listOf(
            set(0, "1", "14", 10, true, "12×10"),
            set(1, "2", "14", 10, true, "12×10"),
            set(2, "3", "14", 10, false, "14×8"),
            set(3, "4", "14", 8, false, "14×8"),
        )
        val exercise = ExerciseUi(
            id = def.id,
            name = DisplayLabels.exerciseName(context, def),
            muscles = DisplayLabels.muscleLine(context, def.muscles),
            weighted = true, restSeconds = 90, targetReps = 10, performedReps = 20,
            completedWorkSets = 2, workSetCount = 4, currentSetIndex = 2, sets = sets,
            volumeDone = 280, volumeTarget = 532,
            history = HistoryUi(context.getString(R.string.workout_last_line, "12×10 · 12×10 · 14×8 · 14×8"), 464, null, null, false),
        )
        val model = WorkoutUiModel(
            routineName = DisplayLabels.title(context, "등·이두"),
            isPreview = false, paused = false,
            startedAtMs = now - 18 * 60_000L, pausedSinceMs = 0L, totalPausedMs = 0L,
            exerciseIndex = 0, exercises = listOf(exercise),
            restStartAtMs = 0L, restEndAtMs = 0L, pausedRestRemainingMs = 0L, nextSetText = null,
        )
        frame(null) {
            val ctx = LocalContext.current
            ActiveWorkoutScreen(
                model, noActions(),
                LiveLine("", "t").also {
                    it.show(LivePanelText.of(ctx, "ACTIVE", 7, 10, 118).copy(set = 0 to 2))
                    it.setTextColor(0xFF63D6DE.toInt())
                },
                LiveLine("", "t"),
                has3DModel = { false },
            ) { image3dView(ctx, "hammer_curl_$lang") }
        }
        snap("06_watch_phone")
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h780dp-xxxhdpi")
class StoreCaptureKoTempTest : StoreCaptureBase("ko")
