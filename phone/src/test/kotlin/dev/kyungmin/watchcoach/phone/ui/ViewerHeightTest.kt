package dev.kyungmin.watchcoach.phone.ui

import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The 3D card keeps one height at the top of the page, however long the exercise's set list is. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w392dp-h850dp-port-xhdpi")
class ViewerHeightTest {
    @get:Rule val compose = createComposeRule()

    private val actions = java.lang.reflect.Proxy.newProxyInstance(WorkoutActions::class.java.classLoader,
        arrayOf(WorkoutActions::class.java)) { proxy, method, args ->
        when (method.name) {
            "equals" -> proxy === args?.get(0)
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "NoActions"
            "onEditFinished" -> true
            else -> null
        }
    } as WorkoutActions

    private fun model(count: Int, otherSide: Boolean, resting: Boolean): WorkoutUiModel {
        val now = System.currentTimeMillis()
        val done = 2
        val sets = (0 until count).map { SetUi(it, "${it + 1}", "5", 20, it < done, false, "", 60, false, null, "5×20")
            .copy(otherSideWorking = otherSide && it == done) }
        val exercise = ExerciseUi("one_arm_cable_lateral", "원암 케이블 레터럴 레이즈", "어깨", true, 80, 40, 20, done, count, done, sets,
            volumeDone = 200, volumeTarget = 400, history = null)
        return WorkoutUiModel("어깨", false, false, now - 60_000L, 0L, 0L, 0, listOf(exercise),
            if (resting) now - 20_000L else 0L, if (resting) now + 600_000L else 0L, 0L, "다음",
            restingSet = if (resting) 0 to done - 1 else null)
    }

    @Test fun setCountOtherSideAndRestLeaveTheCardHeightAlone() {
        val state = mutableStateOf(model(3, otherSide = false, resting = false))
        compose.setContent {
            val context = LocalContext.current
            Box(Modifier.fillMaxSize().padding(top = 32.dp, bottom = 24.dp)) {
                ActiveWorkoutScreen(state.value, actions, LiveLine("", "t"), LiveLine("", "t"), has3DModel = { false }) { View(context) }
            }
        }
        val heights = listOf(3, 4, 6, 8).flatMap { n -> listOf(false, true).flatMap { side -> listOf(false, true).map { rest -> Triple(n, side, rest && !side) } } }
            .distinct().associateWith { (n, side, rest) ->
                compose.runOnIdle { state.value = model(n, side, rest) }
                repeat(3) { compose.mainClock.advanceTimeBy(1_000); compose.waitForIdle() }
                compose.onNodeWithTag("viewerStrip").fetchSemanticsNode().boundsInRoot.height / 2f
            }
        println("viewer heights dp: $heights")
        heights.forEach { (case, height) -> assertEquals("$case", 190f, height, 1f) }
    }
}
