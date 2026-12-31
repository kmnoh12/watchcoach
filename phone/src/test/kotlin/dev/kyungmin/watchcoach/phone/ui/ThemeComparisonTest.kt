package dev.kyungmin.watchcoach.phone.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.view.View
import android.widget.ImageView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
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
 * The main screens in the dark and the light palette, switched while on screen:
 * build/outputs/roborazzi/theme/{dark,light}/<screen>.png. The 3D area uses the same dark exercise picture in either theme when present.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class ThemeComparisonTest {
    @get:Rule val compose = createComposeRule()
    @After fun back() { KTheme.palette = KPalette.Dark }

    private val palettes = listOf("dark" to KPalette.Dark, "light" to KPalette.Light)
    private val now = System.currentTimeMillis()
    private val today = LocalDate.now()

    private fun shots(name: String, before: () -> Unit = {}, content: @Composable () -> Unit) {
        compose.setContent { content() }
        compose.waitForIdle()
        before()
        palettes.forEach { (folder, palette) ->
            compose.runOnUiThread { KTheme.palette = palette; pictures.forEach { it() } }
            compose.mainClock.advanceTimeBy(600)
            compose.waitForIdle()
            compose.onRoot().captureRoboImage("build/outputs/roborazzi/theme/$folder/$name.png")
        }
    }

    /** Stands in for the WebView. */
    private val pictures = mutableListOf<() -> Unit>()
    private fun picture(context: Context, name: String): View = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        val show = {
            val file = File("build/theme-viewer/${name}_dark.png")
            if (file.exists()) setImageBitmap(BitmapFactory.decodeFile(file.path))
        }
        show()
        pictures += show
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
        val live = LivePanelText.of(org.robolectric.RuntimeEnvironment.getApplication(), if (resting) "RESTING" else "WORKING_START_CONFIRMED", 7, 10, 112)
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
                // Match the app scaffold's reserved space beneath the Home screen.
                Box(Modifier.fillMaxSize().padding(bottom = 86.dp)) {
                    HomeScreen(ui, null, HomeActions({}, {}, {}, {}, {}, {}, {}, {}, {}))
                }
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
            setOf("incline_bench"), emptySet(), FavoriteUi(setOf("machine_fly")) {}) { ExercisePreviewView(context, it.id) }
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

    private fun statsUi(): StatsUi {
        val day = today.toEpochDay()
        val at = today.atTime(11, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        fun log(id: String, ago: Int, kg: Double) = ExerciseLog(id, day - ago, List(10) { LoggedSet(kg, 10) }, startedAtMs = at - ago * 86_400_000L)
        val ui = StatsUi("12월", listOf(0, 2, 4, 7, 9, 11).map { WorkoutLog(day - it, "등·이두", 60, 20, 4080.0 + it * 200) },
            listOf(log("bench", 0, 60.0), log("row", 2, 50.0), log("squat", 4, 80.0), log("bench", 7, 55.0), log("row", 9, 45.0)),
            mapOf("bench" to "가슴", "row" to "등", "squat" to "하체"),
            mapOf("bench" to mapOf("가슴" to 1.0, "전면어깨" to 0.5), "row" to mapOf("등" to 1.0, "이두" to 0.5), "squat" to mapOf("대퇴사두" to 1.0)),
            mapOf("bench" to "벤치프레스", "row" to "시티드 로우", "squat" to "스쿼트"))
        return ui
    }

    @Test fun stats() = shots("stats") { StatsScreen(statsUi()) }

    @Test fun statsFigure() {
        val dark = File("build/theme-viewer/stats_dark.png")
        val light = File("build/light-design/c/stats.png")
        org.junit.Assume.assumeTrue(dark.isFile && light.isFile)
        val ui = statsUi()
        shots("stats_figure") {
            key(KTheme.palette) {
                androidx.compose.runtime.CompositionLocalProvider(LocalFigurePreview provides { context ->
                    ImageView(context).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setImageBitmap(BitmapFactory.decodeFile((if (KTheme.palette.isDark) dark else light).path))
                    }
                }) { StatsScreen(ui) }
            }
        }
    }

    @Test fun info() = shots("info") {
        val context = LocalContext.current
        val exercise = WorkoutData.catalog.first { it.id == "lat_pull_down" }
        key(KTheme.palette) {
            ExerciseInfoScreen(ExerciseInfoUi(exercise.name, exercise.muscles, exerciseDescription(context, exercise),
                listOf("최고 중량" to "62.5kg × 8회"), listOf("총 볼륨" to "24,300kg"), ""), {}, favorite = true to {}) { picture(context, "lat") }
        }
    }

    @Test fun calibration() = shots("calibration") {
        val context = LocalContext.current
        val exercises = WorkoutData.catalog.filter { it.id in setOf("lat_pull_down", "seated_row", "dumbbell_curl", "squat") }
        val ui = CalibrationUi(
            exercises.map { LibraryEntry(it, 0, "측정·보정", 0) },
            "워치와 폰 셀카 카메라로 내 동작을 함께 기록합니다.",
            exercises.associate { it.id to "촬영하여 보정" }, exercises.map { it.id }.toSet(),
        )
        CalibrationScreen(ui, { false }, { CalibrationButtonUi("보정 종료·저장", false) },
            CalibrationActions({}, {}, {}), { ExercisePreviewView(context, it.id) })
    }

    @Test fun cameraPermission() = shots("camera_permission") {
        val context = LocalContext.current
        val preview = androidx.compose.runtime.remember { View(context).apply { setBackgroundColor(android.graphics.Color.rgb(40, 44, 44)) } }
        val overlay = androidx.compose.runtime.remember { View(context) }
        CalibrationCameraScreen(CalibrationCameraUi(status = "카메라 권한 필요", permissionNeeded = true),
            "덤벨 컬", dev.kyungmin.watchcoach.core.CameraPoseGuide.familyFor("dumbbell_curl"), preview, overlay,
            {}, {}, {}, {}, {}, {}, {})
    }

    @Test fun exerciseRecord() = shots("exercise_record") {
        val context = LocalContext.current
        ExerciseRecordScreen(ExerciseRecordUi("랫풀다운", "등, 이두", 30, 28,
            listOf(RecordSetUi(0, 10, true), RecordSetUi(1, 10, true), RecordSetUi(2, 8, true)),
            90, listOf(RecentLogUi("12월 21일", "50kg × 10회")), listOf("최고 중량" to "55kg")), {}, {}) { picture(context, "lat") }
    }

    @Test fun manualCount() = shots("manual_count") {
        Box(Modifier.fillMaxSize().background(KColors.Bg), contentAlignment = Alignment.BottomCenter) {
            ManualCountSheet("실제 횟수", listOf(12), listOf(1)) {}
        }
    }

    @Test fun profile() = shots("profile") {
        dev.kyungmin.watchcoach.phone.WorkoutProfileTheme {
            dev.kyungmin.watchcoach.phone.WorkoutProfileEditor(dev.kyungmin.watchcoach.phone.WorkoutProfile(), null, {}, {})
        }
    }

    @Test fun posture() = shots("posture") {
        WorkoutPostureScreen(emptyMap(), {}, { _, _ -> })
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

    @Test fun choiceSheet() = overlay("sheet_choice", true) {
        ChoiceSheet("운동 강도 (RPE)", listOf("선택 안 함" to "", "10" to "더는 불가", "9" to "확실히 1개 더 가능", "8" to "확실히 2개 더 가능"), selected = "9") {}
    }

    @Test fun menuSheet() = overlay("sheet_menu", true) {
        SheetOptions("랫풀다운", listOf(SheetItem(KIcon.Swap, "운동 대체", featured = true) {}, SheetItem(KIcon.Clock, "휴식 시간", featured = true, value = "90초") {},
            SheetItem(KIcon.Reload, "지난 세트 불러오기") {}, SheetItem(KIcon.Trash, "운동 삭제", destructive = true) {}))
    }

    @Test fun confirm() = overlay("dialog_confirm", false) { dismiss ->
        ConfirmDialog("이 기록을 삭제할까요?", "삭제한 기록은 되돌릴 수 없습니다.", "취소", "삭제", dismiss) {}
    }

    @Test fun routineDetail() = shots("routine") {
        val context = LocalContext.current
        val routine = WorkoutData.defaultRoutines()[1]
        RoutineDetailScreen(routine.name, routine.exercises.mapIndexed { i, item ->
            RoutineRowUi(i, item.exercise.name, "${item.sets.size}세트 · ${item.exercise.muscles}", { ExercisePreviewView(context, item.exercise.id) })
        }, "시작", KIcon.Play, false, RoutineDetailActions({}, {}, {}, {}, { _, _ -> }, {}, {}, {}))
    }

    @Test fun supersetRoutine() = shots("routine_superset") {
        val context = LocalContext.current
        val routine = WorkoutData.defaultRoutines()[1]
        RoutineDetailScreen(routine.name, routine.exercises.mapIndexed { i, item ->
            RoutineRowUi(i, item.exercise.name, "${item.sets.size}세트 · ${item.exercise.muscles}", { ExercisePreviewView(context, item.exercise.id) })
        }, "시작", KIcon.Play, false, RoutineDetailActions({}, {}, {}, {}, { _, _ -> }, {}, {}, {}, chains = { List(routine.exercises.size - 1) { it == 1 } }))
    }

    @Test fun statsEmpty() = shots("stats_empty") { StatsScreen(StatsUi("12월")) }
    @Test fun recordsEmpty() = shots("records_empty") { RecordsScreen(emptyList(), YearMonth.now(), null, RecordsActions({}, {}, {})) }
    @Test fun restPanel() = shots("rest_panel") {
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.background(KColors.Bg)) {
            ExpandedRestPanel(RestClock(true, false, 70_000, 90_000), 90, false, {}, {}, {}, {}, {})
        }
    }

    @Test fun recordCelebration() = shots("celebration") {
        val context = LocalContext.current
        key(KTheme.palette) {
            ActiveWorkoutScreen(workout(true).copy(recordBanner = RecordBannerUi(1, RecordUi("랫풀다운", RecordTier.MAX_WEIGHT, "62.5kg", "이전 60kg · +2.5kg", value = 62.5, previous = 60.0))),
                actions, LiveLine("Watch8 연결됨", "t"), LiveLine("", "t"), has3DModel = { true }) { picture(context, "lat") }
        }
    }

    /** A 3D page made before the light theme: it stays dark, so the words over it stay light. */
    @Test fun oldViewerPage() {
        KTheme.viewerFollows = false
        try {
            shots("workout_old_viewer") {
                val context = LocalContext.current
                ActiveWorkoutScreen(workout(false), actions, LiveLine("", "t").also { it.show(LivePanelText.of(org.robolectric.RuntimeEnvironment.getApplication(), "WORKING_START_CONFIRMED", 7, 10, 112).copy(set = 0 to 2)) },
                    LiveLine("", "t"), has3DModel = { true }) { picture(context, "lat") }
            }
        } finally { KTheme.viewerFollows = true }
    }

    @Test fun savedResultAndItsAlwaysDarkPicture() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val sets = (0..2).flatMap { e -> (0..3).map { i ->
            dev.kyungmin.watchcoach.core.PlannedSetSnapshot(e, listOf("lat_pull_down", "seated_row", "dumbbell_curl")[e], i, 10, 50.0, true,
                exerciseName = listOf("랫풀다운", "시티드 로우", "덤벨 컬")[e], performedReps = 10, repSource = dev.kyungmin.watchcoach.core.SetRepSource.MANUAL)
        } }
        dev.kyungmin.watchcoach.phone.FinishedWorkoutStore(app).finish(dev.kyungmin.watchcoach.core.WorkoutSnapshot(
            sessionId = "theme-result", routineId = "back", exerciseIndex = 2, setIndex = 3, plannedSets = sets, performedReps = emptyMap(),
            phase = dev.kyungmin.watchcoach.core.WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false,
            startedAtMs = 1794394800000L, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap()), "등·이두", 62)
        shots("result_saved", before = {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("6,000", substring = true).fetchSemanticsNodes().isNotEmpty() }
        }) { WorkoutResultScreen(ResultUi("등·이두", "62분 · 12세트", emptyList(), "", sessionId = "theme-result"), {}, {}) }
        compose.onNodeWithText("내보내기").performClick()
        compose.waitForIdle()
        fun picture(name: String, palette: KPalette): android.graphics.Bitmap? {
            compose.runOnUiThread { KTheme.palette = palette }
            compose.waitForIdle()
            val file = File("build/outputs/roborazzi/theme/$name/export_picture.png")
            compose.onNodeWithTag("exportPicture").captureRoboImage(file.path)
            return BitmapFactory.decodeFile(file.path)
        }
        val light = picture("light", KPalette.Light)
        compose.onAllNodes(androidx.compose.ui.test.isRoot())[1].captureRoboImage("build/outputs/roborazzi/theme/light/result_export.png")
        val dark = picture("dark", KPalette.Dark)
        // Files are only written when Roborazzi records.
        if (light != null && dark != null) {
            // Below the rounded top corners, where the sheet behind shows through.
            fun inside(p: android.graphics.Bitmap) = android.graphics.Bitmap.createBitmap(p, 0, 45, p.width, p.height - 45)
            org.junit.Assert.assertTrue(inside(light).sameAs(inside(dark)))
            org.junit.Assert.assertEquals(KPalette.Dark.resultCard, androidx.compose.ui.graphics.Color(light.getPixel(light.width / 2, 12)))
        }
    }

    /** The typed number, the page and the watch's count stay as they were when the theme changes. */
    @Test fun switchingWithTheKeypadOpenKeepsTheTypedValueThePageAndTheCount() {
        val live = LiveLine("", "t").also { it.show(LivePanelText.of(org.robolectric.RuntimeEnvironment.getApplication(), "WORKING_START_CONFIRMED", 7, 10, 112).copy(set = 1 to 2)) }
        val model = workout(false).copy(exerciseIndex = 1)
        compose.setContent { val context = LocalContext.current; ActiveWorkoutScreen(model, actions, live, LiveLine("", "t")) { View(context) } }
        compose.onNodeWithText("시티드 로우").assertIsDisplayed()
        val thirdSet = hasAnyAncestor(hasTestTag("setRow-3"))
        val currentWeight = thirdSet and hasText("5") and hasClickAction() and hasAnySibling(hasText("7"))
        compose.onNode(currentWeight).performScrollTo().performClick()
        compose.mainClock.advanceTimeBy(600)
        repeat(2) { compose.onAllNodesWithText("9").filterToOne(hasSetTextAction().not()).performClick() }
        compose.waitForIdle()
        listOf(KPalette.Light, KPalette.Dark, KPalette.Light).forEach { palette ->
            compose.runOnUiThread { KTheme.palette = palette }
            compose.mainClock.advanceTimeBy(600)
            compose.onNodeWithTag("setValueHero").assertTextContains("99")
            compose.onNodeWithText("시티드 로우").assertIsDisplayed()
            compose.onNode(hasAnyAncestor(hasTestTag("livePanel")) and hasText("7")).assertIsDisplayed()
            compose.onNode(thirdSet and hasText("7")).assertIsDisplayed()
        }
    }
}
