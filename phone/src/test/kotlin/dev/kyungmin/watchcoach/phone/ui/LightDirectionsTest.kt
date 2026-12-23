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
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.core.ExerciseLog
import dev.kyungmin.watchcoach.core.LoggedSet
import dev.kyungmin.watchcoach.core.WorkoutLog
import dev.kyungmin.watchcoach.phone.ExercisePreviewView
import dev.kyungmin.watchcoach.phone.LibraryHistory
import dev.kyungmin.watchcoach.phone.ThemeChoice
import dev.kyungmin.watchcoach.phone.WorkoutData
import java.io.File
import java.time.LocalDate
import org.junit.After
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The light proposals on five screens: build/outputs/roborazzi/directions/<dark|now|a|b|bl|b1|c>/<screen>.png.
 * Needs local pictures in build/light-design/<a|b|c>/ (viewer.png, stats.png, thumbs/<id>.png); without them it is skipped.
 * Same sample data as ThemeComparisonTest.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xxhdpi")
class LightDirectionsTest {
    @get:Rule val compose = createComposeRule()
    @After fun back() { KTheme.palette = KPalette.Dark }

    private val today = LocalDate.now()
    private val now = System.currentTimeMillis()
    // "dark" and "now" are the app as it is, with its own pictures, for the side-by-side.
    private val directions = listOf("dark" to KPalette.Dark, "now" to KPalette.Light, "a" to LightLine, "b1" to LightNeu, "b" to LightLift, "bl" to LightLiftPale, "c" to LightStage)

    private fun image(context: Context, path: String, corner: Float = 0f): View = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        File(path).takeIf { it.exists() }?.let { setImageBitmap(BitmapFactory.decodeFile(it.path)) }
        if (corner > 0f) {
            val density = context.resources.displayMetrics.density
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = corner * density }
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
    }

    /** B, B-1 and C share the dark-backdrop pictures; "bl" is B around a light 3D. */
    private fun pictures(dir: String) = "build/light-design/" + when (dir) { "b", "b1" -> "c"; "bl" -> "b"; else -> dir }

    private fun shots(name: String, content: @Composable (String) -> Unit) {
        Assume.assumeTrue(File("build/light-design/a/viewer.png").exists())
        var current = "dark"
        KTheme.palette = KPalette.Dark
        compose.setContent {
            key(KTheme.palette) {
                val dir = current
                CompositionLocalProvider(LocalFigureStandIn provides { c: Context -> image(c, when (dir) {
                    "dark" -> "build/theme-viewer/stats_dark.png"
                    "now" -> "build/theme-viewer/stats_A.png"
                    else -> "${pictures(dir)}/stats.png"
                }) }) {
                    content(dir)
                }
            }
        }
        directions.forEach { (folder, palette) ->
            compose.runOnUiThread { current = folder; KTheme.palette = palette }
            compose.mainClock.advanceTimeBy(1500)
            compose.waitForIdle()
            compose.onRoot().captureRoboImage("build/outputs/roborazzi/directions/$folder/$name.png")
        }
    }

    @Test fun home() {
        val rows = WorkoutData.defaultRoutines().mapIndexed { i, r -> RoutineRowUi2(r, if (i == 0) null else i * 3) }
        val ui = HomeUi(listOf(WeekDayUi("월", 0.8, false, false), WeekDayUi("화", null, false, false), WeekDayUi("수", 0.5, false, false),
            WeekDayUi("목", null, true, false), WeekDayUi("금", null, false, true), WeekDayUi("토", null, false, true), WeekDayUi("일", null, false, true)),
            2, rows, rows.last())
        shots("home") {
            Box(Modifier.fillMaxSize().background(KColors.Bg)) {
                Box(Modifier.fillMaxSize().padding(bottom = 86.dp)) {
                    HomeScreen(ui, null, HomeActions({}, {}, {}, {}, {}, {}, {}, {}, {}))
                }
                Box(Modifier.align(Alignment.BottomCenter)) { FloatingTabBar(0, true) {} }
            }
        }
    }

    @Test fun addExercise() = shots("add") { dir ->
        val context = LocalContext.current
        LibraryScreen(WorkoutData.catalog, LibraryActions({}, {}, {}), LibraryHistory(mapOf("flat_bench" to "60kg × 12")),
            mapOf("incline_bench" to 1), FavoriteUi(setOf("machine_fly")) {}) {
            if (dir == "dark" || dir == "now") ExercisePreviewView(context, it.id)
            else image(context, "${pictures(dir)}/thumbs/${it.id}.png", 10f)
        }
    }

    private val actions = java.lang.reflect.Proxy.newProxyInstance(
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

    private fun workout(): WorkoutUiModel {
        val sets = listOf("50" to 10, "55" to 10, "55" to 10, "55" to 8).mapIndexed { i, (kg, reps) ->
            SetUi(i, "${i + 1}", kg, reps, i < 2, false, "", 90, false, null, listOf("45×10", "50×10", "50×9", null)[i])
        }
        fun exercise(id: String, name: String) = ExerciseUi(id, name, "등, 이두", true, 90, 38, 20, 2, 4, 2, sets, 1050, 2100,
            HistoryUi("지난번 45×10 · 50×10 · 50×9", 1840, null, null, false))
        return WorkoutUiModel("등·이두", false, false, now - 21 * 60_000L, 0L, 0L, 0,
            listOf(exercise("lat_pull_down", "랫풀다운"), exercise("seated_row", "시티드 로우"), exercise("barbell_curl", "바벨 컬")),
            0L, 0L, 0L, "다음 랫풀다운 3세트", restingSet = null)
    }

    @Test fun workoutActive() = shots("workout") { dir ->
        val context = LocalContext.current
        val live = LivePanelText.of("WORKING_START_CONFIRMED", 7, 10, 112)
        ActiveWorkoutScreen(workout(), actions, LiveLine("", "t").also { it.show(live.copy(set = 0 to 2)) }, LiveLine("", "t"),
            has3DModel = { true }) {
            image(context, when (dir) {
                "dark" -> "build/theme-viewer/lat_dark.png"
                "now" -> "build/theme-viewer/lat_A.png"
                else -> "${pictures(dir)}/viewer.png"
            })
        }
    }

    @Test fun stats() {
        val day = today.toEpochDay()
        val at = today.atTime(11, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        fun log(id: String, ago: Int, kg: Double) = ExerciseLog(id, day - ago, List(10) { LoggedSet(kg, 10) }, startedAtMs = at - ago * 86_400_000L)
        val ui = StatsUi("12월", listOf(0, 2, 4, 7, 9, 11).map { WorkoutLog(day - it, "등·이두", 60, 20, 4080.0 + it * 200) },
            listOf(log("bench", 0, 60.0), log("row", 2, 50.0), log("squat", 4, 80.0), log("bench", 7, 55.0), log("row", 9, 45.0)),
            mapOf("bench" to "가슴", "row" to "등", "squat" to "하체"),
            mapOf("bench" to mapOf("가슴" to 1.0, "전면어깨" to 0.5), "row" to mapOf("등" to 1.0, "이두" to 0.5), "squat" to mapOf("대퇴사두" to 1.0)),
            mapOf("bench" to "벤치프레스", "row" to "시티드 로우", "squat" to "스쿼트"))
        shots("stats") { StatsScreen(ui) }
    }

    @Test fun settings() = shots("settings") { SettingsScreen(SettingsActions({}), theme = ThemeChoice.LIGHT) }
}
