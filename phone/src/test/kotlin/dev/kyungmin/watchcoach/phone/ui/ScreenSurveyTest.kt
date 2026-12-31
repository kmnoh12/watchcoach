package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.phone.*
import java.io.File
import dev.kyungmin.watchcoach.phone.R
import dev.kyungmin.watchcoach.phone.countText
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Device-size survey (not a regression test): captures the main screens at many window sizes, font scales and both themes,
 * and writes every cut-off or wrapped short label next to the pictures. Runs only with SCREEN_SURVEY=<output folder>.
 * SCREEN_SURVEY_ONLY=<regex on the variant name> narrows it. SCREEN_SURVEY_LANG=<locale qualifier, e.g. de-rDE> changes the language;
 * run one variant at a time then, several in one JVM can leave the Compose test clock spinning.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ScreenSurveyTest(private val variant: String, private val w: Int, private val h: Int, private val font: Float, private val dark: Boolean) {
    companion object {
        /** Full display size in dp. A status bar and a gesture bar are painted over it, as on a real phone. */
        private val SIZES = listOf(
            320 to 640, 360 to 640, 360 to 780, 360 to 800, 393 to 852, 412 to 915, 480 to 1040,
            384 to 832, 360 to 840, 360 to 374, 361 to 399, 344 to 882, 411 to 960, 475 to 751, 704 to 933, 707 to 823, 750 to 832, 768 to 884, 859 to 954,
            933 to 704, 800 to 1280, 1280 to 800, 800 to 360,
        )

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<Array<Any>> = listOf(arrayOf<Any>("320x640_f20_de_light", 320, 640, 2.0f, false)) + SIZES.flatMap { (w, h) ->
            buildList {
                add(arrayOf<Any>("${w}x${h}_f10_light", w, h, 1.0f, false))
                if (w <= 412 || h <= 400) add(arrayOf<Any>("${w}x${h}_f15_light", w, h, 1.5f, false))
                if ((w == 360 && h == 800) || (w == 768) || (w == 1280)) add(arrayOf<Any>("${w}x${h}_f10_dark", w, h, 1.0f, true))
                if ((w == 360 && h == 800) || w == 320 || w == 344) add(arrayOf<Any>("${w}x${h}_f20_light", w, h, 2.0f, false))
                if (w == 360 && h == 800) add(arrayOf<Any>("${w}x${h}_f20_dark", w, h, 2.0f, true))
                if (w == 360 && h == 800) add(arrayOf<Any>("${w}x${h}_f13_light", w, h, 1.3f, false))
            }
        }
    }

    private val compose = createComposeRule()

    private val configure = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                assumeTrue(System.getenv("SCREEN_SURVEY") != null)
                assumeTrue(System.getenv("SCREEN_SURVEY_ONLY")?.let { Regex(it).containsMatchIn(variant) } ?: true)
                RuntimeEnvironment.setQualifiers("${System.getenv("SCREEN_SURVEY_LANG") ?: if ("_de_" in variant) "de-rDE" else "ko-rKR"}-w${w}dp-h${h}dp-${if (w > h) "land" else "port"}-xhdpi")
                RuntimeEnvironment.setFontScale(font)
                base.evaluate()
            }
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(configure).around(compose)

    private val out get() = System.getenv("SCREEN_SURVEY")!!

    /** 32dp status bar and 24dp gesture bar, the space MainActivity pads away from the screens. */
    private fun frame(tab: Int?, bars: Boolean = true, content: @androidx.compose.runtime.Composable () -> Unit) {
        KTheme.palette = if (dark) KPalette.Dark else KPalette.Light
        compose.setContent {
            Box(Modifier.fillMaxSize().background(KColors.Bg)) {
                Box(Modifier.fillMaxSize().padding(top = if (bars) 32.dp else 0.dp, bottom = if (bars) 24.dp else 0.dp)) {
                    Box(Modifier.fillMaxSize().padding(bottom = if (tab != null && tab != 2) 86.dp else 0.dp)) { content() }
                    if (tab != null) Box(Modifier.align(Alignment.BottomCenter)) { FloatingTabBar(tab, true) {} }
                }
                if (bars) {
                    Box(Modifier.fillMaxWidth().height(32.dp).background(Color(0x33FF00FF)))
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(24.dp).background(Color(0x33FF00FF)))
                }
            }
        }
        compose.waitForIdle()
    }

    private fun capture(screen: String) {
        compose.waitForIdle()
        // The workout screen scrolls to the current set a moment after it opens.
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("$out/$variant/$screen.png")
        report(screen)
    }

    /** Lists texts that are clipped, ellipsized, or a short label broken onto several lines. */
    private fun report(screen: String) {
        val lines = mutableListOf<String>()
        fun walk(node: SemanticsNode) {
            val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
                ?: node.config.getOrNull(SemanticsProperties.EditableText)?.text
            val get = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
            if (text != null && get != null) {
                val results = mutableListOf<TextLayoutResult>()
                compose.runOnUiThread { get(results) }
                results.firstOrNull()?.let { layout ->
                    val cut = layout.multiParagraph.didExceedMaxLines || (0 until layout.lineCount).any { layout.isLineEllipsized(it) }
                    // A single unwrapped line wider than its box is lost without an ellipsis.
                    val clipped = !layout.layoutInput.softWrap && layout.didOverflowWidth
                    if (cut || clipped) lines += "CUT\t$variant\t$screen\t$text"
                    else if (layout.lineCount > 1 && text.length <= 10 && !text.contains('\n')) lines += "WRAP\t$variant\t$screen\t$text"
                }
            }
            node.children.forEach(::walk)
        }
        compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().forEach(::walk)
        File("$out/$variant").mkdirs()
        File("$out/$variant/$screen.txt").writeText(lines.distinct().joinToString("\n"))
    }

    @Test
    fun home() {
        val rows = WorkoutData.defaultRoutines().mapIndexed { i, r -> RoutineRowUi2(r, if (i == 0) null else i * 3) }
        val ui = HomeUi(
            week = listOf(
                WeekDayUi("월", 0.8, false, false), WeekDayUi("화", null, false, false), WeekDayUi("수", 0.5, false, false),
                WeekDayUi("목", null, true, false), WeekDayUi("금", null, false, true), WeekDayUi("토", null, false, true),
                WeekDayUi("일", null, false, true),
            ),
            weekCount = 2, rows = rows, longestRest = rows.lastOrNull(),
        )
        frame(0) { HomeScreen(ui, null, HomeActions({}, {}, {}, {}, {}, {}, {}, {}, {}), watch = true) }
        capture("01_home")
    }

    @Test
    fun homeFirst() {
        val days = listOf("월", "화", "수", "목", "금", "토", "일")
        val ui = HomeUi(days.mapIndexed { i, d -> WeekDayUi(d, null, i == 3, i > 3) }, 0, emptyList(), null)
        frame(0) { HomeScreen(ui, null, HomeActions({}, {}, {}, {}, {}, {}, {}, {}, {}), watch = false) }
        capture("01b_home_first")
    }

    @Test
    fun homeRunning() {
        val days = listOf("월", "화", "수", "목", "금", "토", "일")
        val rows = WorkoutData.defaultRoutines().mapIndexed { i, r -> RoutineRowUi2(r, i * 3) }
        val ui = HomeUi(days.mapIndexed { i, d -> WeekDayUi(d, if (i == 0) 0.8 else null, i == 3, i > 3) }, 1, rows, rows.lastOrNull())
        val running = RunningUi("등·이두", "랫풀다운 2/4", false, RunningNow("랫풀다운", 3, 1, 7)) { 760L }
        frame(0) { HomeScreen(ui, running, HomeActions({}, {}, {}, {}, {}, {}, {}, {}, {}), watch = true) }
        capture("01c_home_running")
    }

    @Test
    fun records() {
        val month = java.time.YearMonth.now()
        val records = listOf(
            WorkoutRecord("${month}-03", "어깨전문", 74, 24, 9120.0),
            WorkoutRecord("${month}-05", "등·이두", 68, 22, 7840.0),
            WorkoutRecord("${month}-09", "가슴·삼두", 81, 26, 10450.0),
        )
        frame(1) { RecordsScreen(records, month, "가슴·삼두", RecordsActions({}, {}, {})) }
        capture("08_records")
    }

    @Test
    fun stats() {
        val today = java.time.LocalDate.now()
        frame(2) {
            StatsScreen(
                StatsUi(
                    monthLabel = "12월",
                    workouts = listOf(dev.kyungmin.watchcoach.core.WorkoutLog(today.toEpochDay(), "등·이두", 60, 20, 4080.0)),
                    history = listOf(dev.kyungmin.watchcoach.core.ExerciseLog("bench", today.toEpochDay(),
                        List(12) { dev.kyungmin.watchcoach.core.LoggedSet(50.0, 10) },
                        startedAtMs = today.atTime(11, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())),
                    bodies = mapOf("bench" to "가슴"),
                    weights = mapOf("bench" to mapOf("가슴" to 1.0, "전면어깨" to 0.5)),
                    names = mapOf("bench" to "벤치프레스"),
                ),
            )
        }
        capture("09_stats")
    }

    @Test
    fun menu() {
        frame(3) { MenuScreen("0.2.53", MenuActions(update = UpdateActions({}, { null }))) }
        capture("10_menu")
    }

    @Test
    fun settings() {
        frame(null) { SettingsScreen(SettingsActions({})) }
        capture("11_settings")
    }

    @Test
    fun library() {
        frame(null) {
            val context = androidx.compose.ui.platform.LocalContext.current
            LibraryScreen(WorkoutData.catalog, LibraryActions({}, {}, {}), LibraryHistory(mapOf("flat_bench" to "60kg × 12")),
                setOf("incline_bench"), emptySet(), FavoriteUi(setOf("machine_fly")) {}) { ExercisePreviewView(context, it.id) }
        }
        capture("07_add_exercise")
    }

    @Test
    fun routineDetail() {
        val routine = WorkoutData.defaultRoutines()[1]
        frame(null) {
            val context = androidx.compose.ui.platform.LocalContext.current
            // The same strings MainActivity builds, so a language run shows the real second line.
            val rows = routine.exercises.mapIndexed { i, item ->
                RoutineRowUi(i, DisplayLabels.exerciseName(context, item.exercise),
                    context.countText(R.plurals.routine_exercise_subtitle, item.sets.size, DisplayLabels.muscleLine(context, item.exercise.muscles),
                        item.sets.size, context.countText(R.plurals.count_reps, item.sets.sumOf { it.targetReps })),
                    { placeholder(context) })
            }
            RoutineDetailScreen(DisplayLabels.title(context, routine.name), rows, context.getString(R.string.workout_start), KIcon.Play, false,
                RoutineDetailActions({}, {}, {}, {}, { _, _ -> }, {}, {}, {}))
        }
        capture("02_routine_detail")
    }

    @Test
    fun result() {
        frame(null) {
            WorkoutResultScreen(
                ResultUi(
                    "등·이두", "68분 · 22세트",
                    listOf(ResultSectionUi("랫풀다운 · 세트 1", SetAnalysisUi("lat_pull_down", "랫풀다운", 0, 10, 10, 10, 0.87).resultMetricRows(),
                        listOf(2.9, 3.0, 2.8, 2.6, 2.9, 3.1, 3.3, 3.4, 3.6, 3.5))),
                    ANALYSIS_ESTIMATE_NOTE,
                    listOf(
                        RecordUi("랫풀다운", RecordTier.MAX_WEIGHT, "62.5kg", "이전 60kg · +2.5kg", value = 62.5, previous = 60.0),
                        RecordUi("시티드 로우", RecordTier.REPS, "50kg 12회", "이 무게 최고 횟수 · 이전 10회", reps = 12, previousReps = 10),
                        RecordUi("덤벨 컬", RecordTier.ESTIMATE, "추정 1RM 24 → 25kg", ""),
                    ),
                ),
                {}, {},
            )
        }
        capture("12_result")
    }

    @Test
    fun resultCounts() {
        frame(null) {
            val context = androidx.compose.ui.platform.LocalContext.current
            val exercise = DisplayLabels.exerciseName(context, "dumbbell_curl", "덤벨 바이셉 컬")
            val first = ResultSet(1, "20kg × 10", "20kg × 9", true)
            val second = ResultSet(2, "20kg × 8", "20kg × 8", false)
            val one = ResultExercise(exercise, first.today, "+1", 1, listOf(first))
            val two = one.copy(sets = listOf(first, second))
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                ExerciseResultCard(one, initiallyExpanded = true)
                ExerciseResultCard(two, initiallyExpanded = true)
            }
        }
        capture("16_result_counts")
    }

    /** Result screen with real saved data, without the painted bars: the header button is placed in root coordinates. */
    @Test
    fun savedResult() = savedResult(compared = true)

    @Test
    fun savedResultFirst() = savedResult(compared = false)

    @Test
    fun sharePicture() = savedResult(compared = true, share = true)

    private fun savedResult(compared: Boolean, share: Boolean = false) {
        // Language runs are about the labels; this one waits on saved data and can leave the next test spinning.
        assumeTrue(System.getenv("SCREEN_SURVEY_LANG") == null || System.getenv("SCREEN_SURVEY_SAVED") != null)
        val context = RuntimeEnvironment.getApplication()
        val exercises = listOf(Triple("lat_pull_down", "랫풀다운", 55.0 to 10), Triple("seated_row", "시티드 로우", 50.0 to 12), Triple("dumbbell_curl", "덤벨 바이셉 컬", 12.0 to 10))
        fun save(id: String, at: Long, less: Boolean) {
            val sets = exercises.flatMapIndexed { exercise, (name, label, load) -> (0..3).map { index ->
                val weight = load.first - if (less && exercise == 0) 5 else 0
                val reps = load.second - if (less && exercise == 1) 2 else 0
                dev.kyungmin.watchcoach.core.PlannedSetSnapshot(exercise, name, index, reps, weight, true,
                    exerciseName = label, performedReps = reps, repSource = dev.kyungmin.watchcoach.core.SetRepSource.MANUAL)
            } }
            dev.kyungmin.watchcoach.phone.FinishedWorkoutStore(context).finish(
                dev.kyungmin.watchcoach.core.WorkoutSnapshot(
                    sessionId = id, routineId = "back", exerciseIndex = 2, setIndex = 3,
                    plannedSets = sets, performedReps = emptyMap(), phase = dev.kyungmin.watchcoach.core.WorkoutPhase.WORKING,
                    restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false,
                    startedAtMs = at, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
                    lastCompletedSetKey = null, captureStates = emptyMap()),
                "등·이두", 62)
        }
        if (compared) save("survey-before", 1794394800000L - 7 * 86_400_000L, less = true)
        save("survey", 1794394800000L, less = false)
        if (share) {
            val data = loadResultPresentation(context, "survey")
            frame(null, bars = false) {
                androidx.compose.foundation.layout.Column { ResultSharePicture(data, Modifier) }
            }
        } else frame(null, bars = false) {
            WorkoutResultScreen(ResultUi("등·이두", "62분 · 12세트", emptyList(), "", sessionId = "survey"), {}, {})
        }
        try {
            compose.waitUntil(30000) { compose.onAllNodesWithTag("bodyMap").fetchSemanticsNodes().isNotEmpty() }
        } catch (_: ComposeTimeoutException) { }
        capture(if (share) "18_share_picture" else if (compared) "15_result_saved" else "17_result_first")
    }

    private fun placeholder(context: android.content.Context) = android.widget.TextView(context).apply {
        text = "3D"
        gravity = android.view.Gravity.CENTER
        setTextColor(0xFFFFFFFF.toInt())
        setBackgroundColor(0xFF34322E.toInt())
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

    private fun model(resting: Boolean, manual: Boolean = false): WorkoutUiModel {
        val context = RuntimeEnvironment.getApplication()
        val now = System.currentTimeMillis()
        fun set(uid: Int, label: String, kg: String, reps: Int, done: Boolean, prev: String?) =
            SetUi(uid, label, kg, reps, done, false, "", 90, false, null, prev)
        val sets = listOf(
            set(0, "1", "50", 10, true, "45×10"), set(1, "2", "55", 10, true, "50×10"),
            set(2, "3", "102.5", 10, false, "100×9"), set(3, "4", "55", 8, false, null),
        )
        val exercise = ExerciseUi(
            "lat_pull_down", "랫풀다운", "등, 이두", true, 90, 10, 20, 2, 4, 2, sets,
            volumeDone = 1050, volumeTarget = 2100,
            history = HistoryUi("지난번 45×10 · 50×10 · 50×9", 1840, "55kg로 올리기", dev.kyungmin.watchcoach.core.CoachReason.ALL_TOP, true),
            manual = manual,
        )
        return WorkoutUiModel(
            "등·이두", false, false, now - 21 * 60_000L, 0L, 0L, 0, listOf(exercise),
            if (resting) now - 20_000L else 0L, if (resting) now + 70_000L else 0L, 0L, "다음 랫풀다운 3세트",
            restingSet = if (resting) 0 to 1 else null,
            nextSet = if (resting) 0 to 2 else null, nextSetShort = if (resting) context.getString(R.string.rest_next_short, context.getString(R.string.set_number_label, "3"), "102.5kg × 10") else null,
        )
    }

    private fun workoutFrame(resting: Boolean, manual: Boolean = false) = frame(null) {
        val context = androidx.compose.ui.platform.LocalContext.current
        ActiveWorkoutScreen(
            model(resting, manual), noActions(),
            // Counting by the watch: the live count of set 3. By hand: only the connection line.
            LiveLine("Watch8 연결됨 · 랫풀다운 · 세트 3", "t").also {
                if (!resting && !manual) it.show(LivePanelText.of(context, "ACTIVE", 7, 10, 112).copy(set = 0 to 2))
                it.setTextColor(0xFF63D6DE.toInt())
            },
            LiveLine("", "t"),
            has3DModel = { false },
        ) { placeholder(context) }
    }

    @Test
    fun workoutAndKeypad() {
        workoutFrame(false)
        capture("03_workout")
        val row = compose.onNodeWithTag("setRow-3")
        try { row.performScrollTo() } catch (_: AssertionError) { }
        try {
            row.performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 0.45f, height / 2f)) }
            compose.waitForIdle()
        } catch (_: AssertionError) { }
        val opened = compose.onAllNodesWithTag("setValueHero").fetchSemanticsNodes().isNotEmpty()
        capture(if (opened) "04_keypad" else "04_keypad_FAILED_TO_OPEN")
    }

    @Test
    fun workoutManual() {
        workoutFrame(false, manual = true)
        capture("03b_workout_manual")
    }

    @Test
    fun rest() {
        workoutFrame(true)
        capture("05_workout_resting")
    }

    @Test
    fun expandedRest() {
        frame(null) { ExpandedRestPanel(RestClock(true, false, 70000, 90000), 90, false, {}, {}, {}, {}, {}) }
        capture("06_rest_panel")
    }

    private fun overlay(screen: String, sheet: Boolean, content: @androidx.compose.runtime.Composable (() -> Unit) -> Unit) {
        val state = OverlayState()
        var shown by mutableStateOf(false)
        frame(null) { OverlayHost(state); if (shown) Unit }
        compose.runOnUiThread { state.show(Overlay(sheet) { dismiss -> content(dismiss) }) }
        capture(screen)
    }

    @Test
    fun dialog() = overlay("13_dialog", false) { dismiss ->
        ConfirmDialog("운동을 종료할까요?", "지금까지의 기록은 저장되지 않습니다.", "계속 운동", "종료", dismiss) {}
    }

    @Test
    fun sheet() = overlay("14_set_sheet", true) {
        fun seg(vararg labels: String, selected: Int) = labels.mapIndexed { i, l -> SegOption(l, i == selected) {} }
        SetSheet(
            "1세트", "케이블 익스터널 로테이션 · 25회",
            listOf(
                SegGroup("세트 종류", seg("일반", "웜업", "슈퍼", "드랍", "실패", "보조", selected = 1), "근육을 준비하기 위한 워밍업"),
                SegGroup("그립", seg("노멀", "오버", "언더", "뉴트럴", "더보기", selected = 0), "표준 그립"),
                SegGroup("운동 강도 (RPE)", seg("-", "6", "7", "8", "9", "10", "상세", selected = 4), "확실히 1개 더 가능"),
            ),
            listOf(SheetAction("다음 세트로 복제", false) {}, SheetAction("세트 삭제", true) {}),
        )
    }
}
