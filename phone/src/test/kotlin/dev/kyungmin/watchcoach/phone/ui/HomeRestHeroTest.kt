package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import dev.kyungmin.watchcoach.phone.WorkoutData
import dev.kyungmin.watchcoach.phone.WorkoutRoutine
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class HomeRestHeroTest {
    @get:Rule val compose = createComposeRule()

    private val routine = WorkoutData.defaultRoutines().first()
    private val row = RoutineRowUi2(routine, 6)
    private val opened = mutableListOf<WorkoutRoutine>()
    private val started = mutableListOf<WorkoutRoutine>()

    private fun show(running: RunningUi? = null) {
        compose.setContent {
            HomeScreen(HomeUi(emptyList(), 0, listOf(row), row), running,
                HomeActions({ opened += it }, {}, {}, {}, {}, {}, {}, {}, { started += it }))
        }
    }

    @Test fun heroPlayStartsTheSameRoutineAsTheRowWithoutOpeningTheList() {
        show()
        val buttons = compose.onAllNodesWithContentDescription("${routine.name} 시작").assertCountEquals(2)
        buttons[0].assertIsDisplayed().assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
        buttons[0].performTouchInput { click() }
        assertEquals(listOf(routine), started)
        assertEquals(emptyList<WorkoutRoutine>(), opened)
        buttons[1].performTouchInput { click() }
        assertEquals(listOf(routine, routine), started)
        assertEquals(emptyList<WorkoutRoutine>(), opened)
    }

    @Test fun heroCardOpensTheListAndTheHeaderHasNoSortingLabel() {
        show()
        compose.onNodeWithText("내 루틴").assertIsDisplayed()
        compose.onNodeWithText("최근").assertDoesNotExist()
        compose.onNodeWithText("일째 쉬는 루틴", useUnmergedTree = true).performTouchInput { click() }
        assertEquals(listOf(routine), opened)
        assertEquals(emptyList<WorkoutRoutine>(), started)
    }

    @Test fun noPlayWhileRunningButTheCardStillOpensTheList() {
        show(RunningUi(routine.name, "운동 중", false) { 30L })
        compose.onAllNodesWithContentDescription("${routine.name} 시작").assertCountEquals(0)
        compose.onNodeWithText("일째 쉬는 루틴", useUnmergedTree = true).performTouchInput { click() }
        assertEquals(listOf(routine), opened)
        assertEquals(emptyList<WorkoutRoutine>(), started)
    }
}
