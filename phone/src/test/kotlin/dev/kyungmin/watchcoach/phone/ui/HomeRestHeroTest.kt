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
        buttons[0].assertIsDisplayed().assertWidthIsAtLeast(108.dp).assertHeightIsAtLeast(48.dp)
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
        compose.onNodeWithText("6일째 쉬는 루틴", useUnmergedTree = true).performTouchInput { click() }
        assertEquals(listOf(routine), opened)
        assertEquals(emptyList<WorkoutRoutine>(), started)
    }

    @Test fun whileRunningGoingBackComesFirstAndNothingElseStarts() {
        var returned = 0
        compose.setContent {
            HomeScreen(HomeUi(emptyList(), 0, listOf(row), row),
                RunningUi(routine.name, "운동 중", false, RunningNow("랫풀다운", 3, 1, 7)) { 760L },
                HomeActions({ opened += it }, {}, {}, {}, { returned++ }, {}, {}, {}, { started += it }))
        }
        compose.onAllNodesWithContentDescription("${routine.name} 시작").assertCountEquals(0)
        compose.onNodeWithText("진행 중 · 12:40", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("랫풀다운 · 3세트 · 1/7종목", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("계속 운동 ${routine.name}").performTouchInput { click() }
        assertEquals(1, returned)
        assertEquals(emptyList<WorkoutRoutine>(), started)
    }

    @Test fun beforeAnyRoutineWasTrainedFreeWorkoutLeads() {
        var free = 0
        compose.setContent {
            HomeScreen(HomeUi(emptyList(), 0, emptyList(), null), null,
                HomeActions({}, {}, { free++ }, {}, {}, {}, {}, {}, {}), watch = false)
        }
        compose.onAllNodesWithText("자유운동").assertCountEquals(1)
        compose.onNodeWithText("자유운동").performClick()
        compose.onNodeWithContentDescription("워치 연결 안 됨").assertIsDisplayed()
        assertEquals(1, free)
    }

    @Test fun routineDoneTodayShowsTodayInsteadOfZeroDaysAgo() {
        val todayRow = RoutineRowUi2(routine, 0)
        compose.setContent {
            HomeScreen(HomeUi(emptyList(), 1, listOf(todayRow), null), null,
                HomeActions({}, {}, {}, {}, {}, {}, {}, {}, {}), watch = false)
        }
        compose.onNodeWithText("오늘").assertIsDisplayed()
        compose.onNodeWithText("일 전").assertDoesNotExist()
        compose.onNodeWithText("0일째 쉬는 루틴").assertDoesNotExist()
    }
}
