package dev.kyungmin.watchcoach.phone.ui

import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The small position dots under the routine name are buttons: each one opens its exercise. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class ExerciseDotsTest {
    @get:Rule val compose = createComposeRule()
    private val settled = mutableListOf<Int>()

    private fun show(count: Int = 7, change: (WorkoutUiModel) -> WorkoutUiModel = { it }) {
        val exercises = (1..count).map { n ->
            ExerciseUi("e$n", "운동$n", "등", true, 90, 40, 0, 0, 4, 0,
                (1..4).map { SetUi(it, "$it", "50", 10, false, false, "", 90, false, null, "45×10") }, 0, 2000, null)
        }
        var model by mutableStateOf(change(WorkoutUiModel("등·이두", false, false, System.currentTimeMillis() - 60_000, 0L, 0L, 0,
            exercises, 0L, 0L, 0L, null)))
        val actions = java.lang.reflect.Proxy.newProxyInstance(
            WorkoutActions::class.java.classLoader, arrayOf(WorkoutActions::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.get(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "Actions"
                "onEditFinished" -> true
                "onPageSettled" -> { settled += args!![0] as Int; model = model.copy(exerciseIndex = args[0] as Int); null }
                else -> null
            }
        } as WorkoutActions
        compose.setContent {
            val context = LocalContext.current
            ActiveWorkoutScreen(model, actions, LiveLine("Watch8 연결됨", "t"), LiveLine("", "t")) { View(context) }
        }
    }
    private fun dot(n: Int) = compose.onNodeWithContentDescription("${n}번째 운동 운동$n")

    @Test fun aTapGoesStraightToThatExerciseAndBack() {
        show()
        dot(1).assertIsSelected()
        dot(5).performClick(); compose.waitForIdle()
        assertEquals(listOf(4), settled)
        dot(5).assertIsSelected(); dot(1).assertIsNotSelected()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/exercise-dots.png")
        dot(2).performClick(); compose.waitForIdle()
        assertEquals(listOf(4, 1), settled)
    }

    @Test fun aRunningSetKeepsItsScreen() {
        show { it.copy(setClockEndAtMs = System.currentTimeMillis() + 60_000) }
        dot(3).performClick(); compose.mainClock.advanceTimeBy(2_000)
        assertTrue(settled.isEmpty())
        dot(1).assertIsSelected()
    }

    @Test fun anOpenKeypadClosesOnTheWay() {
        show()
        compose.onAllNodesWithTag("setRow-1").onFirst().performScrollTo().performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 0.45f, height / 2f)) }
        compose.onNodeWithTag("setValueHero").assertExists()
        dot(3).performClick(); compose.waitForIdle()
        compose.onNodeWithTag("setValueHero").assertDoesNotExist()
        assertEquals(listOf(2), settled)
    }

    @Test fun theDotsStayCloseTogetherWithNoDeadSpaceBetweenThem() {
        show()
        val a = dot(4).getBoundsInRoot(); val b = dot(5).getBoundsInRoot()
        assertEquals(a.right.value, b.left.value, 0.5f)
        assertEquals(13f, (b.left - a.left).value, 0.5f)
        assertTrue("$a", a.bottom - a.top >= 24.dp)
    }

    @Test @Config(qualifiers = "ko-rKR-w320dp-h640dp-xxhdpi") fun twelveExercisesStillFitASmallPhone() {
        show(12)
        dot(12).performClick(); compose.waitForIdle()
        assertEquals(listOf(11), settled)
        assertTrue(dot(12).getBoundsInRoot().right <= compose.onNodeWithContentDescription("운동 메뉴").getBoundsInRoot().left)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/exercise-dots-320.png")
    }
}
