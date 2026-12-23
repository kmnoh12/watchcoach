package dev.kyungmin.watchcoach.phone.ui

import android.view.View
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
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

    private fun show(resting: Boolean, preview: Boolean = false) {
        val now = System.currentTimeMillis()
        val sets = listOf(
            SetUi(1, "1", "50", 10, true, false, "", 60, false),
            SetUi(2, "2", "55", 10, false, false, "", 60, false),
            SetUi(3, "3", "55", 8, false, false, "", 60, false),
        )
        val model = WorkoutUiModel("등 루틴", preview, false, now, 0, 0, 0,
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
            val live = LivePanelText.of(org.robolectric.RuntimeEnvironment.getApplication(), "WORKING_START_CONFIRMED", 7, 10, 112)
            ActiveWorkoutScreen(model, actions, LiveLine("", "t").also { it.show(live) }, LiveLine(live.detail, "t")) { View(context) }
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
}
