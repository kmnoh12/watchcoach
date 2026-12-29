package dev.kyungmin.watchcoach.phone.ui

import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.phone.WorkoutData
import dev.kyungmin.watchcoach.phone.exerciseDescription
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The longest how-to text on a 320 dp phone: nothing cut off and the last caution reachable by scrolling. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w320dp-h640dp-xhdpi")
class ExerciseInfoTextTest {
    @get:Rule
    val compose = createComposeRule()

    private fun check(fontScale: Float, name: String) {
        val app = RuntimeEnvironment.getApplication()
        val exercise = WorkoutData.catalog.maxBy { exerciseDescription(app, it).length }
        val info = ExerciseInfoUi(exercise.name, exercise.muscles, exerciseDescription(app, exercise), emptyList(), emptyList(), "")
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                ExerciseInfoScreen(info, back = {}) { View(app) }
            }
        }
        val text = compose.onNodeWithText("● 조심할 점", substring = true)
        for (node in listOf(text, compose.onAllNodesWithText(exercise.name)[0])) {
            val layouts = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertFalse(layouts.single().didOverflowHeight)
        }
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/exercise_info_${name}_top.png")
        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/exercise_info_${name}_end.png")
        val end = text.getUnclippedBoundsInRoot()
        assertTrue("$end", end.bottom <= compose.onRoot().getUnclippedBoundsInRoot().bottom && end.right.value <= 320f)
    }

    @Test
    fun `longest text at the normal font size`() = check(1f, "320")

    @Test
    fun `longest text at double font size`() = check(2f, "320_large")
}
