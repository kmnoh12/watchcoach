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
import dev.kyungmin.watchcoach.core.CardioRecord
import dev.kyungmin.watchcoach.phone.CardioHistory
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
        val settings = mutableStateOf<CardioSettings?>(null)
        var started: CardioSettings? = null
        compose.setContent {
            val machine = selected.value
            if (machine == null) {
                LibraryScreen(WorkoutData.catalog, LibraryActions({}, {}, { selected.value = it.cardioMachine })) {
                    android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext())
                }
            } else CardioControls(settings.value ?: CardioSettings(machine), SetUi(1, "", "", null, false, false, "", 90, false),
                true, false, false, true, false, { settings.value = it }, {}, {}, { started = settings.value })
        }
        compose.onNodeWithText("유산소").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/cardio_library.png")
        compose.onNodeWithContentDescription("인클라인 러닝머신").performClick()
        compose.onNodeWithContentDescription("속도 +").performClick()
        compose.onNodeWithContentDescription("경사 −").performClick()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/cardio_setup.png")
        compose.onNodeWithText("시작 속도").assertExists()
        compose.onNodeWithText("기구와 똑같이 맞춰주세요").assertExists()
        compose.onNodeWithText("시작").performClick()
        assertEquals(CardioSettings(CardioMachine.INCLINE, speedTenths = 41, gradeHalves = 28), started)
    }

    @Test fun theStartSpeedNoteIsGoneOnceTheTreadmillRunsAndNeverOnABike() {
        val machine = mutableStateOf(CardioMachine.TREADMILL)
        val before = mutableStateOf(false)
        compose.setContent {
            CardioControls(CardioSettings(machine.value), SetUi(1, "", "", null, false, false, "", 90, false),
                before.value, false, false, true, false, {}, {}, {}, {})
        }
        compose.onNodeWithText("시작 속도").assertDoesNotExist()
        before.value = true
        compose.onNodeWithText("시작 속도").assertExists()
        machine.value = CardioMachine.BIKE
        compose.onNodeWithText("기구와 똑같이 맞춰주세요").assertDoesNotExist()
    }

    @Test fun runningAndFinishedCardioUseTheSameSession() {
        val context = RuntimeEnvironment.getApplication()
        val history = CardioHistory(context)
        val settings = CardioSettings(CardioMachine.INCLINE)
        val start = CardioRecord(java.util.UUID.randomUUID().toString(), System.currentTimeMillis(), 1_606_000, settings, null, 100, null)
        assertEquals(true, dev.kyungmin.watchcoach.phone.FinishedWorkoutStore(context).importCardio(start, true))
        assertEquals(start, loadResultPresentation(context, start.id).cardio)
        val edited = CardioRecord(start.id, start.startedMs, 1_606_000, settings, 183, 216, 125)
        history.receive(edited)
        assertEquals(edited, loadResultPresentation(context, start.id).cardio)
        repeat(26) { i ->
            dev.kyungmin.watchcoach.phone.WorkoutVitalsStore(context)
                .receive("1|${start.id}|${i + 1}000|${105 + i * 2 % 40}|0|3|WORKING", start.startedMs + i * 60_000L)
        }
        compose.setContent {
            DesignedWorkoutResult(
                ResultUi("인클라인 러닝머신", "", emptyList(), "", sessionId = start.id),
                back = {}, done = {}, onMenu = {},
            )
        }
        compose.waitUntil(15000) { compose.onAllNodesWithText("183걸음").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("26:46").assertExists()
        compose.onNodeWithText("143", substring = true).assertExists()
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
