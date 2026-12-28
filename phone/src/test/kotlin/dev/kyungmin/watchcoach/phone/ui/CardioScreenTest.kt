package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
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
                true, false, false, true, { settings.value = it }, {}, { started = settings.value })
        }
        compose.onNodeWithText("유산소").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/cardio_library.png")
        compose.onNodeWithContentDescription("인클라인 러닝머신").performClick()
        compose.onNodeWithContentDescription("속도 +").performClick()
        compose.onNodeWithContentDescription("경사 −").performClick()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/cardio_setup.png")
        compose.onNodeWithText("시작 속도").assertExists()
        compose.onNodeWithText("기구 속도와 똑같이").assertExists()
        compose.onNodeWithText("시작").performClick()
        assertEquals(CardioSettings(CardioMachine.INCLINE, speedTenths = 41, gradeHalves = 28), started)
    }

    @Test fun theStartSpeedNoteIsGoneOnceTheTreadmillRunsAndNeverOnABike() {
        val machine = mutableStateOf(CardioMachine.TREADMILL)
        val before = mutableStateOf(false)
        compose.setContent {
            CardioControls(CardioSettings(machine.value), SetUi(1, "", "", null, false, false, "", 90, false),
                before.value, false, false, true, {}, {}, {})
        }
        compose.onNodeWithText("시작 속도").assertDoesNotExist()
        before.value = true
        compose.onNodeWithText("시작 속도").assertExists()
        machine.value = CardioMachine.BIKE
        compose.onNodeWithText("기구 속도와 똑같이").assertDoesNotExist()
    }

    @Test fun theCardShowsTheCardioTimeInsteadOfATypedOne() {
        val now = System.currentTimeMillis()
        fun model(running: Boolean) = WorkoutUiModel("자유운동", false, running, now - 3_661_000, 0, if (running) now else 0,
            0, listOf(ExerciseUi("treadmill", "러닝머신", "", false, 90, 0, 0, 0, 1, 0,
                listOf(SetUi(1, "1", "", if (running) null else 1606, !running, false, "", 90, false)), 0, 0, null,
                cardio = CardioSettings(CardioMachine.TREADMILL))), 0, 0, 0, null,
            holdElapsedMs = if (running) 63_000 else null, holdReadAtMs = now)
        val shown = mutableStateOf(model(true))
        val actions = java.lang.reflect.Proxy.newProxyInstance(WorkoutActions::class.java.classLoader,
            arrayOf(WorkoutActions::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.get(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "NoActions"
                else -> null
            }
        } as WorkoutActions
        compose.setContent {
            ActiveWorkoutScreen(shown.value, actions, LiveLine("", "t"), LiveLine("", "t")) { android.view.View(appContext()) }
        }
        compose.onNodeWithText("01:03").assertExists()
        compose.onNodeWithText("시간(초)").assertDoesNotExist()
        compose.onNodeWithText("세트 진행 중", substring = true).assertDoesNotExist()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/cardio_running.png")
        shown.value = model(false)
        compose.onNodeWithText("26:46").assertExists()
    }

    @Test fun tappingTheSpeedTypesItAndSavesOnlyTheFinishedNumber() {
        val now = System.currentTimeMillis()
        val cardio = mutableStateOf(CardioSettings(CardioMachine.TREADMILL))
        val saved = mutableListOf<CardioSettings>()
        val actions = java.lang.reflect.Proxy.newProxyInstance(WorkoutActions::class.java.classLoader,
            arrayOf(WorkoutActions::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.get(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "Actions"
                "onEditFinished" -> true
                "onCardioChange" -> { cardio.value = args[1] as CardioSettings; saved += cardio.value; null }
                else -> null
            }
        } as WorkoutActions
        compose.setContent {
            val model = WorkoutUiModel("자유운동", true, false, now, 0, 0, 0, listOf(ExerciseUi("treadmill", "러닝머신", "", false, 90, 0, 0, 0, 1, 0,
                listOf(SetUi(1, "1", "", null, false, false, "", 90, false)), 0, 0, null, cardio = cardio.value)), 0, 0, 0, null)
            ActiveWorkoutScreen(model, actions, LiveLine("", "t"), LiveLine("", "t")) { android.view.View(appContext()) }
        }
        fun key(text: String) = compose.onNodeWithText(text).performTouchInput { click() }
        compose.onNodeWithText("4.0 km/h").performClick()
        compose.waitForIdle()
        key("5"); key("."); key("5")
        compose.onNodeWithText("5.5 km/h").assertExists()
        assertEquals(emptyList<CardioSettings>(), saved)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/cardio_keypad.png")
        compose.onNodeWithText("다음", substring = true).performClick()
        compose.waitForIdle()
        assertEquals(listOf(55), saved.map { it.speedTenths })
        key("2")
        compose.onNodeWithText("완료").performClick()
        compose.waitForIdle()
        assertEquals(listOf(55 to 0, 55 to 4), saved.map { it.speedTenths to it.gradeHalves })
        compose.onNodeWithText("5.5 km/h").assertExists()
        compose.onNodeWithText("2%").assertExists()
    }

    @Test fun realStairsOnlyNeedAStart() {
        compose.setContent {
            CardioControls(CardioSettings(CardioMachine.STAIRWELL), SetUi(1, "", "", null, false, false, "", 90, false),
                true, false, false, true, {}, {}, {})
        }
        compose.onNodeWithText("시작").assertExists()
        compose.onNodeWithText("속도 단계").assertDoesNotExist()
    }

    @Test fun completedCardioShowsDoneLikeStrengthAndTogglesCompletionOnTap() {
        var toggled = 0
        compose.setContent {
            CardioControls(
                CardioSettings(CardioMachine.TREADMILL),
                SetUi(1, "1", "", 600, true, false, "", 90, false),
                preview = false,
                paused = false,
                resting = false,
                current = false,
                onAdjust = {},
                onPause = {},
                onDone = { toggled++ },
            )
        }
        compose.onNodeWithText("종료").assertDoesNotExist()
        compose.onNodeWithText("완료").assertExists()
        compose.onNodeWithContentDescription("유산소 완료됨").performClick()
        assertEquals(1, toggled)
    }

    private fun appContext() = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()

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
        val stairs = CardioRecord(java.util.UUID.randomUUID().toString(), System.currentTimeMillis(), 900_000,
            CardioSettings(CardioMachine.STAIRWELL), 1100, 120, 138, 61, 60)
        assertEquals(true, dev.kyungmin.watchcoach.phone.FinishedWorkoutStore(context).importCardio(stairs, false))
        val open = mutableStateOf(start.id)
        compose.setContent {
            androidx.compose.runtime.key(open.value) {
                DesignedWorkoutResult(
                    ResultUi(if (open.value == start.id) "인클라인 러닝머신" else "계단 오르내리기", "", emptyList(), "", sessionId = open.value),
                    back = {}, done = {}, onMenu = {},
                )
            }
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
        // The next result opened in the same app: real stairs have no machine values, but steps and floors.
        open.value = stairs.id
        compose.waitUntil(15000) { compose.onAllNodesWithText("1,100걸음 · ↑ 20층 · ↓ 20층").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("속도 단계", substring = true).assertDoesNotExist()
    }
}
