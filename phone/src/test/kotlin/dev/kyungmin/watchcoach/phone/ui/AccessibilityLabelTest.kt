package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import dev.kyungmin.watchcoach.phone.WorkoutData
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class AccessibilityLabelTest {
    @get:Rule
    val compose = createComposeRule()

    private fun unlabeled(): List<String> {
        val out = mutableListOf<String>()
        fun walk(node: SemanticsNode) {
            val c = node.config
            if (c.getOrNull(SemanticsActions.OnClick) != null) {
                val text = c.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }.orEmpty()
                val desc = c.getOrNull(SemanticsProperties.ContentDescription)?.joinToString().orEmpty()
                val label = c.getOrNull(SemanticsActions.OnClick)?.label.orEmpty()
                if (text.isBlank() && desc.isBlank() && label.isBlank()) out += "#${node.id} ${node.boundsInRoot} tag=${c.getOrNull(SemanticsProperties.TestTag)}"
            }
            node.children.forEach(::walk)
        }
        walk(compose.onRoot().fetchSemanticsNode())
        return out
    }

    /** QA2-04: every tappable control on the routine and workout screens has a spoken name for TalkBack. */
    @Test fun routineScreenControlsHaveSpokenNames() {
        val routine = WorkoutData.defaultRoutines().first()
        val rows = routine.exercises.mapIndexed { i, it -> RoutineRowUi(i, it.exercise.name, "sub", thumbnail = { android.view.View(org.robolectric.RuntimeEnvironment.getApplication()) }) }
        compose.setContent {
            Box {
                RoutineDetailScreen(routine.name, rows, "시작", KIcon.Play, false,
                    RoutineDetailActions({}, {}, {}, {}, { _, _ -> }, {}, {}, {}), onRename = {})
                FloatingTabBar(0, true) {}
            }
        }
        assertEquals(emptyList<String>(), unlabeled())
    }

    @Test fun workoutScreenControlsHaveSpokenNames() {
        val now = System.currentTimeMillis()
        val sets = listOf(
            SetUi(1, "1", "10", 8, true, false, "", 60, false),
            SetUi(2, "2", "10", 8, false, false, "", 60, false),
        )
        val model = WorkoutUiModel("팔 루틴", false, false, now, 0, 0, 0,
            listOf(ExerciseUi("dumbbell_curl", "덤벨 컬", "이두", true, 60, 16, 0, 1, 2, 1, sets, 0, 160, null)),
            0, 0, 0, null)
        val actions = java.lang.reflect.Proxy.newProxyInstance(WorkoutActions::class.java.classLoader,
            arrayOf(WorkoutActions::class.java)) { proxy, method, args ->
            when (method.name) { "equals" -> proxy === args?.get(0); "hashCode" -> 1; "toString" -> "x"; "onEditFinished" -> true; else -> null }
        } as WorkoutActions
        compose.setContent {
            val context = androidx.compose.ui.platform.LocalContext.current
            ActiveWorkoutScreen(model, actions, LiveLine("워치 연결됨", "title"), LiveLine("", "telemetry")) { android.view.View(context) }
        }
        assertEquals(emptyList<String>(), unlabeled())
    }

    @Test fun restBarAndSetRestRowHaveSpokenNames() {
        val now = System.currentTimeMillis()
        val sets = listOf(
            SetUi(1, "1", "10", 8, true, false, "", 120, true),
            SetUi(2, "2", "10", 8, false, false, "", 60, false),
        )
        val model = WorkoutUiModel("팔 루틴", false, true, now, 0, now, 0,
            listOf(ExerciseUi("dumbbell_curl", "덤벨 컬", "이두", true, 60, 16, 8, 1, 2, 1, sets, 80, 160, null)),
            0, 0, 45_000L, null, restingSet = 0 to 0)
        val actions = java.lang.reflect.Proxy.newProxyInstance(WorkoutActions::class.java.classLoader,
            arrayOf(WorkoutActions::class.java)) { proxy, method, args ->
            when (method.name) { "equals" -> proxy === args?.get(0); "hashCode" -> 1; "toString" -> "x"; "onEditFinished" -> true; else -> null }
        } as WorkoutActions
        compose.setContent {
            val context = androidx.compose.ui.platform.LocalContext.current
            ActiveWorkoutScreen(model, actions, LiveLine("워치 연결됨", "title"), LiveLine("", "telemetry")) { android.view.View(context) }
        }
        assertEquals(emptyList<String>(), unlabeled())
    }
}
