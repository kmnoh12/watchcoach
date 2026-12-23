package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The keypad and the open rest panel stay while the window changes shape; a dialog stays above the keyboard. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w900dp-h900dp-port-xhdpi")
class ScreenChangeStateTest {
    @get:Rule val compose = createComposeRule()

    private var size by mutableStateOf(DpSize(360.dp, 780.dp))

    private val shapes = listOf(DpSize(830.dp, 880.dp), DpSize(860.dp, 360.dp), DpSize(360.dp, 374.dp), DpSize(360.dp, 780.dp))

    private fun workout(resting: Boolean) {
        val now = System.currentTimeMillis()
        val sets = listOf(SetUi(0, "1", "50", 10, false, false, "", 90, false, null, null), SetUi(1, "2", "50", 10, false, false, "", 90, false, null, null))
        val exercise = ExerciseUi("lat_pull_down", "랫풀다운", "등, 이두", true, 90, 10, 20, 0, 2, 0, sets, volumeDone = 0, volumeTarget = 1000, history = null)
        val model = WorkoutUiModel(
            "등·이두", false, false, now - 60_000L, 0L, 0L, 0, listOf(exercise),
            if (resting) now - 20_000L else 0L, if (resting) now + 70_000L else 0L, 0L, "",
            restingSet = if (resting) 0 to 0 else null,
        )
        val actions = java.lang.reflect.Proxy.newProxyInstance(WorkoutActions::class.java.classLoader, arrayOf(WorkoutActions::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.get(0)
                "hashCode" -> System.identityHashCode(proxy)
                "onEditFinished" -> true
                else -> null
            }
        } as WorkoutActions
        compose.setContent {
            val context = androidx.compose.ui.platform.LocalContext.current
            Box(Modifier.requiredSize(size)) {
                ActiveWorkoutScreen(model, actions, LiveLine("", "t"), LiveLine("", "t"), has3DModel = { false }) { android.view.View(context) }
            }
        }
    }

    @Test fun keypadSurvivesEveryWindowShape() {
        workout(false)
        compose.onNodeWithTag("setRow-1").performScrollTo().performTouchInput { click(Offset(width * 0.32f, height / 2f)) }
        compose.onNodeWithTag("setValueHero").assertExists()
        shapes.forEach {
            size = it
            compose.waitForIdle()
            compose.onNodeWithTag("setValueHero").assertExists()
            compose.onNodeWithText("닫기").assertExists()
        }
    }

    @Test fun openRestPanelSurvivesEveryWindowShape() {
        workout(true)
        compose.onNodeWithText("휴식 중").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("3:00").assertExists()
        shapes.forEach {
            size = it
            compose.waitForIdle()
            compose.onNodeWithText("3:00").assertExists()
        }
    }

    @Test fun aDialogMovesAboveTheKeyboard() {
        val state = OverlayState()
        lateinit var view: android.view.View
        compose.setContent {
            view = LocalView.current
            OverlayHost(state)
        }
        compose.runOnUiThread { state.show(Overlay(false) { dismiss -> InputDialog("새 루틴", "루틴 이름", dismiss) {} }) }
        compose.waitForIdle()
        val keyboard = 1000 // px of a 900dp xhdpi window: more than half of it
        compose.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(
                view.parent as android.view.View,
                WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboard))
                    .setVisible(WindowInsetsCompat.Type.ime(), true).build(),
            )
        }
        compose.waitForIdle()
        val add = compose.onNodeWithText("추가").fetchSemanticsNode().boundsInRoot
        val window = compose.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("$add $window", add.bottom <= window.bottom - keyboard)
    }
}
