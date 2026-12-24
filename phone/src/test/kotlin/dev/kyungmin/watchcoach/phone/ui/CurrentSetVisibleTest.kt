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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * With an enlarged system font the set being worked on, or the next one during a rest, is wholly on screen
 * (below the 3D viewer, above the rest bar) when the screen opens and after the set changes, without a touch.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class CurrentSetVisibleTest(private val h: Int, private val font: Float, private val resting: Boolean) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "360x{0} font {1} resting {2}")
        fun variants(): List<Array<Any>> = listOf(800, 640).flatMap { h ->
            listOf(1.3f, 1.5f, 2.0f).flatMap { font -> listOf(false, true).map { arrayOf<Any>(h, font, it) } }
        }
    }

    private val compose = createComposeRule()

    private val configure = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                RuntimeEnvironment.setQualifiers("ko-rKR-w360dp-h${h}dp-port-xhdpi")
                RuntimeEnvironment.setFontScale(font)
                base.evaluate()
            }
        }
    }

    @get:Rule val rules: RuleChain = RuleChain.outerRule(configure).around(compose)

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

    /** Six sets with [done] of them finished; at rest the last finished one is resting. */
    private fun model(done: Int): WorkoutUiModel {
        val now = System.currentTimeMillis()
        val sets = (0 until 6).map { SetUi(it, "${it + 1}", "102.5", 10, it < done, false, "", 90, false, null, "100×9") }
        val exercise = ExerciseUi("lat_pull_down", "랫풀다운", "등, 이두", true, 90, 10, 20, done, 6, done, sets,
            volumeDone = 1050, volumeTarget = 2100, history = null)
        return WorkoutUiModel("등·이두", false, false, now - 60_000L, 0L, 0L, 0, listOf(exercise),
            if (resting) now - 20_000L else 0L, if (resting) now + 600_000L else 0L, 0L, "다음 랫풀다운",
            restingSet = if (resting) 0 to done - 1 else null)
    }

    private fun assertInView(label: String) {
        // The screen waits for its panels to settle before it scrolls.
        repeat(4) { compose.mainClock.advanceTimeBy(1_000); compose.waitForIdle() }
        val row = compose.onNodeWithTag("setRow-$label").fetchSemanticsNode()
        val shown = row.boundsInRoot
        // boundsInRoot is cut by the scrolling list; the viewer is drawn over the list's top.
        assertTrue("row $label cut by the list: ${shown.height} of ${row.size.height}", shown.height >= row.size.height - 1f)
        val viewer = compose.onNodeWithTag("viewerStrip").fetchSemanticsNode().boundsInRoot
        assertTrue("row $label under the viewer: ${shown.top} < ${viewer.bottom}", shown.top >= viewer.bottom - 1f)
    }

    @Test fun currentOrNextSetIsWhollyVisible() {
        val state = mutableStateOf(model(2))
        compose.setContent {
            val context = LocalContext.current
            // The status and gesture bars MainActivity pads away.
            Box(Modifier.fillMaxSize().padding(top = 32.dp, bottom = 24.dp)) {
                ActiveWorkoutScreen(state.value, actions,
                    LiveLine("Watch8 연결됨 · 랫풀다운 · 세트 3", "t"), LiveLine("7/10회 · 55kg · 심박 112bpm", "t"),
                    has3DModel = { false }) { View(context) }
            }
        }
        assertInView("3")
        // A scroll made by hand is left alone while the set and the rest stay the same.
        compose.onNodeWithTag("setRow-3").performTouchInput { swipeDown() }
        compose.waitForIdle()
        fun rowTop() = compose.onNodeWithTag("setRow-3").fetchSemanticsNode().positionInRoot.y
        val byHand = rowTop()
        repeat(4) { compose.mainClock.advanceTimeBy(1_000); compose.waitForIdle() }
        assertEquals(byHand, rowTop(), 1f)
        for (done in listOf(4, 5)) {
            compose.runOnIdle { state.value = model(done) }
            assertInView("${done + 1}")
        }
    }
}
