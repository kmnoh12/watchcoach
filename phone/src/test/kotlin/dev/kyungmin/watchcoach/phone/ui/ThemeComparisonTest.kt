package dev.kyungmin.watchcoach.phone.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.view.View
import android.widget.ImageView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.core.ExerciseLog
import dev.kyungmin.watchcoach.core.LoggedSet
import dev.kyungmin.watchcoach.core.WorkoutLog
import dev.kyungmin.watchcoach.phone.ExercisePreviewView
import dev.kyungmin.watchcoach.phone.LibraryHistory
import dev.kyungmin.watchcoach.phone.ThemeChoice
import dev.kyungmin.watchcoach.phone.WorkoutData
import dev.kyungmin.watchcoach.phone.WorkoutRecord
import dev.kyungmin.watchcoach.phone.exerciseDescription
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The main screens in the dark palette and both light candidates, switched while on screen:
 * build/outputs/roborazzi/theme/{dark,a,b}/<screen>.png. The 3D area shows build/theme-viewer/lat_<palette>.png when present.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xxhdpi")
class ThemeComparisonTest {
    @get:Rule val compose = createComposeRule()
    @After fun back() { KTheme.palette = KPalette.Dark }

    private val palettes = listOf("dark" to KPalette.Dark, "a" to KPalette.CleanWhite, "b" to KPalette.WarmWhite)
    private val now = System.currentTimeMillis()
    private val today = LocalDate.now()

    private fun shots(name: String, before: () -> Unit = {}, content: @Composable () -> Unit) {
        compose.setContent { content() }
        compose.waitForIdle()
        before()
        palettes.forEach { (folder, palette) ->
            compose.runOnUiThread { KTheme.palette = palette }
            compose.mainClock.advanceTimeBy(600)
            compose.waitForIdle()
            compose.onRoot().captureRoboImage("build/outputs/roborazzi/theme/$folder/$name.png")
        }
    }

    /** Stands in for the WebView. */
    private fun picture(context: Context, name: String): View {
        val id = when (KTheme.palette) { KPalette.Dark -> "dark"; KPalette.CleanWhite -> "A"; else -> "B" }
        val file = File("build/theme-viewer/${name}_$id.png")
        return ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            if (file.exists()) setImageBitmap(BitmapFactory.decodeFile(file.path))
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

    private fun workout(resting: Boolean): WorkoutUiModel {
        val sets = listOf("50" to 10, "55" to 10, "55" to 10, "55" to 8).mapIndexed { i, (kg, reps) ->
            SetUi(i, "${i + 1}", kg, reps, i < 2, false, "", 90, false, null, listOf("45×10", "50×10", "50×9", null)[i])
        }
        fun exercise(id: String, name: String) = ExerciseUi(id, name, "등, 이두", true, 90, 38, 20, 2, 4, 2, sets, 1050, 2100,
            HistoryUi("지난번 45×10 · 50×10 · 50×9", 1840, null, null, false))
        return WorkoutUiModel("등·이두", false, false, now - 21 * 60_000L, 0L, 0L, 0,
            listOf(exercise("lat_pull_down", "랫풀다운"), exercise("seated_row", "시티드 로우"), exercise("barbell_curl", "바벨 컬")),
            if (resting) now - 20_000L else 0L, if (resting) now + 70_000L else 0L, 0L, "다음 랫풀다운 3세트",
            restingSet = if (resting) 0 to 1 else null)
    }

    @Composable private fun Workout(resting: Boolean) {
        val context = LocalContext.current
        val live = LivePanelText.of(if (resting) "RESTING" else "WORKING_START_CONFIRMED", 7, 10, 112)
        key(KTheme.palette) {
            ActiveWorkoutScreen(workout(resting), actions, LiveLine("", "t").also { it.show(live.copy(set = 0 to 2)) }, LiveLine("", "t"),
                has3DModel = { true }) { picture(context, "lat") }
        }
    }

    @Test fun home() {
        val rows = WorkoutData.defaultRoutines().mapIndexed { i, r -> RoutineRowUi2(r, if (i == 0) null else i * 3) }
        val ui = HomeUi(listOf(WeekDayUi("월", 0.8, false, false), WeekDayUi("화", null, false, false), WeekDayUi("수", 0.5, false, false),
            WeekDayUi("목", null, true, false), WeekDayUi("금", null, false, true), WeekDayUi("토", null, false, true), WeekDayUi("일", null, false, true)),
            2, rows, rows.last())
        shots("home") {
            Box(Modifier.fillMaxSize().background(KColors.Bg)) {
                HomeScreen(ui, null, HomeActions({}, {}, {}, {}, {}, {}, {}, {}, {}))
                Box(Modifier.align(Alignment.BottomCenter)) { FloatingTabBar(0, true) {} }
            }
        }
    }

    @Test fun homeRunning() {
        val rows = WorkoutData.defaultRoutines().map { RoutineRowUi2(it, 3) }
        shots("home_running") {
            HomeScreen(HomeUi(emptyList(), 0, rows, null), RunningUi("등·이두", "랫풀다운 3세트", false) { 1268L }, HomeActions({}, {}, {}, {}, {}, {}, {}, {}, {}))
        }
    }

    @Test fun addExercise() = shots("add") {
        val context = LocalContext.current
        LibraryScreen(WorkoutData.catalog, LibraryActions({}, {}, {}), LibraryHistory(mapOf("flat_bench" to "60kg × 12")),
            mapOf("incline_bench" to 1), FavoriteUi(setOf("machine_fly")) {}) { ExercisePreviewView(context, it.id) }
    }

    @Test fun workoutActive() = shots("workout") { Workout(false) }
    @Test fun workoutRest() = shots("rest") { Workout(true) }

    @Test fun workoutKeypad() = shots("keypad", before = {
        compose.onAllNodesWithTag("setRow-3")[0].performScrollTo().performTouchInput { click(Offset(width * 0.32f, height / 2f)) }
    }) {
        val context = LocalContext.current
        ActiveWorkoutScreen(workout(false), actions, LiveLine("Watch8 연결됨", "t"), LiveLine("", "t")) { picture(context, "lat") }
    }

    @Test fun records() {
        val month = YearMonth.now()
        val records = listOf(WorkoutRecord("$month-03", "어깨전문", 74, 24, 9120.0), WorkoutRecord("$month-05", "등·이두", 68, 22, 7840.0),
            WorkoutRecord("$month-09", "가슴·삼두", 81, 26, 10450.0), WorkoutRecord("${today}", "하체", 62, 20, 12100.0))
        shots("records") { RecordsScreen(records, month, "가슴·삼두", RecordsActions({}, {}, {})) }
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

    @Test fun info() = shots("info") {
        val context = LocalContext.current
        val exercise = WorkoutData.catalog.first { it.id == "lat_pull_down" }
        key(KTheme.palette) {
            ExerciseInfoScreen(ExerciseInfoUi(exercise.name, exercise.muscles, exerciseDescription(context, exercise),
                listOf("최고 중량" to "62.5kg × 8회"), listOf("총 볼륨" to "24,300kg"), ""), {}, favorite = true to {}) { picture(context, "lat") }
        }
    }

    @Test fun settings() = shots("settings") { SettingsScreen(SettingsActions({}), theme = ThemeChoice.LIGHT) }

    @Test fun result() = shots("result") {
        Column(Modifier.fillMaxSize().background(KColors.Bg)) {
            RecordList(listOf(RecordUi("랫풀다운", RecordTier.MAX_WEIGHT, "62.5kg", "이전 60kg · +2.5kg", value = 62.5, previous = 60.0),
                RecordUi("시티드 로우", RecordTier.REPS, "50kg 12회", "이 무게 최고 횟수 · 이전 10회", reps = 12, previousReps = 10)))
            RepTempoBars(listOf(2.9, 3.0, 2.8, 2.6, 3.4, 3.6))
            ResultButton("내보내기", false) {}
            ResultButton("확인", true) {}
        }
    }

    private fun overlay(name: String, sheet: Boolean, content: @Composable (() -> Unit) -> Unit) {
        val state = OverlayState()
        shots(name, before = {
            compose.runOnUiThread { state.show(Overlay(sheet) { dismiss -> content(dismiss) }) }
            compose.waitForIdle()
        }) { Box(Modifier.fillMaxSize().background(KColors.Bg)) { OverlayHost(state) } }
    }

    @Test fun setSheet() = overlay("sheet", true) {
        fun seg(vararg labels: String, selected: Int) = labels.mapIndexed { i, l -> SegOption(l, i == selected) {} }
        SetSheet("1세트", "랫풀다운 · 10회", listOf(SegGroup("세트 종류", seg("일반", "웜업", "슈퍼", "드랍", selected = 1), "근육을 준비하기 위한 워밍업")),
            listOf(SheetAction("다음 세트로 복제", false) {}, SheetAction("세트 삭제", true) {}))
    }

    @Test fun stopDialog() = overlay("dialog", false) { dismiss ->
        StopWorkoutDialog("운동을 종료할까요?", "완료한 6세트를 기록으로 저장할 수 있습니다.", dismiss, {}, {})
    }
}
