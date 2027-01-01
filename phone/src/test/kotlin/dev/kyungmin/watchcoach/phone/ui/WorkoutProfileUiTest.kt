package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.phone.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class WorkoutProfileUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun signedOutUserCanSaveUnknownBodyFactsAndExplicitWearing() {
        var saved: DeviceWorkoutProfile? = null
        compose.setContent { WorkoutProfileTheme { WorkoutProfileEditor(WorkoutProfile(), null, {}, { saved = it }) } }
        compose.onNodeWithText("여성").performScrollTo().performClick()
        compose.onNodeWithText("골격근량 (kg, 선택)").performScrollTo().assertExists()
        compose.onNodeWithText("오른손").performScrollTo().performClick()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/device-workout-profile-wearing.png")
        compose.onNodeWithText("저장").performClick()
        assertNotNull(saved)
        assertEquals("FEMALE", saved!!.profile.gender)
        assertNull(saved!!.profile.heightCm); assertNull(saved!!.profile.ageYears)
        assertNull(saved!!.profile.weightKg); assertNull(saved!!.profile.skeletalMuscleKg)
        assertEquals(WorkoutWearingSelection("RIGHT", "OUTSIDE"), saved!!.wearing)
    }

    // The palm-side question was removed on purpose (watch is always worn on the back of the wrist), so a side alone saves.
    @Test fun sideAloneSavesAndClearReallyMeansUnknown() {
        var saved: DeviceWorkoutProfile? = null
        compose.setContent { WorkoutProfileTheme { WorkoutProfileEditor(WorkoutProfile(), null, {}, { saved = it }) } }
        compose.onNodeWithText("왼손").performScrollTo().performClick()
        compose.onNodeWithText("저장").performClick()
        assertEquals(WorkoutWearingSelection("LEFT", "OUTSIDE"), saved!!.wearing)
        saved = null
        compose.onNodeWithText("착용 상태 미설정").performScrollTo().performClick()
        compose.onNodeWithText("저장").performClick()
        assertNotNull(saved); assertNull(saved!!.wearing)
    }

    @Test fun firstRunAsksInFourStepsStartingFromAnAverageBuild() = walkThroughFirstRun(KPalette.Dark, "dark", null, RoutineSplit.FOUR)

    @Test fun firstRunReadsInTheLightThemeToo() = walkThroughFirstRun(KPalette.Light, "light", "3분할", RoutineSplit.THREE)

    private fun walkThroughFirstRun(palette: KPalette, name: String, pick: String?, expected: RoutineSplit) {
        var split: RoutineSplit? = null
        var saved: DeviceWorkoutProfile? = null
        KTheme.palette = palette
        compose.setContent { WorkoutProfileTheme { WorkoutProfileEditor(WorkoutProfile(), null, {}, { saved = it }, firstRun = true, onSplit = { split = it }) } }
        fun shot(step: Int) = compose.onRoot().captureRoboImage("build/outputs/roborazzi/onboarding-$name-$step.png")
        compose.onNodeWithText("1~3년").performClick()
        shot(1)
        compose.onNodeWithText("다음").performClick()
        compose.onNodeWithText("+").performClick()
        compose.onNodeWithText("+").performClick()
        shot(2)
        compose.onNodeWithText("다음").performClick()
        compose.onNodeWithText("주 2~3회").assertExists()
        shot(3)
        if (pick != null) compose.onNodeWithText(pick).performClick()
        compose.onNodeWithText("다음").performClick()
        shot(4)
        compose.onNodeWithText("모르겠어요, 그냥 시작").performClick()
        KTheme.palette = KPalette.Dark
        assertEquals(expected, split)
        assertEquals("INTERMEDIATE", saved!!.profile.experience)
        assertEquals("MALE", saved!!.profile.gender)
        assertEquals(72.0, saved!!.profile.weightKg!!, 0.0)
        assertEquals(174.0, saved!!.profile.heightCm!!, 0.0); assertEquals(25, saved!!.profile.ageYears)
        assertNull(saved!!.profile.bodyFatPercent); assertNull(saved!!.profile.skeletalMuscleKg); assertNull(saved!!.wearing)
    }

    @Test fun firstRunKeepsAnExistingBodyProfileAsItWas() {
        var saved: DeviceWorkoutProfile? = null
        val existing = WorkoutProfile(weightKg = 55.0, weightMeasuredOn = "2026-12-01")
        compose.setContent { WorkoutProfileTheme { WorkoutProfileEditor(existing, null, {}, { saved = it }, firstRun = true) } }
        compose.onNodeWithText("다음").performClick()
        compose.onNodeWithText("다음").performClick()
        compose.onNodeWithText("다음").performClick()
        compose.onNodeWithText("루틴 만들기").performClick()
        assertEquals(existing, saved!!.profile)
    }

    @Test fun firstRunSavesTheWatchHand() {
        var saved: DeviceWorkoutProfile? = null
        compose.setContent { WorkoutProfileTheme { WorkoutProfileEditor(WorkoutProfile(), null, {}, { saved = it }, firstRun = true) } }
        compose.onNodeWithText("다음").performClick()
        compose.onNodeWithText("왼손").performScrollTo().performClick()
        compose.onNodeWithText("오른손").performClick()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/onboarding-hand.png")
        compose.onNodeWithText("다음").performClick()
        compose.onNodeWithText("다음").performClick()
        compose.onNodeWithText("루틴 만들기").performClick()
        assertEquals(WorkoutWearingSelection("RIGHT", "OUTSIDE"), saved!!.wearing)
        assertNull(saved!!.profile.bodyFatPercent); assertNull(saved!!.profile.skeletalMuscleKg)
        assertEquals(70.0, saved!!.profile.weightKg!!, 0.0); assertEquals("MALE", saved!!.profile.gender)
    }

    @Test fun theAddSheetNamesEveryDayOfASplit() {
        var chosen: RoutineSplit? = null
        compose.setContent { WorkoutProfileTheme { SplitSheet { chosen = it } } }
        compose.onNodeWithText("등·이두 / 가슴·삼두 / 어깨·하체", substring = true, useUnmergedTree = true).assertExists()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/split-sheet.png")
        compose.onNodeWithText("3분할").performClick()
        assertEquals(RoutineSplit.THREE, chosen)
    }

    @Test @Config(qualifiers = "de-rDE-w360dp-h800dp-xxhdpi") fun theSplitQuestionFitsInGerman() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        compose.setContent { WorkoutProfileTheme { WorkoutProfileEditor(WorkoutProfile(), null, {}, {}, firstRun = true) } }
        repeat(2) { compose.onNodeWithText(app.getString(dev.kyungmin.watchcoach.phone.R.string.onboarding_next)).performClick() }
        compose.onNodeWithText("Ganzkörper").assertExists()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/onboarding-german-split.png")
    }
}
