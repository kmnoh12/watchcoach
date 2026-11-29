package dev.kyungmin.watchcoach.phone.ui

import android.view.View
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import dev.kyungmin.watchcoach.phone.Exercise3DView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies that ActiveWorkoutScreen reuses one shared Exercise3DView across exercise switches,
 * routes exercise changes to transitionTo(id), and never spawns extra WebViews.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xxhdpi")
class ExerciseTransitionWiringTest {
    @get:Rule val compose = createComposeRule()

    private fun set(kg: String) = listOf(SetUi(1, "1", kg, 10, false, false, "", 60, false))
    private fun exercise(id: String, name: String, kg: Double?) = ExerciseUi(
        id, name, "가슴", true, 60, 10, 0, 0, 1, 0, set(kg?.toInt()?.toString() ?: "-"),
        0, 100, null, viewerLoadKg = kg,
    )
    private fun model(index: Int, items: List<ExerciseUi>) = WorkoutUiModel(
        "상체", false, false, 0L, 0L, 0L, index, items, 0L, 0L, 0L, null,
    )
    private val actions = java.lang.reflect.Proxy.newProxyInstance(
        WorkoutActions::class.java.classLoader,
        arrayOf(WorkoutActions::class.java),
    ) { proxy, method, args ->
        when (method.name) {
            "equals" -> proxy === args?.get(0)
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "NoActions"
            else -> null
        }
    } as WorkoutActions

    @Test fun transitionScriptQuotesIdAndWaitsForReady() {
        val script = Exercise3DView.transitionScript("lat_pull_down")
        assertTrue(script.contains("\"lat_pull_down\""))
        assertTrue(script.contains("window.transitionTo(id)"))
        assertTrue(script.contains("window.__ready"))
        val escaped = Exercise3DView.transitionScript("ex'\"id")
        assertTrue(escaped.contains("\\\""))
    }

    @Test fun switchingExercisesReusesOneShared3DViewerAndUpdatesTarget() {
        val items = listOf(
            exercise("flat_bench", "플랫 벤치프레스", 60.0),
            exercise("lat_pull_down", "랫 풀다운", 45.0),
            exercise("seated_row", "시티드 로우", 40.0),
        )
        val state = mutableStateOf(model(0, items))
        val created = mutableListOf<Exercise3DView>()
        compose.setContent {
            val context = LocalContext.current
            ActiveWorkoutScreen(
                model = state.value,
                actions = actions,
                liveTitle = LiveLine("Watch8", "title"),
                liveTelemetry = LiveLine("대기 중", "telemetry"),
                has3DModel = { true },
            ) { index ->
                val ex = state.value.exercises[index]
                Exercise3DView(context, ex.id, keepAlive = true, initialLoadKg = ex.viewerLoadKg).also { created += it }
            }
        }
        compose.onNodeWithText("플랫 벤치프레스").assertIsDisplayed()
        assertEquals(1, created.size)
        assertEquals("flat_bench", created.single().exerciseId)

        // Rapid switches: only the one shared viewer is ever created and its target tracks the last exercise.
        compose.runOnIdle { state.value = model(1, items) }
        compose.waitForIdle()
        compose.onNodeWithText("랫 풀다운").assertIsDisplayed()
        assertEquals(1, created.size)
        assertEquals("lat_pull_down", created.single().exerciseId)

        compose.runOnIdle { state.value = model(2, items) }
        compose.waitForIdle()
        compose.onNodeWithText("시티드 로우").assertIsDisplayed()
        assertEquals(1, created.size)
        assertEquals("seated_row", created.single().exerciseId)
    }

    @Test fun mixed3DAndFallbackExercisesReuseSame3DViewerWhenReturning() {
        val items = listOf(
            exercise("flat_bench", "플랫 벤치프레스", 60.0),
            exercise("custom_1", "커스텀 운동", 20.0),
            exercise("lat_pull_down", "랫 풀다운", 45.0),
        )
        val state = mutableStateOf(model(0, items))
        val created3D = mutableListOf<Exercise3DView>()
        var fallbackCount = 0
        compose.setContent {
            val context = LocalContext.current
            ActiveWorkoutScreen(
                model = state.value,
                actions = actions,
                liveTitle = LiveLine("Watch8", "title"),
                liveTelemetry = LiveLine("대기 중", "telemetry"),
                has3DModel = { it != "custom_1" },
            ) { index ->
                val ex = state.value.exercises[index]
                if (ex.id != "custom_1") {
                    Exercise3DView(context, ex.id, keepAlive = true, initialLoadKg = ex.viewerLoadKg).also { created3D += it }
                } else {
                    fallbackCount++
                    View(context)
                }
            }
        }
        compose.waitForIdle()
        assertEquals(1, created3D.size)
        assertEquals(0, fallbackCount)

        compose.runOnIdle { state.value = model(1, items) }
        compose.waitForIdle()
        compose.onNodeWithText("커스텀 운동").assertIsDisplayed()
        assertEquals(1, created3D.size)
        assertEquals(1, fallbackCount)

        compose.runOnIdle { state.value = model(2, items) }
        compose.waitForIdle()
        compose.onNodeWithText("랫 풀다운").assertIsDisplayed()
        assertEquals(1, created3D.size)
        assertEquals("lat_pull_down", created3D.single().exerciseId)
    }
}
