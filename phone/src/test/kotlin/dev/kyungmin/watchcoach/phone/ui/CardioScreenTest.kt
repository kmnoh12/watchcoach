package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioSettings
import dev.kyungmin.watchcoach.core.CardioPhase
import dev.kyungmin.watchcoach.core.CardioRecord
import dev.kyungmin.watchcoach.phone.CardioHistory
import dev.kyungmin.watchcoach.phone.PhoneCardio
import org.robolectric.RuntimeEnvironment
import dev.kyungmin.watchcoach.phone.WorkoutData
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class CardioScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun selectAndStart() {
        val selected = mutableStateOf<CardioMachine?>(null)
        var started: CardioSettings? = null
        compose.setContent {
            val machine = selected.value
            if (machine == null) {
                LibraryScreen(WorkoutData.catalog, LibraryActions({}, {}, { selected.value = it.cardioMachine })) {
                    android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext())
                }
            } else CardioSetup(CardioSettings(machine), { selected.value = null }) { started = it }
        }
        compose.onNodeWithText("유산소").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/cardio_library.png")
        compose.onNodeWithContentDescription("인클라인 러닝머신").performClick()
        compose.onNodeWithContentDescription("속도 +").performClick()
        compose.onNodeWithContentDescription("경사 −").performClick()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/cardio_setup.png")
        compose.onNodeWithText("시작").performClick()
        assertEquals(CardioSettings(CardioMachine.INCLINE, speedTenths = 41, gradeHalves = 28), started)
    }

    @Test fun runningAndFinishedCardioUseTheSameSession() {
        val context = RuntimeEnvironment.getApplication()
        val store = PhoneCardio(context)
        val history = CardioHistory(context)
        val settings = CardioSettings(CardioMachine.INCLINE)
        store.start(settings)
        val start = store.pending().single()
        store.receive(start.copy(elapsedMs = 1_606_000, phase = CardioPhase.PAUSED, watchSequence = 1))
        val result = mutableStateOf<CardioRecord?>(null)
        compose.setContent {
            val row = result.value
            if (row == null) {
                CardioRunning(store, start.id, true, {}, { id, phase ->
                    store.change(id, phase)
                    result.value = history.load().single()
                }, {}, {})
            } else androidx.compose.runtime.key(row) {
                DesignedWorkoutResult(
                    ResultUi("인클라인 러닝머신", "", emptyList(), "", sessionId = row.id),
                    back = {}, done = {}, onMenu = {},
                )
            }
        }
        compose.onNodeWithText("26:46").assertExists()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/cardioui-running.png")
        compose.onNodeWithText("종료").performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithText("26:46").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("26:46").assertExists()
        val edited = CardioRecord(start.id, start.startedMs, 1_606_000, settings, 183, 216, 125)
        history.receive(edited)
        result.value = history.load().single()
        assertEquals(edited, result.value)
        compose.waitUntil(5000) { compose.onAllNodesWithText("183걸음").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("26:46").assertExists()
        compose.onNodeWithText("4.0 km/h").assertExists()
        compose.onNodeWithText("15%").assertExists()
        compose.onNodeWithText("125", substring = true).assertExists()
        compose.onNodeWithText("216", substring = true).assertExists()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/cardioui-result.png")
        compose.onNodeWithText("내보내기").performClick()
        compose.onNodeWithText("요약형").assertExists()
        compose.onNodeWithText("상세형").performClick()
        compose.onNodeWithText("공유").assertExists()
    }
}
