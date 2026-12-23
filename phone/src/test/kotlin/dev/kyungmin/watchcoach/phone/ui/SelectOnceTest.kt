package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.phone.ExercisePreviewView
import dev.kyungmin.watchcoach.phone.LibraryHistory
import dev.kyungmin.watchcoach.phone.WorkoutData
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** How a tile looks and reads: already there, picked in this visit, and taken back. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class SelectOnceTest {
    @get:Rule val compose = createComposeRule()
    @After fun back() { KTheme.palette = KPalette.Dark }

    private val flat = "바벨 플랫 벤치 프레스"
    private val incline = "바벨 인클라인 벤치 프레스"

    private fun config(name: String) = compose.onNodeWithContentDescription(name).fetchSemanticsNode().config
    private fun state(name: String) = config(name)[SemanticsProperties.StateDescription]
    private fun action(name: String) = config(name)[SemanticsActions.OnClick].label
    private fun tap(name: String) {
        compose.onNodeWithContentDescription(name).performClick()
        compose.waitForIdle()
    }

    @Test fun stateAndActionWordingFollowAndThereIsNoCount() {
        compose.setContent {
            val context = LocalContext.current
            var picked by remember { mutableStateOf(emptySet<String>()) }
            LibraryScreen(WorkoutData.catalog, LibraryActions({}, {}, {
                if (it.id != "incline_bench") picked = if (it.id in picked) picked - it.id else picked + it.id
            }), LibraryHistory(), picked + "incline_bench", picked) { ExercisePreviewView(context, it.id) }
        }
        fun shoot(name: String) = listOf("dark" to KPalette.Dark, "light" to KPalette.Light).forEach { (folder, palette) ->
            compose.runOnUiThread { KTheme.palette = palette }
            compose.mainClock.advanceTimeBy(600)
            compose.waitForIdle()
            compose.onRoot().captureRoboImage("build/outputs/roborazzi/once/$folder-$name.png")
        }
        assertEquals("추가됨", state(incline))
        assertNull(action(incline))
        assertEquals("추가", action(flat))
        shoot("1-before")
        tap(incline)
        assertEquals("추가됨", state(incline))
        tap(flat)
        assertEquals("추가됨", state(flat))
        assertEquals("선택 취소", action(flat))
        compose.onNodeWithText("×", substring = true, useUnmergedTree = true).assertDoesNotExist()
        shoot("2-picked")
        tap(flat)
        assertEquals("", state(flat))
        assertEquals("추가", action(flat))
        shoot("3-cancelled")
    }
}
