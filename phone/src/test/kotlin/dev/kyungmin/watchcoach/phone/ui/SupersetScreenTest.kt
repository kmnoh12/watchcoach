package dev.kyungmin.watchcoach.phone.ui

import android.graphics.BitmapFactory
import android.view.View
import android.widget.ImageView
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import org.junit.After
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The chain between two exercises, and the workout page that moves on by itself. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class SupersetScreenTest {
    @get:Rule val compose = createComposeRule()
    @After fun restorePalette() { KTheme.palette = KPalette.Dark }

    private val ids = listOf("chest_press", "seated_row", "machine_fly", "dumbbell_curl", "cable_pushdown")
    private fun definition(id: String) = WorkoutData.catalog.first { it.id == id }
    private fun picture(id: String): View = ImageView(RuntimeEnvironment.getApplication()).apply {
        setBackgroundColor(0xFF3A3A38.toInt())
        File("src/main/assets/previews/$id.webp").takeIf { it.isFile }?.let { setImageBitmap(BitmapFactory.decodeFile(it.path)) }
    }
    private fun shot(name: String) { compose.waitForIdle(); compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png") }

    private val opened = mutableListOf<Int>()

    private fun showList(exercises: MutableList<RoutineExercise>) {
        val rows = exercises.mapIndexed { i, item -> RoutineRowUi(i, item.exercise.name, "${item.exercise.muscles} · ${item.sets.size}세트", { picture(item.exercise.id) }) }
        compose.setContent {
            RoutineDetailScreen("상체 루틴", rows, "시작", KIcon.Play, false,
                RoutineDetailActions({}, { opened += it }, {}, {}, { from, to -> exercises.add(to, exercises.removeAt(from)) }, { exercises.repairSupersets() }, {}, {},
                    chains = { exercises.chainStates() }, toggleChain = { exercises.toggleSuperset(it) }), onRename = {})
        }
    }

    private fun enterSetup() {
        compose.onNodeWithContentDescription("운동 메뉴").performClick()
        compose.onNodeWithText("슈퍼세트 설정").assertIsDisplayed().performClick()
        compose.onNodeWithText("완료").assertIsDisplayed()
    }

    private fun tap(first: String, second: String, linked: Boolean) = compose.onNodeWithContentDescription(
        "${definition(first).name}, ${definition(second).name} ${if (linked) "묶음 풀기" else "묶기"}", useUnmergedTree = true)

    @Test fun oneTapLinksTheNextTapAddsAThirdAndTappingAgainUnlinks() {
        val exercises = ids.map { id -> RoutineExercise(definition(id), MutableList(3) { PlannedSet(20.0, 10) }) }.toMutableList()
        showList(exercises)
        tap(ids[0], ids[1], false).assertDoesNotExist()
        enterSetup()
        shot("superset_1_unlinked")
        // The chain sits across the border of two rows: both halves of it must take the tap, not the rows behind it.
        tap(ids[0], ids[1], false).performTouchInput { click(Offset(centerX, 2f)) }
        assertEquals(listOf(true, false, false, false), exercises.chainStates())
        shot("superset_2_linked")
        tap(ids[1], ids[2], false).performTouchInput { click(Offset(centerX, bottom - 2f)) }
        assertEquals(listOf(true, true, false, false), exercises.chainStates())
        shot("superset_3_three")
        compose.onNodeWithText("완료").performClick()
        tap(ids[0], ids[1], true).assertDoesNotExist()
        shot("superset_group_dark")
        compose.runOnIdle { KTheme.palette = KPalette.Light }
        shot("superset_group_light")
        compose.runOnIdle { KTheme.palette = KPalette.Dark }
        enterSetup()
        tap(ids[0], ids[1], true).performTouchInput { click() }
        assertEquals(listOf(false, true, false, false), exercises.chainStates())
        assertTrue("A tap on the chain must not open an exercise", opened.isEmpty())
        compose.onNodeWithText(definition(ids[3]).name).performTouchInput { click() }
        assertEquals(listOf(3), opened)
    }

    @Test fun setupMenuHasOneActionAndBackFinishesSetup() {
        val exercises = ids.map { id -> RoutineExercise(definition(id), MutableList(3) { PlannedSet(20.0, 10) }) }.toMutableList()
        showList(exercises)
        compose.onNodeWithContentDescription("운동 메뉴").performClick()
        compose.onNodeWithText("슈퍼세트 설정").assertIsDisplayed()
        compose.onNodeWithText("운동 중단").assertDoesNotExist()
        shot("superset_menu_dark")
        compose.runOnIdle { KTheme.palette = KPalette.Light }
        shot("superset_menu_light")
        compose.onNodeWithText("슈퍼세트 설정").performClick()
        shot("superset_setup_light")
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("상체 루틴").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertFalse("The setup button should not truncate the routine title", layouts.single().isLineEllipsized(0))
        tap(ids[0], ids[1], false).assertExists()
        compose.onNodeWithContentDescription("뒤로").performClick()
        tap(ids[0], ids[1], false).assertDoesNotExist()
        compose.onNodeWithContentDescription("운동 메뉴").assertExists()
        compose.runOnIdle { KTheme.palette = KPalette.Dark }
    }

    @Test fun holdingTheChainDoesNotLinkAndItsTargetIs48DpWide() {
        val exercises = ids.map { id -> RoutineExercise(definition(id), MutableList(3) { PlannedSet(20.0, 10) }) }.toMutableList()
        showList(exercises)
        enterSetup()
        tap(ids[0], ids[1], false).performTouchInput { longClick() }
        assertEquals(listOf(false, false, false, false), exercises.chainStates())
        assertTrue(opened.isEmpty())
        // The very sides of the 48 dp target.
        tap(ids[0], ids[1], false).performTouchInput { click(Offset(centerX - 23.dp.toPx(), centerY)) }
        assertEquals(listOf(true, false, false, false), exercises.chainStates())
        tap(ids[0], ids[1], true).performTouchInput { click(Offset(centerX + 23.dp.toPx(), centerY)) }
        assertEquals(listOf(false, false, false, false), exercises.chainStates())
    }

    @Test fun aRowWithNothingBelowHasNoChain() {
        showList(mutableListOf(RoutineExercise(definition(ids[0]), mutableListOf(PlannedSet(20.0, 10)))))
        enterSetup()
        compose.onAllNodesWithContentDescription("묶기", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun finishingASetMovesTheWorkoutToTheOtherExercise() {
        val app = RuntimeEnvironment.getApplication()
        val exercises = ids.take(3).mapIndexed { e, id -> List(3) { i ->
            PlannedSetSnapshot(e, id, i, if (e == 0) 10 else 12, if (e == 0) 50.0 else 45.0, false, exerciseName = definition(id).name, exerciseMuscles = definition(id).muscles,
                equipment = definition(id).equipment, restSeconds = 90, exerciseRestSeconds = 90, setId = "$id-$i", attemptId = "try-$id-$i",
                identityRequired = true, superset = "s1".takeIf { e < 2 })
        } }.flatten()
        val store = SessionStore(app); store.loadActive()
        check(store.saveActive(WorkoutSnapshot(sessionId = "phone-shot", routineId = "r", routineName = "상체 루틴", exerciseIndex = 0, setIndex = 0,
            plannedSets = exercises, performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
            paused = false, startedAtMs = System.currentTimeMillis() - 420_000, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = null, captureStates = emptyMap())))
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        val activity = controller.get()
        try {
            fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)!!
            fun call(name: String): Any? = MainActivity::class.java.declaredMethods.first { it.name == name && it.parameterCount == 1 }
                .apply { isAccessible = true }.invoke(activity, field("activeWorkout"))
            val actions = field("workoutActions") as WorkoutActions
            val model = mutableStateOf(call("buildWorkoutModel") as WorkoutUiModel)
            compose.mainClock.autoAdvance = false
            compose.setContent {
                ActiveWorkoutScreen(model.value, actions, LiveLine("워치 연결됨", "t"), LiveLine("", "t")) { picture(model.value.exercises[it].id) }
            }
            fun settle() = compose.mainClock.advanceTimeBy(1_500)
            settle(); compose.onRoot().captureRoboImage("build/outputs/roborazzi/superset_4_before_switch.png")
            compose.onNodeWithContentDescription("슈퍼세트", useUnmergedTree = true).assertExists()
            actions.onToggleSet(0, 0)
            call("showNextExerciseMidRest")
            compose.runOnUiThread { model.value = call("buildWorkoutModel") as WorkoutUiModel }
            settle(); compose.onRoot().captureRoboImage("build/outputs/roborazzi/superset_5_after_switch.png")
            assertEquals(1, model.value.exerciseIndex)
            assertEquals(10, model.value.supersetRestSeconds)
        } finally { controller.destroy() }
    }
}
