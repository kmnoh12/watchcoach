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
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class ActiveSetRowTest {
    @get:Rule val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private val detailed = mutableListOf<String>()

    private fun show(
        resting: Boolean,
        preview: Boolean = false,
        sets: List<SetUi> = listOf(
            SetUi(1, "1", "50", 10, true, false, "", 60, false),
            SetUi(2, "2", "55", 10, false, false, "", 60, false),
            SetUi(3, "3", "55", 8, false, false, "", 60, false),
        ),
        fontScale: Float = 1f,
        paused: Boolean = false,
        reps: Int = 7,
    ) {
        val now = System.currentTimeMillis()
        val model = WorkoutUiModel("등 루틴", preview, paused, now, 0, if (paused) now else 0, 0,
            listOf(ExerciseUi("lat_pulldown", "랫풀다운", "등", true, 60, 28, 10, 1, 3, 1, sets, 500, 1500, null)),
            if (resting) now else 0, if (resting) now + 60_000 else 0, 0, if (resting) "다음: 랫풀다운 2세트 · 55kg × 10회" else null,
            restingSet = if (resting) 0 to 0 else null)
        val actions = java.lang.reflect.Proxy.newProxyInstance(WorkoutActions::class.java.classLoader,
            arrayOf(WorkoutActions::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.get(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "NoActions"
                else -> { calls += method.name; detailed += method.name + ":" + args.orEmpty().joinToString(","); null }
            }
        } as WorkoutActions
        compose.setContent {
            val context = LocalContext.current
            val live = LivePanelText.of(org.robolectric.RuntimeEnvironment.getApplication(), "WORKING_START_CONFIRMED", reps, 10, 112).copy(set = 0 to 1)
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                ActiveWorkoutScreen(model, actions, LiveLine("", "t").also { it.show(live) }, LiveLine(live.detail, "t")) { View(context) }
            }
        }
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
    }

    @Test
    fun onlyTheSetBeingWorkedOnIsTaller() {
        show(resting = false)
        compose.onNodeWithTag("setRow-2").assertHeightIsEqualTo(55.dp)
        compose.onNodeWithTag("setRow-1").assertHeightIsEqualTo(44.dp)
        compose.onNodeWithTag("setRow-3").assertHeightIsEqualTo(44.dp)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/active_set.png")
    }

    /** Counts set 2, ticks it (by the watch, or by a tap) and starts its rest, with the clock held still. */
    private fun finishSetTwo(byHand: Boolean) {
        val now = System.currentTimeMillis()
        fun model(done: Boolean) = WorkoutUiModel("등 루틴", false, false, now, 0, 0, 0,
            listOf(ExerciseUi("lat_pulldown", "랫풀다운", "등", true, 60, 28, 10, if (done) 2 else 1, 3, if (done) 2 else 1, listOf(
                SetUi(1, "1", "50", 10, true, false, "", 60, false),
                SetUi(2, "2", "55", 10, done, false, "", 60, false),
                SetUi(3, "3", "55", 8, false, false, "", 60, false)), 500, 1500, null)),
            if (done) now else 0, if (done) now + 60_000 else 0, 0, null, restingSet = if (done) 0 to 1 else null, nextSet = if (done) 0 to 2 else null)
        var shown by mutableStateOf(model(false))
        val actions = java.lang.reflect.Proxy.newProxyInstance(WorkoutActions::class.java.classLoader,
            arrayOf(WorkoutActions::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.get(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "Actions"
                "onToggleSet" -> { shown = model(true); null }
                else -> null
            }
        } as WorkoutActions
        val live = LivePanelText.of(org.robolectric.RuntimeEnvironment.getApplication(), "WORKING_START_CONFIRMED", 7, 10, 112)
        val line = LiveLine("", "t").also { it.show(live.copy(set = 0 to 1)) }
        compose.setContent { val context = LocalContext.current; ActiveWorkoutScreen(shown, actions, line, LiveLine(live.detail, "t")) { View(context) } }
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText("자동", useUnmergedTree = true).assertExists()
        compose.mainClock.autoAdvance = false
        if (byHand) compose.onNodeWithContentDescription("2세트 완료").performClick() else compose.runOnUiThread { shown = model(true) }
    }

    @Test
    fun aSetTheWatchTickedKeepsItsAutoMarkForAMoment() {
        finishSetTwo(byHand = false)
        compose.mainClock.advanceTimeBy(800)
        compose.onNodeWithText("자동", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("setRow-2").assertHeightIsEqualTo(55.dp)
        compose.onNodeWithTag("setRow-3").assertHeightIsEqualTo(44.dp)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/auto_done_held.png")
        compose.mainClock.advanceTimeBy(1200)
        compose.onNodeWithText("자동", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("setRow-2").assertHeightIsEqualTo(44.dp)
        compose.onNodeWithTag("setRow-3").assertHeightIsEqualTo(55.dp)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/auto_done_after.png")
    }

    @Test
    fun aSetTickedByHandMovesOnAtOnce() {
        finishSetTwo(byHand = true)
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText("자동", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("setRow-2").assertHeightIsEqualTo(44.dp)
        compose.onNodeWithTag("setRow-3").assertHeightIsEqualTo(55.dp)
    }

    @Test
    fun everySetIsNormalDuringRest() {
        show(resting = true)
        compose.onNodeWithTag("setRow-1").assertHeightIsEqualTo(44.dp)
        compose.onNodeWithTag("setRow-2").assertHeightIsEqualTo(44.dp)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/active_set_rest.png")
    }

    @Test
    fun browsingARoutineHasNoActiveSet() {
        show(resting = false, preview = true)
        compose.onNodeWithTag("setRow-2").assertHeightIsEqualTo(44.dp)
    }

    @Test
    fun setsAreAddedRemovedAndCompletedWithoutAnEditMode() {
        show(resting = false)
        compose.onNodeWithText("세트 편집").assertDoesNotExist()
        compose.onNodeWithContentDescription("3세트 삭제").performScrollTo().performClick()
        compose.onNodeWithContentDescription("세트 추가").performClick()
        compose.onNodeWithContentDescription("1세트 메뉴").performClick()
        compose.onNodeWithContentDescription("2세트 완료").performClick()
        compose.onNodeWithText("남은 세트 완료").performClick()
        compose.runOnIdle {
            org.junit.Assert.assertEquals(listOf("onRemoveSet:0,2", "onAddSet:0", "onSetMenu:0,0", "onToggleSet:0,1", "onAllSetsDone:0"),
                detailed.filter { it.substringBefore(':') in setOf("onRemoveSet", "onAddSet", "onSetMenu", "onToggleSet", "onAllSetsDone") })
        }
    }

    @Test
    fun restSheetShowsNextTargetAndSkipsWithoutStopping() {
        show(resting = true)
        compose.onNodeWithText("휴식 중").performClick()
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText("다음: 랫풀다운 2세트 · 55kg × 10회").assertIsDisplayed()
        // The panel covers the bar, which has a button of the same name.
        compose.onAllNodesWithText("휴식 건너뛰기").onLast().performScrollTo().performClick()
        compose.runOnIdle {
            org.junit.Assert.assertTrue("onSkipRest" in calls)
            org.junit.Assert.assertFalse("onStop" in calls)
        }
    }

    @Test
    fun setRestRowHasFingerFriendlyTouchTargetAndDoesNotOverlapSetRows() {
        val sets = listOf(
            SetUi(1, "1", "50", 10, true, false, "", 120, true, insight = "속도 일정"),
            SetUi(2, "2", "55", 10, false, false, "", 90, true),
            SetUi(3, "3", "55", 8, false, false, "", 60, false),
        )
        show(resting = false, sets = sets)
        val row1 = compose.onNodeWithTag("setRow-1").performScrollTo().getUnclippedBoundsInRoot()
        val rest1 = compose.onNodeWithTag("setRestRow-1").performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
        val row2 = compose.onNodeWithTag("setRow-2").performScrollTo().getUnclippedBoundsInRoot()
        val rest2 = compose.onNodeWithTag("setRestRow-2").performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()

        assertTrue("setRestRow-1 height should be >= 40dp, was ${rest1.bottom - rest1.top}", (rest1.bottom - rest1.top).value >= 39.9f)
        assertTrue("setRestRow-2 height should be >= 40dp, was ${rest2.bottom - rest2.top}", (rest2.bottom - rest2.top).value >= 39.9f)
        assertTrue("setRestRow-1 must sit cleanly between setRow-1 and setRow-2: $row1 $rest1 $row2",
            rest1.top >= row1.bottom - 0.5.dp && rest1.bottom <= row2.top + 0.5.dp)
        // Insight with blank grip must not leave a stray leading middot.
        compose.onNodeWithText("속도 일정", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(" · 속도 일정", useUnmergedTree = true).assertDoesNotExist()

        compose.onNodeWithTag("setRestRow-1").performClick()
        compose.onNodeWithContentDescription("2세트 완료").performClick()
        compose.runOnIdle {
            assertEquals(listOf("onSetRest:0,0", "onToggleSet:0,1"),
                detailed.filter { it.substringBefore(':') in setOf("onSetRest", "onToggleSet") })
        }
    }

    @Test
    fun setRestRowStaysReadableAtLargeFontAndInLightTheme() {
        val previous = KTheme.palette
        KTheme.palette = KPalette.Light
        try {
            val sets = listOf(
                SetUi(1, "1", "50", 10, true, false, "와이드", 120, true, insight = "속도 일정"),
                SetUi(2, "2", "55", 10, false, false, "", 60, false),
            )
            show(resting = false, sets = sets, fontScale = 1.5f)
            val restNode = compose.onNodeWithTag("setRestRow-1").performScrollTo().assertIsDisplayed()
            val restBox = restNode.getUnclippedBoundsInRoot()
            assertTrue("large font setRestRow height >= 40dp: $restBox", (restBox.bottom - restBox.top).value >= 39.9f)
            val badge = compose.onNodeWithText("120초 ⏱", useUnmergedTree = true)
            val layouts = mutableListOf<TextLayoutResult>()
            badge.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertFalse("rest badge clipped/ellipsized", layout.isLineEllipsized(0))
            assertTrue("rest badge height fits inside row", layout.getLineBottom(0) <= badge.fetchSemanticsNode().size.height + 1f)
        } finally {
            KTheme.palette = previous
        }
    }

    @Test
    fun pausedBeforeTheFirstRepReadsReadyLikeTheWatch() {
        show(resting = false, paused = true, reps = 0)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/paused_ready.png")
        compose.onNodeWithText("준비").assertExists()
        compose.onNodeWithText("2세트 준비", substring = true).assertExists()
        compose.onNodeWithText("자동 측정", substring = true).assertDoesNotExist()
        compose.onNodeWithText("/ 10", substring = true).assertDoesNotExist()
    }

    @Test
    fun pausedMidSetKeepsTheCount() {
        show(resting = false, paused = true, reps = 7)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/paused_mid_set.png")
        compose.onNodeWithText("일시정지").assertExists()
        assertTrue(compose.onAllNodesWithText("7", substring = true).fetchSemanticsNodes().isNotEmpty())
    }
}
