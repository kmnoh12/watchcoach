package dev.kyungmin.watchcoach.phone.ui

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioSettings
import dev.kyungmin.watchcoach.core.ExerciseLog
import dev.kyungmin.watchcoach.core.LoggedSet
import dev.kyungmin.watchcoach.core.WorkoutLog
import dev.kyungmin.watchcoach.phone.WorkoutRecord
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.YearMonth

/** Regression tests for remaining phone screen wrap, clipping, and touch-target defects. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class LeftUiFixesTest {
    @get:Rule val compose = createComposeRule()

    private val noWorkoutActions = java.lang.reflect.Proxy.newProxyInstance(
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

    private fun layoutOf(node: SemanticsNodeInteraction): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    private fun assertNoKoreanMidWordBreak(node: SemanticsNodeInteraction, label: String) {
        val layout = layoutOf(node)
        val raw = layout.layoutInput.text.text
        val lines = (0 until layout.lineCount).map {
            raw.substring(layout.getLineStart(it), layout.getLineEnd(it)).replace("\u2060", "").trim()
        }
        val expectedWords = raw.replace("\u2060", "").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val actualWords = lines.flatMap { it.split(Regex("\\s+")).filter { w -> w.isNotEmpty() } }
        assertTrue(
            "$label split inside a word: lines=$lines",
            actualWords == expectedWords,
        )
    }

    private fun assertNotClipped(node: SemanticsNodeInteraction, label: String) {
        val layout = layoutOf(node)
        val box = node.fetchSemanticsNode().size
        assertFalse("$label has visual overflow", layout.hasVisualOverflow)
        assertTrue(
            "$label clipped horizontally: right=${layout.getLineRight(0)} > width=${box.width}",
            (0 until layout.lineCount).all { layout.getLineRight(it) <= box.width + 1f },
        )
    }

    /** Issue 1: Result screen big title ("…익스텐션 완료") must break between Korean words on API 34 too. */
    @Test
    fun resultLongTitleWrapsBetweenWordsOnApi34() {
        val title = "케이블 스트레이트바 오버헤드 트라이셉 익스텐션"
        compose.setContent {
            DesignedWorkoutResult(
                ResultUi(title = title, subtitle = "", sections = emptyList(), footnote = "", carryOver = true),
                back = {}, done = {},
            )
        }
        compose.waitForIdle()
        val node = compose.onNodeWithText("$title 완료", useUnmergedTree = true).assertIsDisplayed()
        assertNoKoreanMidWordBreak(node, "result title")
    }

    /** Issue 2: Narrow widths (280dp & 320dp) must not clip NumberStepper speed/set values or split start-speed hint. */
    @Test
    @Config(qualifiers = "ko-rKR-w280dp-h653dp-xxhdpi")
    fun narrowCardioStepperValueAndStartHintStayIntactAt280dp() {
        compose.setContent {
            Column(Modifier.fillMaxSize().background(KColors.Bg).padding(horizontal = 16.dp)) {
                CardioControls(
                    saved = CardioSettings(CardioMachine.INCLINE, speedTenths = 125, gradeHalves = 30),
                    set = SetUi(1, "1", "", null, false, false, "", 90, false),
                    preview = true, paused = false, resting = false, current = true,
                    onAdjust = {}, onPause = {}, onDone = {},
                )
            }
        }
        compose.waitForIdle()
        assertNotClipped(compose.onNodeWithText("12.5 km/h", useUnmergedTree = true).assertIsDisplayed(), "speed value")
        assertNoKoreanMidWordBreak(
            compose.onNodeWithText("기구 속도와 똑같이", useUnmergedTree = true).assertIsDisplayed(),
            "start speed hint",
        )
    }

    /** Issue 3: Large text (2.0x) on 360dp must not split "3세트 진행 중" mid-word. */
    @Test
    @Config(qualifiers = "ko-rKR-w360dp-h780dp-xxhdpi")
    fun workoutSetHeadingDoesNotSplitMidWordAtLargeFont() {
        val now = System.currentTimeMillis()
        val sets = (1..4).map {
            SetUi(it, "$it", "60", 10, it <= 2, false, "", 90, false, null, "55×10")
        }
        val ex = ExerciseUi("lat_pull_down", "랫풀다운", "등", true, 90, 40, 20, 2, 4, 2, sets, 1200, 2400, null)
        val model = WorkoutUiModel("등·이두", false, false, now - 60_000, 0, 0, 0, listOf(ex), 0, 0, 0, null)
        compose.setContent {
            val ctx = LocalContext.current
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2.0f)) {
                ActiveWorkoutScreen(model, noWorkoutActions, LiveLine("Watch8 연결됨", "t"), LiveLine("", "t")) { View(ctx) }
            }
        }
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        val node = compose.onNodeWithText("3세트 진행 중", useUnmergedTree = true).assertIsDisplayed()
        assertNoKoreanMidWordBreak(node, "set heading")
    }

    /** Issue 4: Stats fatigue "지금" button has at least 48x48dp touch target without clipping tick labels at 280dp. */
    @Test
    @Config(qualifiers = "ko-rKR-w280dp-h653dp-xxhdpi")
    fun statsFatigueNowButtonMeetsTouchTargetWithoutClippingTicks() {
        val now = System.currentTimeMillis()
        val ui = StatsUi(
            monthLabel = "12월",
            workouts = listOf(WorkoutLog(now - 3600_000L, "가슴·삼두", 60, 12, 8500.0)),
            history = listOf(ExerciseLog("bench_press", LocalDate.of(2026, 12, 31).toEpochDay(), listOf(LoggedSet(80.0, 10)), startedAtMs = now - 3600_000L)),
            bodies = mapOf("bench_press" to "가슴"),
            weights = mapOf("bench_press" to mapOf("가슴" to 1.0)),
            names = mapOf("bench_press" to "바벨 벤치프레스"),
            nowMs = now,
        )
        compose.setContent {
            Column(Modifier.fillMaxSize().background(KColors.Bg).padding(horizontal = 16.dp)) {
                StatsFatigue(ui)
            }
        }
        compose.waitForIdle()
        val nowButton = compose.onNode(hasText("지금") and hasClickAction()).assertIsDisplayed()
        val bounds = nowButton.getUnclippedBoundsInRoot()
        assertTrue("now button width >= 48dp, was ${bounds.right - bounds.left}", (bounds.right - bounds.left) >= 47.5.dp)
        assertTrue("now button height >= 48dp, was ${bounds.bottom - bounds.top}", (bounds.bottom - bounds.top) >= 47.5.dp)
        assertNotClipped(compose.onNodeWithText("4일 전", useUnmergedTree = true), "tick -4d")
        assertNotClipped(compose.onNodeWithText("4일 뒤", useUnmergedTree = true), "tick +4d")
    }

    /** Issue 5: Settings notes & theme label (280/320dp) and record card subtitle (280dp) wrap between words. */
    @Test
    @Config(qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
    fun settingsAndRecordSubtitlesWrapBetweenWordsOnNarrowWidths() {
        var mode by androidx.compose.runtime.mutableStateOf(0)
        compose.setContent {
            val size = when (mode) {
                0 -> DpSize(280.dp, 653.dp)
                1 -> DpSize(320.dp, 640.dp)
                else -> DpSize(280.dp, 653.dp)
            }
            Box(Modifier.requiredSize(size).background(KColors.Bg)) {
                when (mode) {
                    0, 1 -> SettingsScreen(SettingsActions({}), version = "0.2.66")
                    else -> RecordsScreen(
                        listOf(WorkoutRecord("2026-12-05", "등·이두", 68, 22, 7840.0)),
                        YearMonth.of(2026, 12), null, RecordsActions({}, {}, {}),
                    )
                }
            }
        }
        compose.waitForIdle()
        assertNoKoreanMidWordBreak(compose.onNodeWithText("화면 테마", useUnmergedTree = true), "theme label 280dp")
        mode = 1
        compose.waitForIdle()
        assertNoKoreanMidWordBreak(
            compose.onNodeWithText("운동 결과에 맞춰 다음 목표 자동 입력", useUnmergedTree = true),
            "progression hint 320dp",
        )
        mode = 2
        compose.waitForIdle()
        assertNoKoreanMidWordBreak(
            compose.onNodeWithText("68분 · 22세트", useUnmergedTree = true),
            "record subtitle 280dp",
        )
    }
}
