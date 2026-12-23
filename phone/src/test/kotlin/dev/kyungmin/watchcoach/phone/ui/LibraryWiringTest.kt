package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.phone.MainActivity
import dev.kyungmin.watchcoach.phone.RoutineExercise
import dev.kyungmin.watchcoach.phone.WorkoutRoutine
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The add-exercise screen inside the real activity. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class LibraryWiringTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private fun field(activity: MainActivity, name: String): Any? =
        MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)
    private fun call(activity: MainActivity, name: String, vararg args: Any?) =
        MainActivity::class.java.declaredMethods.first { it.name == name && it.parameterCount == args.size }.apply { isAccessible = true }.invoke(activity, *args)
    private fun added(name: String) = compose.onNodeWithContentDescription(name).assert(SemanticsMatcher("added") {
        "추가됨" in it.config[androidx.compose.ui.semantics.SemanticsProperties.StateDescription]
    })

    @Test
    fun `a tap adds, info returns to the same spot and a routine's own exercises are marked`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
        try {
            val activity = controller.get()
            compose.runOnUiThread { call(activity, "openFreeLibrary") }
            compose.onNode(hasText("등") and hasClickAction()).performClick()
            compose.onNodeWithContentDescription("친업").performClick()
            @Suppress("UNCHECKED_CAST")
            assertEquals(listOf("chin_up"), (field(activity, "freeExercises") as List<RoutineExercise>).map { it.exercise.id })
            added("친업")
            assertEquals("LIBRARY", field(activity, "currentScreen").toString())

            compose.onNodeWithContentDescription("풀업 정보").performClick()
            assertEquals("EXERCISE_INFO", field(activity, "currentScreen").toString())
            compose.onNode(hasText("친업") and hasClickAction()).performScrollTo().performClick()
            compose.onAllNodesWithText("친업은 ", substring = true).assertCountEquals(1)
            compose.onAllNodes(isRoot()).onLast().captureRoboImage("build/outputs/roborazzi/addlist/360_info.png")

            compose.runOnUiThread { @Suppress("DEPRECATION") activity.onBackPressed() }
            assertEquals("LIBRARY", field(activity, "currentScreen").toString())
            added("친업")

            // What a routine already holds is marked when the screen opens.
            @Suppress("UNCHECKED_CAST")
            val routine = (field(activity, "routines") as List<WorkoutRoutine>).first { r -> r.exercises.any { it.exercise.id == "flat_bench" } }
            val before = routine.exercises.size
            compose.runOnUiThread { call(activity, "openRoutineLibrary", routine, null) }
            added("바벨 플랫 벤치 프레스")
            compose.onNodeWithContentDescription("디클라인 바벨 벤치프레스").performClick()
            added("디클라인 바벨 벤치프레스")
            assertEquals(before + 1, routine.exercises.size)
        } finally { controller.pause().stop().destroy() }
    }
}
