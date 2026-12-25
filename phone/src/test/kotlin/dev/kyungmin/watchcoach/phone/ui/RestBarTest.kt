package dev.kyungmin.watchcoach.phone.ui

import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The bottom bar while a rest runs or is paused: named buttons in two rows. Outside a rest it is the old single row. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class RestBarTest {
    @get:Rule val compose = createComposeRule()
    private val calls = mutableListOf<String>()
    private val actions = java.lang.reflect.Proxy.newProxyInstance(
        WorkoutActions::class.java.classLoader, arrayOf(WorkoutActions::class.java),
    ) { proxy, method, args ->
        when (method.name) {
            "equals" -> proxy === args?.get(0)
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "NoActions"
            "onEditFinished" -> true
            else -> { calls += method.name + ":" + args.orEmpty().joinToString(","); null }
        }
    } as WorkoutActions

    private enum class Phase { WORKING, WORKING_PAUSED, RESTING, PAUSED, COUNTDOWN, COUNTDOWN_PAUSED }
    private var phase by mutableStateOf(Phase.RESTING)

    private fun model(): WorkoutUiModel {
        val now = System.currentTimeMillis()
        val started = phase == Phase.COUNTDOWN || phase == Phase.COUNTDOWN_PAUSED
        val sets = listOf(true, true, false, false).mapIndexed { i, done ->
            SetUi(i, "${i + 1}", if (i == 0) "50" else "55", if (i == 3) 8 else 10, done && !started, false, "", 90, false, null, "50×10")
        }
        val exercise = ExerciseUi("lat_pull_down", "랫풀다운", "등, 이두", true, 90, 38, if (started) 0 else 20, if (started) 0 else 2, 4,
            if (started) 0 else 2, sets, if (started) 0 else 1050, 2100, HistoryUi("지난번 45×10 · 50×10 · 50×9", 1840, null, null, false))
        val running = phase == Phase.RESTING || phase == Phase.COUNTDOWN
        val pausedRest = phase == Phase.PAUSED || phase == Phase.COUNTDOWN_PAUSED
        val paused = pausedRest || phase == Phase.WORKING_PAUSED
        val left = if (started) 8_000L else 70_000L
        return WorkoutUiModel("등·이두", false, paused, now - 21 * 60_000L, 0L, if (paused) now else 0L, 0, listOf(exercise),
            if (running) now - 20_000L else 0L, if (running) now + left else 0L, if (pausedRest) left else 0L, null,
            restingSet = if (phase == Phase.RESTING || phase == Phase.PAUSED) 0 to 1 else null, preparing = started)
    }

    private fun show(at: Phase, fontScale: Float = 1f) {
        phase = at
        compose.setContent {
            val context = LocalContext.current
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                ActiveWorkoutScreen(model(), actions, LiveLine("Watch8 연결됨", "t"), LiveLine("", "t")) { View(context) }
            }
        }
        compose.waitForIdle()
    }
    private fun shot(name: String) = compose.onRoot().captureRoboImage("build/outputs/roborazzi/restbar-$name.png")
    private fun button(name: String) = compose.onNode(hasContentDescription(name) and hasClickAction())

    private fun assertRestButtonsFit(vararg names: String, minHeightDp: Float = 47.9f) {
        val screen = compose.onRoot().getBoundsInRoot()
        val boxes = names.map { name ->
            val box = button(name).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("$name $box", box.left >= screen.left && box.right <= screen.right && box.bottom <= screen.bottom)
            assertTrue("$name is tall enough for a finger: $box", (box.bottom - box.top).value >= minHeightDp)
            name to box
        }
        boxes.forEachIndexed { i, (name, a) -> boxes.drop(i + 1).forEach { (other, b) ->
            assertTrue("$name overlaps $other", a.right <= b.left || b.right <= a.left || a.bottom <= b.top || b.bottom <= a.top)
        } }
    }
    private fun assertWhole(text: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        val node = compose.onNodeWithText(text, useUnmergedTree = true)
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single(); val box = node.fetchSemanticsNode().size
        assertEquals(text, text.length, layout.getLineEnd(layout.lineCount - 1))
        assertTrue("$text needs ${layout.size} in $box", layout.getLineBottom(layout.lineCount - 1) <= box.height + 1f &&
            (0 until layout.lineCount).all { layout.getLineRight(it) - layout.getLineLeft(it) <= box.width + 1f })
    }

    @Test fun aRunningRestNamesEveryButtonAndSendsTheSameCommands() {
        show(Phase.RESTING); shot("resting")
        compose.onNodeWithText("휴식 중").assertIsDisplayed()
        assertRestButtonsFit("10초 줄이기", "10초 늘리기", "일시정지", "휴식 건너뛰기")
        button("10초 줄이기").performClick(); button("10초 늘리기").performClick()
        button("일시정지").performClick(); button("휴식 건너뛰기").performClick()
        assertEquals(listOf("onAdjustRest:-10", "onAdjustRest:10", "onTogglePause:", "onSkipRest:"), calls)
    }

    @Test fun aPausedRestContinuesOrSkipsAndNeverEndsTheWorkout() {
        show(Phase.PAUSED); shot("paused")
        compose.onNodeWithText("휴식 · 일시정지").assertIsDisplayed()
        button("일시정지").assertDoesNotExist()
        button("계속").performClick(); button("휴식 건너뛰기").performClick()
        assertEquals(listOf("onTogglePause:", "onSkipRest:"), calls)
    }

    @Test fun theStartCountdownKeepsItsOwnName() {
        show(Phase.COUNTDOWN); shot("countdown")
        compose.onNodeWithText("시작 준비").assertIsDisplayed()
        compose.onNodeWithText("휴식 중").assertDoesNotExist()
        assertRestButtonsFit("10초 줄이기", "10초 늘리기", "일시정지", "준비 건너뛰기")
        compose.runOnIdle { phase = Phase.COUNTDOWN_PAUSED }
        compose.onNodeWithText("시작 준비 · 일시정지").assertIsDisplayed()
        button("계속").assertIsDisplayed()
    }

    @Test fun outsideARestTheBarSeparatesRestControlsAndLeavesStopInTopMenu() {
        show(Phase.WORKING)
        compose.onNodeWithText("세트 후 휴식").assertIsDisplayed()
        assertRestButtonsFit("10초 줄이기", "10초 늘리기", "일시정지")
        button("정지").assertDoesNotExist()
        compose.onNodeWithText("휴식 건너뛰기").assertDoesNotExist()
        button("10초 줄이기").performClick()
        button("10초 늘리기").performClick()
        button("일시정지").performClick()
        compose.onNodeWithContentDescription("운동 메뉴").performClick()
        assertEquals(listOf("onAdjustRest:-10", "onAdjustRest:10", "onTogglePause:", "onMenu:"), calls)
        assertFalse(calls.any { it.startsWith("onStop:") })

        calls.clear()
        compose.runOnIdle { phase = Phase.WORKING_PAUSED }
        button("정지").assertDoesNotExist()
        button("계속").assertIsDisplayed().performClick()
        assertEquals(listOf("onTogglePause:"), calls)

        compose.runOnIdle { phase = Phase.RESTING }
        button("휴식 건너뛰기").assertIsDisplayed()
        button("정지").assertDoesNotExist()
    }

    @Test fun expandedRestPanelKeepsContinueAndSkipWhilePaused() {
        show(Phase.PAUSED)
        compose.onNodeWithContentDescription("휴식 펼치기").performClick()
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        compose.onAllNodesWithText("휴식 · 일시정지").onLast().assertIsDisplayed()
        compose.onAllNodesWithText("계속").onLast().performScrollTo().performClick()
        compose.onAllNodesWithText("휴식 건너뛰기").onLast().performScrollTo().performClick()
        assertEquals(listOf("onTogglePause:", "onSkipRest:"), calls)
        assertFalse(calls.any { it.startsWith("onStop:") })
    }

    @Test @Config(qualifiers = "ko-rKR-w800dp-h360dp-land-xxhdpi")
    fun landscapeExpandedRestPanelKeepsSkipWhilePaused() {
        show(Phase.PAUSED)
        compose.onNodeWithContentDescription("휴식 펼치기").performClick()
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        compose.onAllNodes(hasContentDescription("계속") and hasClickAction()).onLast().performClick()
        compose.onAllNodes(hasContentDescription("휴식 건너뛰기") and hasClickAction()).onLast().performClick()
        assertEquals(listOf("onTogglePause:", "onSkipRest:"), calls)
        assertFalse(calls.any { it.startsWith("onStop:") })
    }

    @Test fun idleRestBarFitsInLightThemeWithoutStopButton() {
        val previous = KTheme.palette
        KTheme.palette = KPalette.Light
        try {
            show(Phase.WORKING)
            assertRestButtonsFit("10초 줄이기", "10초 늘리기", "일시정지")
            button("정지").assertDoesNotExist()
        } finally {
            KTheme.palette = previous
        }
    }

    private fun lastLineScrollsClearOfTheBar() {
        val line = compose.onNodeWithText("지난번 45×10", substring = true).performScrollTo().getUnclippedBoundsInRoot()
        val handle = compose.onNodeWithContentDescription("휴식 펼치기").getUnclippedBoundsInRoot()
        assertTrue("$line $handle", line.bottom <= handle.top)
    }

    private fun narrow(name: String, fontScale: Float) {
        show(Phase.PAUSED, fontScale)
        assertRestButtonsFit("10초 줄이기", "10초 늘리기", "계속", "휴식 건너뛰기")
        listOf("휴식 · 일시정지", "−10초", "+10초", "계속", "휴식 건너뛰기").forEach(::assertWhole)
        shot(name)
        compose.runOnIdle { phase = Phase.RESTING }
        assertRestButtonsFit("10초 줄이기", "10초 늘리기", "일시정지", "휴식 건너뛰기")
        listOf("휴식 중", "일시정지", "휴식 건너뛰기").forEach(::assertWhole)
        compose.runOnIdle { phase = Phase.WORKING }
        assertRestButtonsFit("10초 줄이기", "10초 늘리기", "일시정지", minHeightDp = 43.9f)
        button("정지").assertDoesNotExist()
        lastLineScrollsClearOfTheBar()
    }
    @Test fun normalPhone() = narrow("360", 1f)
    @Test @Config(qualifiers = "ko-rKR-w320dp-h640dp-xxhdpi") fun narrowPhone() = narrow("320", 1f)
    @Test @Config(qualifiers = "ko-rKR-w280dp-h653dp-xxhdpi") fun coverScreen() = narrow("280", 1f)
    @Test fun largeFont() = narrow("font15", 1.5f)
    @Test @Config(qualifiers = "ko-rKR-w320dp-h640dp-xxhdpi") fun narrowPhoneWithTheLargestFont() = narrow("320-font2", 2f)

    @Test @Config(qualifiers = "ko-rKR-w800dp-h360dp-land-xxhdpi") fun aPhoneOnItsSideKeepsOneRow() {
        show(Phase.RESTING); shot("land")
        assertRestButtonsFit("10초 줄이기", "10초 늘리기", "일시정지", "휴식 건너뛰기")
        val tops = listOf("10초 줄이기", "일시정지", "휴식 건너뛰기").map { button(it).getUnclippedBoundsInRoot().top.value }
        assertEquals(tops.min(), tops.max(), 1f)
        button("휴식 건너뛰기").performClick()
        assertEquals(listOf("onSkipRest:"), calls)
    }
}
