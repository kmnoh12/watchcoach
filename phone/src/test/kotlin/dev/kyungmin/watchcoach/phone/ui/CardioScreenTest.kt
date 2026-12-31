package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.test.StandardTestDispatcher
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioPace
import dev.kyungmin.watchcoach.core.LiveCardioPace
import dev.kyungmin.watchcoach.phone.LiveCardioPaceState
import dev.kyungmin.watchcoach.core.CardioSettings
import dev.kyungmin.watchcoach.core.CardioRecord
import dev.kyungmin.watchcoach.phone.CardioHistory
import dev.kyungmin.watchcoach.phone.DisplayLabels
import dev.kyungmin.watchcoach.phone.ExercisePreviews
import dev.kyungmin.watchcoach.phone.R
import dev.kyungmin.watchcoach.phone.details
import org.robolectric.RuntimeEnvironment
import dev.kyungmin.watchcoach.phone.WorkoutData
import dev.kyungmin.watchcoach.phone.WorkoutRecord
import dev.kyungmin.watchcoach.phone.WorkoutUnitStore
import dev.kyungmin.watchcoach.phone.title
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.YearMonth

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class CardioScreenTest {
    private lateinit var compose: ComposeContentTestRule

    @OptIn(ExperimentalTestApi::class)
    @get:Rule val composeRule = TestRule { statement, test ->
        // Only the saved result test queues loading and recomposition on the same scheduler.
        compose = if (test.methodName == ::runningAndFinishedCardioUseTheSameSession.name) {
            createComposeRule(effectContext = StandardTestDispatcher())
        } else {
            createComposeRule()
        }
        compose.apply(statement, test)
    }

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

    private fun runningCardio(settings: CardioSettings, attempt: String, now: Long): WorkoutUiModel {
        val item = WorkoutData.catalog.single { it.id == settings.machine.exerciseId }
        return WorkoutUiModel("자유운동", false, false, now - 63_000, 0, 0, 0,
            listOf(ExerciseUi(item.id, DisplayLabels.exerciseName(appContext(), item), "", false, 90, 0, 0, 0, 1, 0,
                listOf(SetUi(1, "1", "", null, false, false, "", 90, false)), 0, 0, null,
                hold = true, cardio = settings, attemptId = attempt)), 0, 0, 0, null,
            holdElapsedMs = 63_000, holdReadAtMs = now)
    }

    private val noCardioActions = java.lang.reflect.Proxy.newProxyInstance(WorkoutActions::class.java.classLoader,
        arrayOf(WorkoutActions::class.java)) { proxy, method, args ->
        when (method.name) {
            "equals" -> proxy === args?.get(0)
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "NoActions"
            "onEditFinished" -> true
            else -> null
        }
    } as WorkoutActions

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h800dp-xhdpi")
    fun usFirstRunRendersMilesOnThePhone() = renderTreadmillScreens("us", true)

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h800dp-xhdpi")
    fun holdingAStepSpeedsUpAndSavesOnceOnRelease() {
        val settings = mutableStateOf(CardioSettings(CardioMachine.INCLINE, speedTenths = 40, gradeHalves = 20))
        val miles = mutableStateOf(false)
        val saves = mutableListOf<CardioSettings>()
        compose.setContent {
            CardioControls(settings.value, SetUi(1, "", "", null, false, false, "", 90, false),
                true, false, false, true, { settings.value = it; saves.add(it) }, {}, {}, miles = miles.value)
        }
        fun hold(button: String, ms: Long, during: () -> Unit = {}) {
            saves.clear()
            compose.mainClock.autoAdvance = false
            compose.onNodeWithContentDescription(button).performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(ms)
            during()
            assertEquals("nothing is saved while $button is held", 0, saves.size)
            compose.onNodeWithContentDescription(button).performTouchInput { up() }
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            assertEquals("$button saves once", 1, saves.size)
        }
        hold("Speed +", 1_000) { compose.onNodeWithText("4.0 km/h").assertDoesNotExist() }
        val slow = settings.value.speedTenths - 40
        org.junit.Assert.assertTrue("first second moves a few single steps: $slow", slow in 3..5)
        settings.value = settings.value.copy(speedTenths = 40)
        hold("Speed +", 4_000)
        val fast = settings.value.speedTenths - 40
        org.junit.Assert.assertTrue("then it runs: $fast", fast in 50..70)
        hold("Incline −", 1_000)
        org.junit.Assert.assertTrue("grade moves by whole percents", settings.value.gradeHalves in listOf(10, 12, 14))
        hold("Incline −", 4_000)
        assertEquals(0, settings.value.gradeHalves)
        saves.clear()
        compose.onNodeWithContentDescription("Incline +").performClick()
        assertEquals(listOf(2), saves.map { it.gradeHalves })
        miles.value = true
        settings.value = settings.value.typed(false, "2.5", true)
        hold("Speed +", 1_000)
        org.junit.Assert.assertTrue("miles hold too", settings.value.primaryIn(true) in listOf("2.8", "2.9", "3.0"))
    }

    @Test
    @Config(qualifiers = "ko-rKR-w360dp-h800dp-xhdpi")
    fun koreanFirstRunRendersKilometersOnThePhone() = renderTreadmillScreens("ko", false)

    private fun renderTreadmillScreens(region: String, miles: Boolean) {
        val app = appContext()
        assertEquals(miles, WorkoutUnitStore(app).defaultUnitIsPounds())
        val now = System.currentTimeMillis()
        val attempt = java.util.UUID.randomUUID().toString()
        val initial = CardioSettings(CardioMachine.INCLINE)
        val settings = mutableStateOf(initial)
        val stage = mutableStateOf("input")
        val date = LocalDate.now().toString()
        val row = CardioRecord(attempt, now - 600_000, 600_000, initial, 650, 120, 135)
        CardioHistory(app).receive(row)
        val title = row.title(app)
        val actions = java.lang.reflect.Proxy.newProxyInstance(WorkoutActions::class.java.classLoader,
            arrayOf(WorkoutActions::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.get(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "CardioActions"
                "onCardioChange" -> { settings.value = args!![1] as CardioSettings; null }
                "onEditFinished" -> true
                else -> null
            }
        } as WorkoutActions
        val unit = if (miles) "mph" else "km/h"
        compose.setContent {
            when (stage.value) {
                "result" -> DesignedWorkoutResult(ResultUi(title, "", emptyList(), "", sessionId = row.id), {}, {})
                "records" -> RecordsScreen(listOf(WorkoutRecord(date, title, 10, 0, 0.0, row.id, cardio = listOf(row))),
                    YearMonth.now(), null, RecordsActions({}, {}, {}))
                else -> {
                    val running = stage.value == "progress"
                    val model = runningCardio(settings.value, attempt, now)
                    ActiveWorkoutScreen(if (running) model else model.copy(isPreview = true, holdElapsedMs = null),
                        actions, LiveLine("", "t"), LiveLine("", "t")) {
                        android.widget.ImageView(app).apply {
                            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                            setImageBitmap(ExercisePreviews.firstFrame(app, initial.machine.exerciseId))
                        }
                    }
                }
            }
        }
        fun capture(name: String) {
            System.getenv("CARDIO_MILES_SCREENSHOTS")?.let { compose.onRoot().captureRoboImage("$it/$region-$name.png") }
        }
        val starting = if (miles) "2.5 mph" else "4.0 km/h"
        compose.onNodeWithText(starting).assertIsDisplayed()
        val speed = app.getString(R.string.cardio_speed)
        compose.onNodeWithContentDescription("$speed +").performClick()
        val stepped = if (miles) "2.6 mph" else "4.1 km/h"
        compose.onNodeWithText(stepped).assertIsDisplayed()
        compose.onNodeWithText(stepped).performClick()
        compose.onNodeWithText(unit).assertIsDisplayed()
        capture("input")
        compose.onNodeWithTag("setValueHero").performTextReplacement(if (miles) "3.7" else "6.0")
        compose.onNodeWithText(app.getString(R.string.action_close)).performClick()
        assertEquals(60, settings.value.speedTenths)
        stage.value = "progress"
        LiveCardioPaceState.receive(LiveCardioPace(attempt, initial.machine, 60, 70, now).encode())
        compose.onNodeWithText(if (miles) "4.2 mph" else "7.0 km/h").assertIsDisplayed()
        capture("progress")
        stage.value = "result"
        val distance = if (miles) "0.41 mi" else "0.67 km"
        compose.waitUntil(10_000) { compose.onAllNodesWithText(distance, substring = true).fetchSemanticsNodes().isNotEmpty() }
        capture("result")
        compose.onNodeWithText(app.getString(R.string.result_export)).performClick()
        compose.onNodeWithTag("exportPicture").assertExists()
        compose.onNode(hasAnyAncestor(hasTestTag("exportPicture")) and hasText(starting)).assertExists()
        stage.value = "records"
        compose.onNodeWithText(distance).assertIsDisplayed()
        capture("records")
    }

    @Test fun everyCardioMachineHasItsOwnLiveCardAndResult() {
        val now = System.currentTimeMillis()
        val attempt = java.util.UUID.randomUUID().toString()
        val machine = mutableStateOf(CardioMachine.TREADMILL)
        val result = mutableStateOf<CardioRecord?>(null)
        compose.setContent {
            val record = result.value
            if (record == null) {
                ActiveWorkoutScreen(runningCardio(CardioSettings(machine.value), attempt, now), noCardioActions,
                    LiveLine("", "t"), LiveLine("", "t")) { android.view.View(appContext()) }
            } else {
                val row = ResultExercise(record.settings.machine.name, record.details(appContext()), "", null, emptyList(), cardio = record)
                val data = ResultPresentation(record.settings.machine.name, "", "", 10, "", listOf(row), "", 0)
                androidx.compose.foundation.layout.Column {
                    ResultHeadlineStats(data)
                    ExerciseResultCard(row)
                }
            }
        }
        for (kind in CardioMachine.entries) {
            machine.value = kind
            result.value = null
            val settings = CardioSettings(kind)
            val value = if (settings.treadmill) 65 else 9
            if (settings.livePace) {
                LiveCardioPaceState.receive(LiveCardioPace(attempt, kind, settings.paceValue, value, now).encode())
                LiveCardioPaceState.receive(LiveCardioPace(attempt, kind, settings.paceValue, settings.paceValue, now - 1).encode())
            }
            compose.waitForIdle()
            compose.onNodeWithTag("cardioClock").assertIsDisplayed()
            if (settings.livePace) {
                compose.onNodeWithText(if (settings.treadmill) "6.5 km/h" else "9단계").assertIsDisplayed()
            } else compose.onNodeWithTag("cardioPace").assertDoesNotExist()
            compose.onRoot().captureRoboImage("build/outputs/roborazzi/cardio_live_${kind.name}.png")

            val pace = if (settings.livePace) CardioPace().add(300_000, settings, settings.paceValue, null)
                .add(300_000, settings, value, if (settings.treadmill) null else 75) else null
            val realStairs = kind == CardioMachine.STAIRWELL
            result.value = CardioRecord(attempt, now, 600_000, settings, if (kind == CardioMachine.BIKE) null else 650,
                120, 135, climbedM = 30.takeIf { realStairs }, descendedM = 12.takeIf { realStairs }, pace = pace)
            compose.waitForIdle()
            if (settings.treadmill) {
                compose.onNodeWithText("5.25 km/h", substring = true).assertExists()
                compose.onNodeWithText("0.88 km").assertExists()
            } else if (realStairs) {
                compose.onNodeWithText("650걸음 · ↑ 10층 · ↓ 4층", substring = true).assertExists()
            }
            compose.onRoot().captureRoboImage("build/outputs/roborazzi/cardio_result_${kind.name}.png")
        }
    }

    @Test
    @Config(qualifiers = "ko-rKR-w320dp-h390dp-xhdpi")
    fun largeTextShortWindowLeavesTheCardioControlsClear() {
        RuntimeEnvironment.setFontScale(2.0f)
        val now = System.currentTimeMillis()
        val machine = mutableStateOf(CardioMachine.INCLINE)
        compose.setContent {
            ActiveWorkoutScreen(runningCardio(CardioSettings(machine.value), "", now), noCardioActions,
                LiveLine("", "t"), LiveLine("", "t")) { android.view.View(appContext()) }
        }
        compose.onNodeWithText("세트 후 휴식").assertDoesNotExist()
        compose.onNodeWithText("일시정지").assertIsDisplayed()
        compose.onNodeWithText("종료").assertIsDisplayed()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/cardio_short_INCLINE.png")
        machine.value = CardioMachine.STAIRS
        compose.onNodeWithText("단계").assertIsDisplayed()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/cardio_short_STAIRS.png")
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

    @Test fun typedCardioSavesOnBackInfoAndScreenDisposal() {
        val now = System.currentTimeMillis()
        val cardio = mutableStateOf(CardioSettings(CardioMachine.TREADMILL))
        val saved = mutableListOf<CardioSettings>()
        var backs = 0
        var infos = 0
        val shown = mutableStateOf(true)
        val actions = java.lang.reflect.Proxy.newProxyInstance(WorkoutActions::class.java.classLoader,
            arrayOf(WorkoutActions::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.get(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "Actions"
                "onEditFinished" -> true
                "onBack" -> { backs++; null }
                "onExerciseInfo" -> { infos++; null }
                "onCardioChange" -> { cardio.value = args[1] as CardioSettings; saved += cardio.value; null }
                else -> null
            }
        } as WorkoutActions
        compose.setContent {
            if (shown.value) {
                val model = WorkoutUiModel("자유운동", true, false, now, 0, 0, 0, listOf(ExerciseUi("treadmill", "러닝머신", "", false, 90, 0, 0, 0, 1, 0,
                    listOf(SetUi(1, "1", "", null, false, false, "", 90, false)), 0, 0, null, cardio = cardio.value)), 0, 0, 0, null)
                ActiveWorkoutScreen(model, actions, LiveLine("", "t"), LiveLine("", "t")) { android.view.View(appContext()) }
            }
        }
        fun key(text: String) = compose.onNodeWithText(text).performTouchInput { click() }

        // 1) Top back arrow commits typed cardio once.
        compose.onNodeWithText("4.0 km/h").performClick()
        compose.waitForIdle()
        key("5"); key("."); key("5")
        assertEquals(emptyList<CardioSettings>(), saved)
        compose.onNodeWithContentDescription("뒤로").performClick()
        compose.waitForIdle()
        assertEquals(1, backs)
        assertEquals(listOf(55), saved.map { it.speedTenths })

        // 2) Exercise info button commits typed cardio once.
        compose.onNodeWithText("0%").performClick()
        compose.waitForIdle()
        key("2")
        assertEquals(1, saved.size)
        compose.onNodeWithContentDescription("러닝머신 정보").performClick()
        compose.waitForIdle()
        assertEquals(1, infos)
        assertEquals(listOf(55 to 0, 55 to 4), saved.map { it.speedTenths to it.gradeHalves })

        // 3) Screen recreation / disposal while keypad is open commits typed cardio once.
        compose.onNodeWithText("5.5 km/h").performClick()
        compose.waitForIdle()
        key("6"); key("."); key("5")
        assertEquals(2, saved.size)
        shown.value = false
        compose.waitForIdle()
        assertEquals(listOf(55, 55, 65), saved.map { it.speedTenths })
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

    @Test
    @Config(qualifiers = "ko-rKR-w320dp-h800dp-xhdpi")
    fun largeTextCardioResultKeepsCaloriesWithoutHeartData() {
        RuntimeEnvironment.setFontScale(2f)
        val context = appContext()
        val record = CardioRecord(java.util.UUID.randomUUID().toString(), 1700000000000, 1606000,
            CardioSettings(CardioMachine.INCLINE), 183, 216, null)
        CardioHistory(context).receive(record)
        val data = loadResultPresentation(context, record.id)
        compose.setContent {
            androidx.compose.foundation.layout.Column {
                ResultHeadlineStats(data)
                data.exercises.forEach { ExerciseResultCard(it) }
                ResultVitals(data)
            }
        }
        compose.onNodeWithText("216 kcal", substring = true).assertExists()
        compose.onNodeWithText("183걸음", substring = true).assertExists()
        compose.onNodeWithText("평균 심박수").assertDoesNotExist()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/record-large.png")
    }

    @Test fun runningAndFinishedCardioUseTheSameSession() {
        val context = RuntimeEnvironment.getApplication()
        val history = CardioHistory(context)
        val settings = CardioSettings(CardioMachine.INCLINE)
        val start = CardioRecord(java.util.UUID.randomUUID().toString(), System.currentTimeMillis(), 1_606_000, settings, null, 100, null)
        assertEquals(true, dev.kyungmin.watchcoach.phone.FinishedWorkoutStore(context).importCardio(start, true))
        assertEquals(start, loadResultPresentation(context, start.id).exercises.single().cardio)
        val edited = CardioRecord(start.id, start.startedMs, 1_606_000, settings, 183, 216, 125)
        history.receive(edited)
        assertEquals(edited, loadResultPresentation(context, start.id).exercises.single().cardio)
        repeat(26) { i ->
            dev.kyungmin.watchcoach.phone.WorkoutVitalsStore(context)
                .receive("1|${start.id}|${i + 1}000|${105 + i * 2 % 40}|0|3|WORKING", start.startedMs + i * 60_000L)
        }
        val stairs = CardioRecord(java.util.UUID.randomUUID().toString(), System.currentTimeMillis(), 900_000,
            CardioSettings(CardioMachine.STAIRWELL), 1100, 120, 138, 61, 60)
        assertEquals(true, dev.kyungmin.watchcoach.phone.FinishedWorkoutStore(context).importCardio(stairs, false))
        val open = mutableStateOf(start.id)
        compose.setContent {
            val sessionId = open.value
            DesignedWorkoutResult(
                ResultUi(if (sessionId == start.id) "인클라인 러닝머신" else "계단 오르내리기", "", emptyList(), "", sessionId = sessionId),
                back = {}, done = {}, onMenu = {},
            )
        }
        compose.waitUntil(15000) { compose.onAllNodesWithText("183걸음", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("27 분").assertExists()
        compose.onNodeWithText("143", substring = true).assertExists()
        compose.onNodeWithText("4.0 km/h", substring = true).assertExists()
        compose.onNodeWithText("15%", substring = true).assertExists()
        compose.onNodeWithText("125", substring = true).assertExists()
        compose.onNodeWithText("216", substring = true).assertExists()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/cardioui-result.png")
        compose.onNodeWithText("내보내기").performClick()
        compose.onNodeWithText("요약형").assertExists()
        compose.onNodeWithText("상세형").performClick()
        compose.onNodeWithText("공유").assertExists()
        // The next result opened in the same app: real stairs have no machine values, but steps and floors.
        open.value = stairs.id
        compose.waitUntil(15000) { compose.onAllNodesWithText("1,100걸음 · ↑ 20층 · ↓ 20층", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("속도 단계", substring = true).assertDoesNotExist()
    }
}
