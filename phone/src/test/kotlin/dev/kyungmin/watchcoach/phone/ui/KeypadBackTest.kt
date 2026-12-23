package dev.kyungmin.watchcoach.phone.ui

import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The activity's own back sits under the workout screen: the open keypad closes first, only then the screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class KeypadBackTest {
    @get:Rule val compose = createComposeRule()

    @Test fun backClosesTheKeypadBeforeTheScreen() {
        val sets = listOf(SetUi(1, "1", "55", 8, false, false, "", 60, false))
        val model = WorkoutUiModel("팔 루틴", false, false, System.currentTimeMillis(), 0, 0, 0,
            listOf(ExerciseUi("dumbbell_curl", "덤벨 컬", "이두", true, 60, 16, 0, 0, 1, 0, sets, 0, 160, null)), 0, 0, 0, null)
        val actions = java.lang.reflect.Proxy.newProxyInstance(WorkoutActions::class.java.classLoader,
            arrayOf(WorkoutActions::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.get(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "Actions"
                "onEditFinished" -> true
                else -> null
            }
        } as WorkoutActions
        var dispatcher: OnBackPressedDispatcher? = null
        var screenBacks = 0
        compose.setContent {
            val context = LocalContext.current
            val current = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            if (dispatcher == null) {
                dispatcher = current
                current.addCallback(object : OnBackPressedCallback(true) { override fun handleOnBackPressed() { screenBacks++ } })
            }
            ActiveWorkoutScreen(model, actions, LiveLine("워치 연결됨", "title"), LiveLine("", "telemetry")) { View(context) }
        }
        fun back() {
            compose.runOnIdle { dispatcher!!.onBackPressed() }
            compose.mainClock.advanceTimeBy(600); compose.waitForIdle()
        }
        val header = compose.onNodeWithText("KG").performScrollTo().fetchSemanticsNode().boundsInRoot
        compose.onRoot().performTouchInput { click(Offset(header.center.x, header.bottom + 72f)) }
        compose.mainClock.advanceTimeBy(600); compose.waitForIdle()
        compose.onNodeWithTag("setValueHero").assertExists()

        back()
        compose.onNodeWithTag("setValueHero").assertDoesNotExist()
        assertEquals(0, screenBacks)
        back()
        assertEquals(1, screenBacks)
    }

    @Test fun backClosesASheetBeforeTheScreen() {
        val overlays = OverlayState()
        var dispatcher: OnBackPressedDispatcher? = null
        var screenBacks = 0
        compose.setContent {
            val current = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            if (dispatcher == null) {
                dispatcher = current
                current.addCallback(object : OnBackPressedCallback(true) { override fun handleOnBackPressed() { screenBacks++ } })
            }
            OverlayHost(overlays)
        }
        compose.runOnIdle { overlays.show(Overlay(true) { androidx.compose.material3.Text("시트") }) }
        compose.onNodeWithText("시트").assertExists()
        compose.runOnIdle { dispatcher!!.onBackPressed() }
        compose.waitForIdle()
        assertEquals(null, overlays.current)
        assertEquals(0, screenBacks)
        compose.runOnIdle { dispatcher!!.onBackPressed() }
        assertEquals(1, screenBacks)
    }
}
