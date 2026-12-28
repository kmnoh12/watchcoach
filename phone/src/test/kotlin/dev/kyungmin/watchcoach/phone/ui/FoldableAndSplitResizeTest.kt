package dev.kyungmin.watchcoach.phone.ui

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.kyungmin.watchcoach.core.ExerciseLog
import dev.kyungmin.watchcoach.core.LoggedSet
import dev.kyungmin.watchcoach.core.WorkoutLog
import dev.kyungmin.watchcoach.phone.WorkoutData
import dev.kyungmin.watchcoach.phone.WorkoutRecord
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/**
 * Verifies all 5 foldable layouts (workout, records, stats, home, tabletop) and continuous
 * real-time split-screen divider resizing across narrow, flip-cover, wide, unfolded and tabletop sizes.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w900dp-h960dp-port-xhdpi")
class FoldableAndSplitResizeTest {
    @get:Rule val compose = createComposeRule()

    @After
    fun tearDown() {
        FoldState.hinge = null
        FoldState.keyboardPx = 0
        KTheme.palette = KPalette.Dark
    }

    private fun noActions(): WorkoutActions = java.lang.reflect.Proxy.newProxyInstance(
        WorkoutActions::class.java.classLoader,
        arrayOf(WorkoutActions::class.java),
    ) { proxy, method, args ->
        when (method.name) {
            "equals" -> proxy === args?.get(0)
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "NoActions"
            "onEditFinished" -> true
            else -> null
        }
    } as WorkoutActions

    private fun workoutModel(resting: Boolean): WorkoutUiModel {
        val now = System.currentTimeMillis()
        val sets = (1..4).map { i ->
            SetUi(i, "$i", "55", 10, i <= 2, false, "", 90, false, null, "50×10")
        }
        val ex = ExerciseUi(
            "lat_pull_down", "랫풀다운", "등, 이두", true, 90, 20, 40, 2, 4, 2, sets,
            volumeDone = 1100, volumeTarget = 2200,
            history = HistoryUi("지난번 50×10 · 50×10", 2000, "55kg로 올리기", dev.kyungmin.watchcoach.core.CoachReason.ALL_TOP, true),
        )
        return WorkoutUiModel(
            "등·이두", false, false, now - 15 * 60_000L, 0L, 0L, 0, listOf(ex),
            if (resting) now - 20_000L else 0L, if (resting) now + 70_000L else 0L, 0L, "다음 랫풀다운 3세트",
            restingSet = if (resting) 0 to 1 else null,
        )
    }

    private fun sampleHomeUi(): HomeUi {
        val routines = WorkoutData.defaultRoutines()
        val rows = routines.mapIndexed { i, r -> RoutineRowUi2(r, if (i == 0) null else i * 3) }
        return HomeUi(
            week = listOf(
                WeekDayUi("월", 0.8, false, false), WeekDayUi("화", null, false, false),
                WeekDayUi("수", 0.5, false, false), WeekDayUi("목", null, true, false),
                WeekDayUi("금", null, false, true), WeekDayUi("토", null, false, true), WeekDayUi("일", null, false, true),
            ),
            weekCount = 2,
            rows = rows,
            longestRest = rows.lastOrNull(),
        )
    }

    @Test
    fun workoutUnfoldedTwoPanesRespectsVerticalHingeAndKeepsOverlaysInRightPane() {
        var densityPx = 2f
        compose.setContent {
            densityPx = LocalDensity.current.density
            val context = LocalContext.current
            Box(Modifier.requiredSize(750.dp, 832.dp)) {
                ActiveWorkoutScreen(
                    workoutModel(resting = true),
                    noActions(),
                    LiveLine("Watch8 연결됨", "t"),
                    LiveLine("휴식 중 · 심박 100bpm", "t"),
                    has3DModel = { false },
                ) { View(context) }
            }
        }
        compose.waitForIdle()
        // Place a vertical hinge at x = 365..385dp inside the 750dp window.
        val hingeStartPx = (365f * densityPx).toInt()
        val hingeEndPx = (385f * densityPx).toInt()
        compose.runOnIdle {
            FoldState.hinge = Hinge(vertical = true, halfOpen = false, start = hingeStartPx, end = hingeEndPx)
        }
        compose.waitForIdle()

        val left = compose.onNodeWithTag("leftPane").assertIsDisplayed().getBoundsInRoot()
        val right = compose.onNodeWithTag("rightPane").assertIsDisplayed().getBoundsInRoot()
        assertTrue("leftPane ($left) must not overlap rightPane ($right)", left.right <= right.left + 1.dp)
        assertTrue("leftPane should stop at hinge start: $left", left.right <= 367.dp)
        assertTrue("rightPane should start at hinge end: $right", right.left >= 383.dp)

        // Volume stats sit in the left pane; set rows sit in the right pane.
        val volume = compose.onNodeWithTag("volumeLine").getBoundsInRoot()
        val setRow = compose.onNodeWithTag("setRow-3").getBoundsInRoot()
        assertTrue("volumeLine ($volume) belongs in leftPane ($left)", volume.right <= left.right + 1.dp)
        assertTrue("setRow-3 ($setRow) belongs in rightPane ($right)", setRow.left >= right.left - 1.dp)

        // Open expanded rest panel: stays strictly inside rightPane so 3D viewer on leftPane remains visible.
        compose.onNodeWithContentDescription("휴식 펼치기").performClick()
        compose.waitForIdle()
        val preset = compose.onNodeWithText("3:00").assertIsDisplayed().getBoundsInRoot()
        assertTrue("rest panel ($preset) must stay inside rightPane ($right)", preset.left >= right.left - 1.dp)
        compose.onNodeWithContentDescription("휴식 접기").performClick()
        compose.waitForIdle()

        // Open keypad in rightPane: hero & close stay inside rightPane while leftPane stays visible.
        compose.onNodeWithTag("setRow-3").performTouchInput { click(Offset(width * 0.45f, height / 2f)) }
        compose.waitForIdle()
        val hero = compose.onNodeWithTag("setValueHero").assertIsDisplayed().getBoundsInRoot()
        assertTrue("keypad ($hero) must stay inside rightPane ($right)", hero.left >= right.left - 1.dp)
        compose.onNodeWithText("닫기").assertIsDisplayed()
        compose.onNodeWithText("랫풀다운").assertIsDisplayed()
    }

    @Test
    fun workoutTabletopSplitsAcrossHorizontalHingeOnFoldAndFlip() {
        var size by mutableStateOf(DpSize(832.dp, 750.dp))
        var densityPx = 2f
        compose.setContent {
            densityPx = LocalDensity.current.density
            val context = LocalContext.current
            Box(Modifier.requiredSize(size)) {
                ActiveWorkoutScreen(
                    workoutModel(resting = true),
                    noActions(),
                    LiveLine("Watch8 연결됨", "t"),
                    LiveLine("휴식 중", "t"),
                    has3DModel = { false },
                ) { View(context) }
            }
        }
        compose.waitForIdle()

        // 1) Fold tabletop (832x750dp, horizontal half-open hinge at y=365..385dp).
        compose.runOnIdle {
            FoldState.hinge = Hinge(vertical = false, halfOpen = true, start = (365f * densityPx).toInt(), end = (385f * densityPx).toInt())
        }
        compose.waitForIdle()
        val foldTop = compose.onNodeWithTag("topPane").assertIsDisplayed().getBoundsInRoot()
        val foldBottom = compose.onNodeWithTag("bottomPane").assertIsDisplayed().getBoundsInRoot()
        assertTrue("topPane ($foldTop) must end above hinge", foldTop.bottom <= 367.dp)
        assertTrue("bottomPane ($foldBottom) must start below hinge", foldBottom.top >= 383.dp)
        // Exercise name is in topPane; set rows are in bottomPane.
        assertTrue(compose.onNodeWithText("랫풀다운").getBoundsInRoot().bottom <= foldTop.bottom + 1.dp)
        assertTrue(compose.onNodeWithTag("setRow-3").getBoundsInRoot().top >= foldBottom.top - 1.dp)

        // Expanded rest opens inside bottomPane (topPane stays unobstructed).
        compose.onNodeWithContentDescription("휴식 펼치기").performClick()
        compose.waitForIdle()
        val restPreset = compose.onNodeWithText("3:00").assertIsDisplayed().getBoundsInRoot()
        assertTrue("rest preset ($restPreset) must stay in bottomPane ($foldBottom)", restPreset.top >= foldBottom.top - 1.dp)
        compose.onNodeWithContentDescription("휴식 접기").performClick()
        compose.waitForIdle()

        // Wide tabletop opens side-panel keypad inside bottomPane.
        compose.onNodeWithTag("setRow-3").performTouchInput { click(Offset(width * 0.45f, height / 2f)) }
        compose.waitForIdle()
        val foldHero = compose.onNodeWithTag("setValueHero").assertIsDisplayed().getBoundsInRoot()
        assertTrue("wide tabletop keypad ($foldHero) must stay in bottomPane ($foldBottom)", foldHero.top >= foldBottom.top - 1.dp)
        compose.onNodeWithText("닫기").assertIsDisplayed().performClick()
        compose.waitForIdle()

        // 2) Flip tabletop (360x780dp, horizontal half-open hinge at y=380..400dp).
        compose.runOnIdle {
            size = DpSize(360.dp, 780.dp)
            FoldState.hinge = Hinge(vertical = false, halfOpen = true, start = (380f * densityPx).toInt(), end = (400f * densityPx).toInt())
        }
        compose.waitForIdle()
        val flipTop = compose.onNodeWithTag("topPane").assertIsDisplayed().getBoundsInRoot()
        val flipBottom = compose.onNodeWithTag("bottomPane").assertIsDisplayed().getBoundsInRoot()
        assertTrue("flip topPane ($flipTop) above hinge", flipTop.bottom <= 382.dp)
        assertTrue("flip bottomPane ($flipBottom) below hinge", flipBottom.top >= 398.dp)

        // Narrow tabletop opens keypad inside bottomPane while topPane 3D viewer stays visible.
        compose.onNodeWithTag("setRow-3").performTouchInput { click(Offset(width * 0.45f, height / 2f)) }
        compose.waitForIdle()
        compose.onNodeWithTag("setValueHero").assertIsDisplayed()
        compose.onNodeWithText("닫기").assertIsDisplayed()
        assertTrue(compose.onNodeWithText("랫풀다운").getBoundsInRoot().bottom <= flipTop.bottom + 1.dp)
    }

    @Test
    fun homeUnfoldedTwoPanesAndSplitResizeSurvivesWithTabBar() {
        var size by mutableStateOf(DpSize(750.dp, 832.dp))
        val ui = sampleHomeUi()
        val actions = HomeActions({}, {}, {}, {}, {}, {}, {}, {}, {})
        compose.setContent {
            Box(Modifier.requiredSize(size).background(KColors.Bg)) {
                Box(Modifier.fillMaxSize().padding(bottom = HomeTabBarRoom)) {
                    HomeScreen(ui, null, actions, watch = true)
                }
                Box(Modifier.align(Alignment.BottomCenter)) {
                    FloatingTabBar(0, true) {}
                }
            }
        }
        compose.waitForIdle()

        // Unfolded: left pane holds start card & week strip; right pane holds routine list.
        val left = compose.onNodeWithTag("leftPane").assertIsDisplayed().getBoundsInRoot()
        val right = compose.onNodeWithTag("rightPane").assertIsDisplayed().getBoundsInRoot()
        assertTrue("home left ($left) and right ($right) must not overlap", left.right <= right.left + 1.dp)
        assertTrue(compose.onNodeWithTag("homeStartCard").getBoundsInRoot().right <= left.right + 1.dp)
        assertTrue(compose.onNodeWithText("내 루틴").getBoundsInRoot().left >= right.left - 1.dp)

        // Continuous split-screen divider drag down to ultra-narrow and flip cover, then back to unfolded (light theme too).
        val dragSizes = listOf(
            DpSize(650.dp, 832.dp), // hysteresis keeps 2-pane
            DpSize(600.dp, 832.dp), // drops to 1-pane
            DpSize(360.dp, 780.dp),
            DpSize(280.dp, 653.dp),
            DpSize(200.dp, 360.dp), // extreme transient split width: FloatingTabBar must not crash
            DpSize(360.dp, 374.dp), // Flip cover
            DpSize(750.dp, 832.dp), // back to unfolded 2-pane
        )
        KTheme.palette = KPalette.Light
        dragSizes.forEach { next ->
            size = next
            compose.waitForIdle()
            compose.onNodeWithText("내 루틴").assertExists()
        }
        compose.onNodeWithTag("leftPane").assertIsDisplayed()
        compose.onNodeWithTag("rightPane").assertIsDisplayed()
    }

    @Test
    fun recordsSupportsUnfoldedTwoPanesTabletopAndSingleColumn() {
        var size by mutableStateOf(DpSize(750.dp, 832.dp))
        var densityPx = 2f
        val month = YearMonth.now()
        val records = listOf(
            WorkoutRecord("$month-03", "어깨전문", 74, 24, 9120.0),
            WorkoutRecord("$month-05", "등·이두", 68, 22, 7840.0),
        )
        compose.setContent {
            densityPx = LocalDensity.current.density
            Box(Modifier.requiredSize(size)) {
                RecordsScreen(records, month, "등·이두", RecordsActions({}, {}, {}))
            }
        }
        compose.waitForIdle()

        // 1) Unfolded two panes: calendar left, records list right.
        val left = compose.onNodeWithTag("leftPane").assertIsDisplayed().getBoundsInRoot()
        val right = compose.onNodeWithTag("rightPane").assertIsDisplayed().getBoundsInRoot()
        assertTrue(left.right <= right.left + 1.dp)
        assertTrue(compose.onNodeWithTag("records-calendar").getBoundsInRoot().right <= left.right + 1.dp)
        assertTrue(compose.onNodeWithText("등·이두").getBoundsInRoot().left >= right.left - 1.dp)

        // 2) Tabletop: calendar topPane, records list bottomPane.
        compose.runOnIdle {
            size = DpSize(832.dp, 750.dp)
            FoldState.hinge = Hinge(vertical = false, halfOpen = true, start = (365f * densityPx).toInt(), end = (385f * densityPx).toInt())
        }
        compose.waitForIdle()
        val top = compose.onNodeWithTag("topPane").assertIsDisplayed().getBoundsInRoot()
        val bottom = compose.onNodeWithTag("bottomPane").assertIsDisplayed().getBoundsInRoot()
        assertTrue(top.bottom <= 367.dp)
        assertTrue(bottom.top >= 383.dp)
        assertTrue(compose.onNodeWithTag("records-calendar").getBoundsInRoot().bottom <= top.bottom + 1.dp)
        assertTrue(compose.onNodeWithText("등·이두").getBoundsInRoot().top >= bottom.top - 1.dp)

        // 3) Narrow split / folded single column.
        compose.runOnIdle {
            FoldState.hinge = null
            size = DpSize(360.dp, 780.dp)
        }
        compose.waitForIdle()
        compose.onNodeWithTag("records-calendar").assertIsDisplayed()
        compose.onNodeWithText("등·이두").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun statsUnfoldedTwoColumnsPreservesSelectionAcrossContinuousResize() {
        var size by mutableStateOf(DpSize(750.dp, 832.dp))
        val today = LocalDate.now()
        val statsUi = StatsUi(
            monthLabel = "12월",
            workouts = listOf(WorkoutLog(today.toEpochDay(), "등·이두", 60, 20, 4080.0)),
            history = listOf(
                ExerciseLog(
                    "bench", today.toEpochDay(),
                    List(10) { LoggedSet(50.0, 10) },
                    startedAtMs = today.atTime(11, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                ),
            ),
            bodies = mapOf("bench" to "가슴"),
            weights = mapOf("bench" to mapOf("가슴" to 1.0)),
            names = mapOf("bench" to "벤치프레스"),
        )
        compose.setContent {
            Box(Modifier.requiredSize(size)) { StatsScreen(statsUi) }
        }
        compose.waitForIdle()

        compose.onNodeWithTag("statsTwoColumns").assertIsDisplayed()
        val sec0 = compose.onNodeWithTag("statsSection-0").getBoundsInRoot()
        val sec1 = compose.onNodeWithTag("statsSection-1").getBoundsInRoot()
        assertTrue("stats left ($sec0) and right ($sec1) must sit side by side", sec0.right <= sec1.left + 1.dp)

        // Select 30-day period in 2-column mode, resize down to narrow split and back: layout switches cleanly.
        compose.onAllNodesWithText("30일").onFirst().performClick()
        compose.waitForIdle()
        size = DpSize(360.dp, 780.dp)
        compose.waitForIdle()
        compose.onNodeWithTag("statsSingleColumn").assertIsDisplayed()
        size = DpSize(280.dp, 640.dp)
        compose.waitForIdle()
        compose.onNodeWithTag("statsSingleColumn").assertExists()
        size = DpSize(832.dp, 750.dp)
        compose.waitForIdle()
        compose.onNodeWithTag("statsTwoColumns").assertIsDisplayed()
    }

    @Test
    fun workoutContinuousSplitDividerDragKeepsKeypadAndRestUsable() {
        var size by mutableStateOf(DpSize(850.dp, 880.dp))
        compose.setContent {
            val context = LocalContext.current
            Box(Modifier.requiredSize(size)) {
                ActiveWorkoutScreen(
                    workoutModel(resting = true),
                    noActions(),
                    LiveLine("Watch8 연결됨", "t"),
                    LiveLine("휴식 중 · 심박 100bpm", "t"),
                    has3DModel = { false },
                ) { View(context) }
            }
        }
        compose.waitForIdle()

        // Open keypad in unfolded 2-pane mode, then drag divider continuously through every breakpoint.
        compose.onNodeWithTag("setRow-3").performTouchInput { click(Offset(width * 0.45f, height / 2f)) }
        compose.waitForIdle()
        compose.onNodeWithTag("setValueHero").assertIsDisplayed()

        val steps = listOf(
            DpSize(700.dp, 880.dp),
            DpSize(660.dp, 880.dp),
            DpSize(645.dp, 880.dp), // within 24dp hysteresis slack -> stays 2-pane
            DpSize(620.dp, 880.dp), // transitions to 1-pane
            DpSize(480.dp, 880.dp),
            DpSize(360.dp, 780.dp),
            DpSize(360.dp, 374.dp), // Flip cover screen
            DpSize(360.dp, 260.dp), // ultra-low split screen
            DpSize(750.dp, 280.dp), // wide ultra-short landscape split (compactLow keypad!)
            DpSize(800.dp, 360.dp), // phone landscape
            DpSize(750.dp, 832.dp), // back to unfolded 2-pane
        )
        steps.forEach { step ->
            size = step
            compose.waitForIdle()
            compose.onNodeWithTag("setValueHero").assertExists()
            compose.onNodeWithText("닫기").assertExists()
        }
        // Close keypad cleanly after all those continuous resizes.
        compose.onNodeWithText("닫기").performClick()
        compose.waitForIdle()

        // Now expand rest panel and drag through every breakpoint again.
        compose.onNodeWithContentDescription("휴식 펼치기").performClick()
        compose.waitForIdle()
        steps.forEach { step ->
            size = step
            compose.waitForIdle()
            compose.onNodeWithText("3:00").assertExists()
        }
    }

    @Test
    fun shortSplitWindowWithLargeTextKeepsTheRestBarToOneRow() {
        var resting by mutableStateOf(false)
        compose.setContent {
            val context = LocalContext.current
            val density = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, 2f),
            ) {
                Box(Modifier.requiredSize(360.dp, 390.dp).testTag("window")) {
                    ActiveWorkoutScreen(workoutModel(resting), noActions(), LiveLine("Watch8 연결됨", "t"),
                        LiveLine("심박 100bpm", "t"), has3DModel = { false }) { View(context) }
                }
            }
        }
        for (state in listOf(false, true)) {
            resting = state
            compose.waitForIdle()
            val window = compose.onNodeWithTag("window").getUnclippedBoundsInRoot()
            val handle = compose.onNodeWithContentDescription("휴식 펼치기").getUnclippedBoundsInRoot()
            val barHeight = window.bottom - handle.top
            org.junit.Assert.assertTrue("resting=$state rest bar $barHeight", barHeight <= 130.dp)
        }
    }
}
