package dev.kyungmin.watchcoach.phone.ui

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.core.ExerciseTaxonomy
import dev.kyungmin.watchcoach.phone.WorkoutData
import dev.kyungmin.watchcoach.phone.WorkoutRecord
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.YearMonth

/** Overlapping, cut or contradictory text found in the night screen review of 2026-12-23. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class ScreenDefectTest {
    @get:Rule val compose = createComposeRule()

    private fun shot(name: String) = compose.onRoot().captureRoboImage("build/outputs/roborazzi/defect-$name.png")
    private fun assertWhole(node: SemanticsNodeInteraction) {
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        val text = layout.layoutInput.text
        val box = node.fetchSemanticsNode().size
        assertFalse("Ellipsis in: $text", (0 until layout.lineCount).any { layout.isLineEllipsized(it) })
        assertEquals("Last line of: $text", text.length, layout.getLineEnd(layout.lineCount - 1))
        assertTrue("Height of: $text ${(0 until layout.lineCount).map { layout.getLineBottom(it) }} in $box", layout.getLineBottom(layout.lineCount - 1) <= box.height + 1f)
        assertTrue("Width of: $text", (0 until layout.lineCount).all { layout.getLineRight(it) <= box.width + 1f })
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
    private fun exercise(id: String, name: String, history: HistoryUi? = null) = ExerciseUi(id, name, "등, 이두", true, 90, 40, 0, 0, 4, 0,
        (1..4).map { SetUi(it, "$it", "50", 10, false, false, "", 90, false, null, "45×10") }, 0, 2000, history)
    private fun model(exercises: List<ExerciseUi>) = WorkoutUiModel("등·이두", false, false, System.currentTimeMillis() - 60_000, 0L, 0L, 0,
        exercises, 0L, 0L, 0L, null)
    private fun show(model: WorkoutUiModel) = compose.setContent {
        val context = LocalContext.current
        ActiveWorkoutScreen(model, noActions(), LiveLine("Watch8 연결됨", "t"), LiveLine("", "t")) { View(context) }
    }

    @Test fun theMoveToTheNextMachineIsNotCalledASetInProgress() {
        val now = System.currentTimeMillis()
        show(model(listOf(exercise("lat_pull_down", "랫풀다운"), exercise("seated_row", "시티드 로우")))
            .copy(exerciseIndex = 1, restStartAtMs = now, restEndAtMs = now + 60_000, restingSet = 0 to 0, supersetMove = true, supersetRestSeconds = 10))
        compose.onNodeWithText("휴식 중").assertExists()
        compose.onNodeWithText("1세트 준비").assertExists()
        compose.onNodeWithText("1세트 진행 중").assertDoesNotExist()
    }

    /** The card under the rest bar is only further down the list: scrolling brings all of it above the bar. */
    @Test fun theNextTargetScrollsClearOfTheRestBar() {
        val history = HistoryUi("지난번 45×10", 1840, "55kg로 올리기", dev.kyungmin.watchcoach.core.CoachReason.ALL_TOP, true)
        show(model(listOf(exercise("lat_pull_down", "랫풀다운", history))))
        val card = compose.onNodeWithText("적용", substring = true).performScrollTo()
        assertTrue(card.getBoundsInRoot().bottom <= compose.onNodeWithContentDescription("휴식 펼치기").getBoundsInRoot().top)
    }

    private fun keypadKeepsThePanelBesideTheInfoButton(name: String) {
        show(model(listOf(exercise("cable_external_rotation", "케이블 익스터널 로테이션"))))
        compose.onNodeWithTag("setRow-3").performScrollTo().performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 0.45f, height / 2f)) }
        compose.onNodeWithTag("setValueHero").assertExists()
        val panel = compose.onNodeWithText("Watch8 연결됨").getBoundsInRoot()
        val info = compose.onNodeWithContentDescription("케이블 익스터널 로테이션 정보", useUnmergedTree = true).getBoundsInRoot()
        val title = compose.onNodeWithText("케이블 익스터널 로테이션").getBoundsInRoot()
        assertTrue("$panel $info", panel.right <= info.left || panel.top >= info.bottom)
        assertTrue("$panel $title", panel.left >= title.right || panel.top >= title.bottom)
        shot(name)
    }
    /** A low phone with the keypad open leaves a strip too thin for two texts: the watch reading goes, the name stays readable. */
    private fun aSqueezedViewerDrawsNoOverlappingText(name: String) {
        show(model(listOf(exercise("cable_external_rotation", "케이블 익스터널 로테이션"))))
        compose.onNodeWithTag("setRow-3").performScrollTo().performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 0.45f, height / 2f)) }
        compose.onNodeWithTag("setValueHero").assertExists()
        compose.onNodeWithText("Watch8 연결됨").assertDoesNotExist()
        compose.onNodeWithContentDescription("케이블 익스터널 로테이션 정보", useUnmergedTree = true).assertExists()
        shot(name)
    }
    @Test @Config(qualifiers = "ko-rKR-w280dp-h653dp-xxhdpi") fun keypadPanel280() = aSqueezedViewerDrawsNoOverlappingText("keypad-280")
    @Test @Config(qualifiers = "ko-rKR-w320dp-h640dp-xxhdpi") fun keypadPanel320() = aSqueezedViewerDrawsNoOverlappingText("keypad-320")
    @Test fun keypadPanel360() = keypadKeepsThePanelBesideTheInfoButton("keypad-360")

    @Test @Config(qualifiers = "ko-rKR-w800dp-h360dp-land-xxhdpi") fun allSixRestPresetsFitAPhoneLyingOnItsSide() {
        compose.setContent { ExpandedRestPanel(RestClock(true, false, 70000, 90000), 90, false, {}, {}, {}, {}, {}) }
        listOf("0:30", "1:00", "1:30", "2:00", "2:30", "3:00").forEach {
            val node = compose.onNodeWithText(it).assertIsDisplayed()
            assertEquals(node.fetchSemanticsNode().size.width.toFloat(), node.fetchSemanticsNode().boundsInRoot.width, 1f)
        }
        shot("rest-land")
    }

    @Test fun theCalibrationPickerUnderlinesOneBodyTab() {
        val entries = WorkoutData.catalog.map { item ->
            val (order, title) = ExerciseTaxonomy.section(item.bodyCategory, item.pattern)
            LibraryEntry(item, order, title, ExerciseTaxonomy.bodyRank(item.bodyCategory))
        }
        compose.setContent {
            val context = LocalContext.current
            ExerciseBrowser(entries, {}, { View(context) })
        }
        compose.onAllNodesWithTag("tab-underline", useUnmergedTree = true).assertCountEquals(1)
        shot("picker")
        compose.onAllNodesWithText("등").onFirst().performClick()
        compose.onAllNodesWithTag("tab-underline", useUnmergedTree = true).assertCountEquals(1)
    }

    private fun records() {
        val month = YearMonth.now()
        compose.setContent { RecordsScreen(listOf(WorkoutRecord("$month-09", "가슴·삼두", 81, 26, 10450.0)), month, null, RecordsActions({}, {}, {})) }
        val node = compose.onNodeWithText("81분 · 26세트", useUnmergedTree = true).performScrollTo()
        assertWhole(node)
    }
    @Test @Config(qualifiers = "ko-rKR-w280dp-h653dp-xxhdpi") fun recordSetsAreReadableAt280() { records(); shot("records-280") }
    @Test @Config(qualifiers = "ko-rKR-w320dp-h640dp-xxhdpi") fun recordSetsAreReadableAt320() = records()

    @Test @Config(qualifiers = "ko-rKR-w280dp-h653dp-xxhdpi") fun theMenuTipIsWholeAt280() {
        compose.setContent { MenuScreen("0.2.40", MenuActions(update = UpdateActions({}, { null }))) }
        assertWhole(compose.onNodeWithText("워치를 손목에", substring = true))
        shot("menu-280")
    }

    @Test fun aResultWithoutADateHasNoLooseDot() {
        compose.setContent { WorkoutResultScreen(ResultUi("등·이두", "", emptyList(), ""), {}, {}) }
        compose.onNodeWithText("저장됨").assertExists()
        compose.onNodeWithText("저장됨 ·", substring = true).assertDoesNotExist()
        shot("result")
    }

    private fun longRoutineName() {
        compose.setContent {
            val context = LocalContext.current
            RoutineDetailScreen("상체 루틴", listOf(RoutineRowUi(0, "케이블 스트레이트바 트라이셉스 푸시다운", "삼두 · 3세트", { View(context) })),
                "시작", KIcon.Play, false, RoutineDetailActions({}, {}, {}, {}, { _, _ -> }, {}, {}, {}))
        }
        assertWhole(compose.onNodeWithText("케이블 스트레이트바 트라이셉스 푸시다운", useUnmergedTree = true))
        val name = compose.onNodeWithText("케이블 스트레이트바 트라이셉스 푸시다운", useUnmergedTree = true).getBoundsInRoot()
        val sub = compose.onNodeWithText("삼두 · 3세트", useUnmergedTree = true)
        shot("routine-name")
        assertWhole(sub)
        assertTrue(sub.getBoundsInRoot().top >= name.bottom)
    }
    @Test fun aLongExerciseNameTakesTwoLinesInTheRoutine() { longRoutineName(); shot("routine-name") }

    @Test fun aSavedCaptureCountNoLongerAsksAboutTen() {
        val clip = CapturePlaybackUi("id", "케이블 외회전", null, 0, emptyList(), emptyList(), confirmedCount = 11)
        compose.setContent { CalibrationResultScreen(clip, emptyList(), false, {}, {}, {}, {}) }
        compose.onNodeWithText("저장한 횟수").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("10회 했나요?").assertDoesNotExist()
        compose.onNodeWithText("맞습니다").assertDoesNotExist()
        shot("capture")
    }

    @Test @Config(qualifiers = "ko-rKR-w320dp-h640dp-xxhdpi")
    fun smallScreenLargeFontResultAndRestKeepControlsReadableInLightAndDark() {
        val sample = ResultPresentation(
            "등·이두", "2026년 11월 11일 수요일 · 오전 11:59", "11.11 WED", 68, "10,450",
            listOf(ResultExercise("랫풀다운", "55kg × 10회", "+5kg", 1, listOf(ResultSet(1, "55kg × 10회", "50kg × 10회", record = true)), changed = true)),
            "평균 132bpm", 1, avgHeart = "132", maxHeart = "168", kcal = "412",
            heartPoints = listOf(0L to 110, 60_000L to 145, 120_000L to 168),
            records = listOf(ResultRecord("lat_pull_down", "랫풀다운", RecordTier.MAX_WEIGHT, "55kg", "이전 50kg · +5kg")),
            sessionDelta = ResultSessionDelta("+420kg", "+6.0%", 1, "+8회", 1),
            nextGoals = listOf(ResultNextGoal("lat_pull_down", "랫풀다운", "60kg × 8회", "+5kg", steppedUp = true)),
        )
        try {
            compose.setContent {
                val base = androidx.compose.ui.platform.LocalDensity.current
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(base.density, fontScale = 1.5f),
                ) {
                    androidx.compose.foundation.layout.Column {
                        ResultChangeSummaryCard(sample)
                        ResultHeadlineStats(sample)
                    }
                }
            }
            for (palette in listOf(KPalette.Dark, KPalette.Light)) {
                compose.runOnUiThread { KTheme.palette = palette }
                compose.waitForIdle()
                compose.onNodeWithTag("resultChangeSummary").assertIsDisplayed()
                compose.onNodeWithTag("resultHeadlineStats").assertIsDisplayed()
                assertWhole(compose.onNodeWithText("10,450 kg", useUnmergedTree = true))
            }
        } finally {
            KTheme.palette = KPalette.Dark
        }
    }
}
