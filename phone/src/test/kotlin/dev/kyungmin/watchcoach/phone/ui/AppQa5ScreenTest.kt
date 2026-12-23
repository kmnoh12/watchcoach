package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.core.ProgressionSettings
import dev.kyungmin.watchcoach.phone.EMPTY_ROUTINE_MUSCLES
import dev.kyungmin.watchcoach.phone.PlannedSet
import dev.kyungmin.watchcoach.phone.RoutineExercise
import dev.kyungmin.watchcoach.phone.WorkoutData
import dev.kyungmin.watchcoach.phone.WorkoutRoutine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** docs/APP_QA5_20261201.md: home with a new routine and very long names, settings that fail to save, the rename dialog. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class AppQa5ScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val longName = "아주아주긴루틴이름입니다".repeat(6)

    private fun home(): Pair<HomeUi, String> {
        val starter = WorkoutData.defaultRoutines()
        val custom = WorkoutRoutine("custom_1", longName, EMPTY_ROUTINE_MUSCLES, "기록 없음", mutableListOf(
            RoutineExercise(WorkoutData.catalog.first { it.id == "dumbbell_curl" }, mutableListOf(PlannedSet(10.0, 10))),
            RoutineExercise(WorkoutData.catalog.first { it.id == "leg_press" }, mutableListOf(PlannedSet(100.0, 10))),
        ))
        val rows = (starter + custom).mapIndexed { i, r -> RoutineRowUi2(r, if (i == 0) null else i * 3) }
        val week = listOf("월", "화", "수", "목", "금", "토", "일").map { WeekDayUi(it, null, false, false) }
        return HomeUi(week, 0, rows, rows.last()) to "${custom.exercises[0].exercise.bodyCategory}, ${custom.exercises[1].exercise.bodyCategory} · 2종목"
    }

    // QA5-02 on screen, and QA5-06: a very long routine name keeps its row menu on screen and the row bounded.
    @Test fun homeShowsANewRoutinesBodyPartsAndKeepsLongNamesInTheirRow() {
        val (ui, line) = home()
        compose.setContent { HomeScreen(ui, null, HomeActions({}, {}, {}, {}, {}, {}, {}, {}, {})) }
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/qa5/home_long_name.png")
        assertTrue(compose.onAllNodesWithText(line).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithText(EMPTY_ROUTINE_MUSCLES, substring = true).fetchSemanticsNodes().isEmpty())
        val width = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
        compose.onAllNodesWithText(longName, useUnmergedTree = true).fetchSemanticsNodes().also { assertEquals(2, it.size) }.forEach { node ->
            assertTrue("a long name stays inside the screen", node.boundsInRoot.right <= width + 0.5f)
            // Two lines at most: 15sp/19sp lines at xxhdpi are well under 70px each.
            assertTrue("a long name wraps to at most two lines, was ${node.boundsInRoot.height}px", node.boundsInRoot.height < 2.2f * 19 * 3 * 1.4f)
        }
        compose.onNodeWithContentDescription("$longName 메뉴").assertIsDisplayed()
        assertEquals(emptyList<String>(), unlabeled())
    }

    private fun unlabeled(): List<String> {
        val out = mutableListOf<String>()
        fun walk(node: SemanticsNode) {
            val c = node.config
            if (c.getOrNull(SemanticsActions.OnClick) != null) {
                val text = c.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }.orEmpty()
                val desc = c.getOrNull(SemanticsProperties.ContentDescription)?.joinToString().orEmpty()
                if (text.isBlank() && desc.isBlank() && c.getOrNull(SemanticsActions.OnClick)?.label.isNullOrBlank())
                    out += "#${node.id} ${node.boundsInRoot}"
            }
            node.children.forEach(::walk)
        }
        walk(compose.onRoot().fetchSemanticsNode())
        return out
    }

    // QA5-05: a switch whose save failed still showed the new position (the auto-finish one did not even say it failed).
    @Test fun aSettingThatCouldNotBeSavedKeepsItsShownPosition() {
        val asked = mutableListOf<String>()
        compose.setContent {
            SettingsScreen(SettingsActions(back = {}), ProgressionSettings(),
                oneArmOnly = false, onOneArmOnlyChange = { asked += "oneArm"; false },
                manualAutoFinish = true, onManualAutoFinishChange = { asked += "autoFinish"; false },
                onProgressionChange = { asked += "progression"; false })
        }
        compose.onNodeWithContentDescription("점진적 과부하 사용").performClick().assertIsOn()
        compose.onNodeWithText("목표 횟수를 다 채운 날이 2번 이어지면 무게를 올립니다.").assertExists()
        compose.onNodeWithContentDescription("원암 운동 한 손만 하기").performScrollTo().performClick().assertIsOff()
        compose.onNodeWithContentDescription("수동 운동 자동 종료").performScrollTo().performClick().assertIsOn()
        assertEquals(listOf("progression", "oneArm", "autoFinish"), asked)
    }

    // QA5-07: the rename dialog's button said "추가" (add).
    @Test fun renameDialogConfirmsWithSave() {
        var submitted: String? = null
        compose.setContent {
            Column {
                InputDialog("루틴 이름 수정", "루틴 이름", {}, initial = "등·이두", confirm = "저장") { submitted = it }
            }
        }
        compose.onAllNodesWithText("추가").assertCountEquals(0)
        compose.onNodeWithText("저장").performClick()
        assertEquals("등·이두", submitted)
    }
}
