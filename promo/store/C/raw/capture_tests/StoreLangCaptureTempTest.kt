package dev.kyungmin.watchcoach.phone.ui

import android.graphics.BitmapFactory
import android.widget.ImageView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.core.ExerciseLog
import dev.kyungmin.watchcoach.core.LoggedSet
import dev.kyungmin.watchcoach.core.WorkoutLog
import dev.kyungmin.watchcoach.phone.DisplayLabels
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

/** 스토어 시안 C의 한국어·영어 밖 여섯 언어 폰 화면. capture.sh가 잠깐 복사해 돌린다. 숫자는 한국어 캡처와 같다. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class StoreLangCapture(private val lang: String) {
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private val raw = File("../promo/store/C/raw")
    private val noActions = java.lang.reflect.Proxy.newProxyInstance(WorkoutActions::class.java.classLoader,
        arrayOf(WorkoutActions::class.java)) { proxy, method, args ->
        when (method.name) {
            "equals" -> proxy === args?.get(0)
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "NoActions"
            "onEditFinished" -> true
            else -> null
        }
    } as WorkoutActions

    private fun snap(tab: Int?, name: String, content: @Composable () -> Unit) {
        KTheme.palette = KPalette.Dark
        compose.setContent {
            Box(Modifier.fillMaxSize().background(KColors.Bg)) {
                Box(Modifier.fillMaxSize().padding(top = if (tab == 2) 38.dp else 32.dp, bottom = 14.dp)) {
                    content()
                    if (tab != null) Box(Modifier.align(Alignment.BottomCenter)) { FloatingTabBar(tab, true) {} }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(File(raw, "phone/store_${lang}_$name.png").path)
    }

    private fun workout(id: String, picture: String, kg: List<String>, last: List<String>, volume: Int, target: Int, before: Int, name: String) {
        val now = System.currentTimeMillis()
        val def = WorkoutData.catalog.first { it.id == id }
        val exercise = ExerciseUi(
            id = def.id, name = DisplayLabels.exerciseName(app, def), muscles = DisplayLabels.muscleLine(app, def.muscles),
            weighted = true, restSeconds = 90, targetReps = 10, performedReps = 20,
            completedWorkSets = 2, workSetCount = 4, currentSetIndex = 2,
            sets = List(4) { SetUi(it, "${it + 1}", kg[it], if (it == 3) 8 else 10, it < 2, false, "", 90, false, null, last[it]) },
            volumeDone = volume, volumeTarget = target,
            history = HistoryUi(app.getString(R.string.workout_last_line, last.joinToString(" · ")), before, null, null, false),
        )
        val model = WorkoutUiModel(
            routineName = DisplayLabels.title(app, "등·이두"), isPreview = false, paused = false,
            startedAtMs = now - 18 * 60_000L, pausedSinceMs = 0L, totalPausedMs = 0L, exerciseIndex = 0, exercises = listOf(exercise),
            restStartAtMs = 0L, restEndAtMs = 0L, pausedRestRemainingMs = 0L, nextSetText = null,
        )
        snap(null, name) {
            ActiveWorkoutScreen(model, noActions,
                LiveLine("", "t").also {
                    it.show(LivePanelText.of(app, "ACTIVE", 7, 10, 118).copy(set = 0 to 2))
                    it.setTextColor(0xFF63D6DE.toInt())
                }, LiveLine("", "t"), has3DModel = { false }) {
                ImageView(app).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setImageBitmap(requireNotNull(BitmapFactory.decodeFile(File(raw, "3d/$picture.png").path)))
                }
            }
        }
    }

    @Test fun form() = workout("lat_pull_down", "lat_pull_down_card", listOf("50", "55", "55", "55"),
        listOf("45×10", "50×10", "50×9", "50×8"), 1050, 2040, 1800, "02_workout_3d")

    @Test fun sets() = workout("hammer_curl", "hammer_curl_ko", listOf("14", "14", "14", "14"),
        listOf("12×10", "12×10", "14×8", "14×8"), 280, 532, 464, "06_watch_phone")

    @Test fun stats() {
        val today = java.time.LocalDate.of(2026, 12, 31)
        fun day(back: Long, kg: Double) = WorkoutLog(today.toEpochDay() - back, "등·이두", 60, 20, kg)
        val noon = today.atTime(11, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        snap(2, "05_stats") {
            StatsScreen(StatsUi(
                monthLabel = LocaleFormat.formatMonthShort(today.monthValue, LocaleFormat.activeLocale(app)),
                workouts = listOf(day(3, 6100.0), day(1, 5800.0), day(0, 6300.0), day(10, 5200.0), day(8, 4900.0), day(6, 5600.0)),
                history = listOf(ExerciseLog("bench", today.toEpochDay(), List(12) { LoggedSet(50.0, 10) }, startedAtMs = noon)),
                bodies = mapOf("bench" to "가슴"), weights = mapOf("bench" to mapOf("가슴" to 1.0)), names = mapOf("bench" to ""),
                nowMs = noon + 3_600_000L,
            ))
        }
    }
}

@Config(sdk = [34], qualifiers = "de-rDE-w360dp-h780dp-xxxhdpi")
class StoreLangDeTempTest : StoreLangCapture("de")

@Config(sdk = [34], qualifiers = "es-rES-w360dp-h780dp-xxxhdpi")
class StoreLangEsTempTest : StoreLangCapture("es")

@Config(sdk = [34], qualifiers = "ja-rJP-w360dp-h780dp-xxxhdpi")
class StoreLangJaTempTest : StoreLangCapture("ja")

@Config(sdk = [34], qualifiers = "pt-rBR-w360dp-h780dp-xxxhdpi")
class StoreLangPtTempTest : StoreLangCapture("pt-BR")

@Config(sdk = [34], qualifiers = "zh-rCN-w360dp-h780dp-xxxhdpi")
class StoreLangHansTempTest : StoreLangCapture("zh-Hans")

@Config(sdk = [34], qualifiers = "zh-rTW-w360dp-h780dp-xxxhdpi")
class StoreLangHantTempTest : StoreLangCapture("zh-Hant")
