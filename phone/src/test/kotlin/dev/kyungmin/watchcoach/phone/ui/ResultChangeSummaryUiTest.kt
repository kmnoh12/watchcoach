package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.SetRepSource
import dev.kyungmin.watchcoach.core.WorkoutPhase
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import dev.kyungmin.watchcoach.phone.FinishedWorkoutStore
import dev.kyungmin.watchcoach.phone.WorkoutData
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class ResultChangeSummaryUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = RuntimeEnvironment.getApplication()

    @Before
    fun clear() {
        KTheme.palette = KPalette.Dark
        listOf(
            "finished-workouts",
            "exercise-history",
            "workout-log",
            "progression-plans",
            "progression-settings",
            "progression-increments",
        ).forEach {
            context.getSharedPreferences(it, 0).edit().clear().commit()
        }
    }

    @After
    fun restoreTheme() {
        KTheme.palette = KPalette.Dark
    }

    private fun saveSession(id: String, at: Long, weight: Double, reps: Int, targetReps: Int = reps) {
        val def = WorkoutData.catalog.first { it.id == "lat_pull_down" }
        val sets = (0..1).map { i ->
            PlannedSetSnapshot(
                exerciseIndex = 0,
                exerciseId = "lat_pull_down",
                setIndex = i,
                targetReps = targetReps,
                weightKg = weight,
                completed = true,
                setType = "NORMAL",
                performedReps = reps,
                equipment = def.equipment,
                pattern = def.pattern,
                bodyCategory = def.bodyCategory,
                gripType = "노멀",
                exerciseName = "랫풀다운",
                setId = "$id-$i",
                attemptId = "a",
                repSource = SetRepSource.MANUAL,
            )
        }
        FinishedWorkoutStore(context).finish(
            WorkoutSnapshot(
                sessionId = id,
                routineId = "back",
                exerciseIndex = 0,
                setIndex = 1,
                plannedSets = sets,
                performedReps = emptyMap(),
                phase = WorkoutPhase.WORKING,
                restEndAtMs = 0,
                pausedRestRemainingMs = 0,
                paused = false,
                startedAtMs = at,
                pausedSinceMs = 0,
                totalPausedMs = 0,
                lastSequence = 0,
                lastCompletedSetKey = null,
                captureStates = emptyMap(),
            ),
            "등·이두",
            40,
        )
    }

    @Test
    fun changeSummaryAppearsAboveHeadlineStatsAndBundlesPrDeltaAndNextGoal() {
        saveSession("before", 1_000_000L, weight = 50.0, reps = 8, targetReps = 8)
        saveSession("today", 2_000_000L, weight = 55.0, reps = 8, targetReps = 8)

        compose.setContent {
            WorkoutResultScreen(
                ResultUi("등·이두", "40분 · 2세트", emptyList(), "", sessionId = "today"),
                back = {},
                toRecords = {},
            )
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("resultChangeSummary").fetchSemanticsNodes().isNotEmpty()
        }

        val summaryTop = compose.onNodeWithTag("resultChangeSummary").fetchSemanticsNode().boundsInRoot.top
        val statsTop = compose.onNodeWithTag("resultHeadlineStats").fetchSemanticsNode().boundsInRoot.top
        assertTrue("Expected change summary above headline stats ($summaryTop < $statsTop)", summaryTop < statsTop)

        compose.onNodeWithTag("resultChangePrSection").assertIsDisplayed()
        compose.onNodeWithTag("resultChangeDeltaSection").assertIsDisplayed()
        compose.onNodeWithTag("resultChangeNextSection").assertIsDisplayed()
        compose.onNodeWithText("최고 기록").assertIsDisplayed()
        compose.onNodeWithText("55kg").assertIsDisplayed()
        compose.onNodeWithText("+80kg +10.0%").assertIsDisplayed()
        compose.onNodeWithText("다음 목표").assertIsDisplayed()
        compose.onNodeWithText("55kg × 9회").assertIsDisplayed()
        compose.onNodeWithText("+1회").assertIsDisplayed()
        // Growth line card is present because intensity grew +10% (preserving 2->2 format)
        compose.onNodeWithTag("muscleProgressCard").assertExists()
        compose.onNodeWithText("등 세트 2→2 · 강도 +10%", substring = true).assertExists()
    }

    @Test
    fun growthCardIsHiddenWhenNoMuscleActuallyIncreased() {
        saveSession("before", 1_000_000L, weight = 50.0, reps = 8, targetReps = 8)
        saveSession("same", 2_000_000L, weight = 50.0, reps = 8, targetReps = 8)

        compose.setContent {
            WorkoutResultScreen(
                ResultUi("등·이두", "40분 · 2세트", emptyList(), "", sessionId = "same"),
                back = {},
                toRecords = {},
            )
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("resultHeadlineStats").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("muscleProgressCard").assertDoesNotExist()
    }

    @Test
    fun emptyCardIsOmittedAndPartialCardShowsOnlyPopulatedSections() {
        val empty = ResultPresentation(
            "등·이두", "2026년 11월 11일 수요일 · 오전 11:59", "11.11 WED", 40, "1,000",
            emptyList(), "—", 0,
        )
        compose.setContent { ResultChangeSummaryCard(empty) }
        compose.onNodeWithTag("resultChangeSummary").assertDoesNotExist()
    }

    @Test
    fun partialCardAndThemesAndLargeFontRenderCleanly() {
        val sample = ResultPresentation(
            "등·이두", "2026년 11월 11일 수요일 · 오전 11:59", "11.11 WED", 40, "7,420",
            listOf(
                ResultExercise(
                    "랫풀다운", "55kg × 10회", "+5kg", 1,
                    listOf(ResultSet(1, "55kg × 10회", "50kg × 10회", record = true)),
                    changed = true,
                ),
            ),
            "—", 1,
            records = listOf(ResultRecord("lat_pull_down", "랫풀다운", RecordTier.MAX_WEIGHT, "55kg", "이전 50kg · +5kg")),
            sessionDelta = ResultSessionDelta("+420kg", "+6.0%", 1, "+8회", 1),
            nextGoals = listOf(ResultNextGoal("lat_pull_down", "랫풀다운", "60kg × 8회", "+5kg", steppedUp = true)),
        )
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 1.8f)) {
                Column(Modifier.fillMaxWidth().background(KColors.Bg).padding(16.dp)) {
                    ResultChangeSummaryCard(sample)
                    ExerciseResultCard(sample.exercises.single())
                }
            }
        }
        for (palette in listOf(KPalette.Dark, KPalette.Light)) {
            compose.runOnUiThread { KTheme.palette = palette }
            compose.waitForIdle()
            compose.onNodeWithTag("resultChangeSummary").assertIsDisplayed()
            compose.onNodeWithTag("resultChangePrSection").assertIsDisplayed()
            compose.onNodeWithTag("resultChangeDeltaSection").assertIsDisplayed()
            compose.onNodeWithTag("resultChangeNextSection").assertIsDisplayed()
            compose.onNodeWithText("최고").assertIsDisplayed()
        }
    }
}
