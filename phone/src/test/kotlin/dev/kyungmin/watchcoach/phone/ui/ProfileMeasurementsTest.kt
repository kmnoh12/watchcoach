package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.core.WeightUnit
import dev.kyungmin.watchcoach.phone.*
import dev.kyungmin.watchcoach.phone.R
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h800dp-xhdpi")
class ProfileMeasurementsTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private val profile = WorkoutProfile(
        heightCm = 177.82, weightKg = 77.123, skeletalMuscleKg = 33.456,
        ageYears = 31, weightMeasuredOn = "2026-12-28", bodyFatPercent = 24.0,
    )

    private fun text(id: Int) = app.getString(id)
    private fun button(id: Int) = compose.onNodeWithText(text(id))
    private fun onboardingInput(id: Int) = compose.onNode(hasSetTextAction() and hasContentDescription(text(id)))
    private fun editorInput(id: Int) = compose.onNode(hasSetTextAction() and hasText(text(id)))

    private fun open(firstRun: Boolean, profile: WorkoutProfile, save: (DeviceWorkoutProfile) -> Unit = {}) {
        compose.setContent { WorkoutProfileTheme { WorkoutProfileEditor(profile, null, {}, save, firstRun) } }
        if (firstRun) button(R.string.onboarding_next).performClick()
    }

    @Test fun usFirstRunUsesPoundsAndSavesMetricValues() {
        assertTrue(WorkoutUnitStore(app).defaultUnitIsPounds())
        open(firstRun = true, WorkoutProfile()) { UserProfileStore(app).saveDeviceProfile(it) }
        val weight = onboardingInput(R.string.profile_weight_lb)
        compose.onNodeWithContentDescription(text(R.string.profile_weight_increase)).performClick()
        weight.assertTextContains("155")
        compose.onNodeWithContentDescription(text(R.string.profile_weight_decrease)).performClick()
        weight.assertTextContains("154")
        weight.performTextReplacement("170")
        weight.performImeAction()
        val feet = onboardingInput(R.string.profile_height_ft).assertIsFocused()
        feet.performTextReplacement("5")
        feet.performImeAction()
        val inches = onboardingInput(R.string.profile_height_in).assertIsFocused()
        inches.performTextReplacement("12")
        button(R.string.onboarding_next).performClick()
        button(R.string.profile_height_in_range).assertIsDisplayed()
        inches.performTextReplacement("10")
        inches.performImeAction()
        onboardingInput(R.string.profile_age_short).assertIsFocused()
        button(R.string.onboarding_next).performClick()
        onboardingInput(R.string.profile_muscle_lb).performTextReplacement("74")
        button(R.string.onboarding_make_routine).performClick()
        val stored = UserProfileStore(app).deviceProfile()!!.profile
        assertEquals(177.8, stored.heightCm!!, 1e-9)
        assertEquals(WeightUnit.LB.toKg(170.0), stored.weightKg!!, 0.0)
        assertEquals(WeightUnit.LB.toKg(74.0), stored.skeletalMuscleKg!!, 0.0)
    }

    @Test @Config(qualifiers = "en-rGB-w360dp-h800dp-xhdpi")
    fun ukEnglishStartsInMetric() {
        assertFalse(WorkoutUnitStore(app).defaultUnitIsPounds())
        open(firstRun = true, WorkoutProfile())
        onboardingInput(R.string.profile_height).assertIsDisplayed()
        onboardingInput(R.string.profile_weight).assertIsDisplayed()
    }

    @Test fun usCanManuallyChooseMetric() {
        WorkoutUnitStore(app).saveDefaultUnitIsPounds(false)
        var saved: WorkoutProfile? = null
        open(firstRun = false, profile) { saved = it.profile }
        editorInput(R.string.profile_height).performScrollTo().assertTextContains("177.82")
        editorInput(R.string.profile_weight).performScrollTo().assertTextContains("77.123")
        button(R.string.action_save).performClick()
        assertEquals(profile, saved)
    }

    @Test fun shortConvertedMetricInputsKeepTheirOriginalValuesAndDirectMetricPrecision() {
        val pounds = ProfileMeasurements(true, Locale.US)
        val original = WorkoutProfile()
        val weight = pounds.weightKg("170", null)
        val muscle = pounds.muscleKg("74", null, weight)
        val height = pounds.heightCm("5", "11", null)
        val stored = pounds.updateProfile(original, height, weight, muscle)
        val decoded = WorkoutProfile.fromJson(stored.json())
        val kg = ProfileMeasurements(false, Locale.KOREA, decoded)
        assertEquals("180.3", kg.heightText(height))
        assertEquals("77.1", kg.weightText(weight))
        assertEquals("33.6", kg.muscleText(muscle))
        assertEquals(height, kg.heightCm("180.30", "", height))
        assertEquals(weight, kg.weightKg("77.10", weight))
        assertEquals(muscle, kg.muscleKg("33.6", muscle, weight))
        val typed = kg.updateProfile(original, 180.34, 77.1107029, 33.567)
        val reopened = ProfileMeasurements(false, Locale.KOREA, WorkoutProfile.fromJson(typed.json()))
        assertEquals("180.34", reopened.heightText(typed.heightCm))
        assertEquals("77.1107029", reopened.weightText(typed.weightKg))
        assertEquals("33.567", reopened.muscleText(typed.skeletalMuscleKg))
        assertEquals("77.1", ProfileMeasurements(false, Locale.KOREA).weightText(weight))
    }

    @Test @Config(qualifiers = "ko-rKR-w360dp-h800dp-xhdpi")
    fun koreanCanChoosePoundsAndRoundTripWithoutDrift() {
        val units = WorkoutUnitStore(app)
        assertFalse(units.defaultUnitIsPounds())
        units.saveDefaultUnitIsPounds(true)
        val store = UserProfileStore(app)
        val original = store.saveDeviceProfile(DeviceWorkoutProfile(profile)).profile
        open(firstRun = false, original) { store.saveDeviceProfile(it) }
        val feet = editorInput(R.string.profile_height_ft).performScrollTo().assertTextContains("5")
        feet.performClick().performImeAction()
        editorInput(R.string.profile_height_in).assertIsFocused().assertTextContains("10")
        editorInput(R.string.profile_weight_lb).performScrollTo().assertTextContains("170")
        editorInput(R.string.profile_muscle_lb).performScrollTo().assertTextContains("73.8")
        button(R.string.action_save).performClick()
        val saved = store.deviceProfile()!!.profile
        assertEquals(original.copy(revision = saved.revision), saved)
        units.saveDefaultUnitIsPounds(false)
        val metric = ProfileMeasurements(units.defaultUnitIsPounds(), Locale.KOREA)
        assertEquals("177.82", metric.heightText(saved.heightCm))
        assertEquals("77.123", metric.weightText(saved.weightKg))
        units.saveDefaultUnitIsPounds(true)
        val imperial = ProfileMeasurements(units.defaultUnitIsPounds(), Locale.KOREA)
        assertEquals(saved.heightCm, imperial.heightCm("5", "10", saved.heightCm))
        assertEquals(saved.weightKg, imperial.weightKg("170.0", saved.weightKg))
        assertEquals(saved.skeletalMuscleKg, imperial.muscleKg("73.8", saved.skeletalMuscleKg, saved.weightKg))
    }

    @Test fun imperialBoundsAndEmptyInches() {
        val units = ProfileMeasurements(true, Locale.US)
        assertNull(units.heightCm("", "", null))
        assertEquals(152.4, units.heightCm("5", "", null)!!, 1e-9)
        assertEquals(20 * 2.54, units.heightCm("1", "8", null)!!, 0.0)
        assertEquals(102 * 2.54, units.heightCm("8", "6", null)!!, 0.0)
        assertEquals(50.0, units.heightCm("1", "8", 50.0)!!, 0.0)
        assertEquals(260.0, units.heightCm("8", "6", 260.0)!!, 0.0)
        assertEquals(10.0, units.weightKg("22.1", 10.0)!!, 0.0)
        assertEquals(500.0, units.weightKg("1102.3", 500.0)!!, 0.0)
        assertEquals(300.0, units.muscleKg("661.3", 300.0, 500.0)!!, 0.0)
        assertEquals(0.01, units.muscleKg("0.1", 0.01, 80.0)!!, 0.0)
        assertEquals("171.25", units.stepWeight("170.25", false, 1.0))
        assertEquals(R.string.profile_height_in_range, assertThrows(ProfileMeasurementError::class.java) {
            units.heightCm("5", "12", null)
        }.messageId)
        assertEquals(R.string.profile_height_ft_range, assertThrows(ProfileMeasurementError::class.java) {
            units.heightCm("", "9", null)
        }.messageId)
        assertEquals(R.string.profile_weight_lb_range, assertThrows(ProfileMeasurementError::class.java) {
            units.weightKg("22", null)
        }.messageId)
        assertEquals(R.string.profile_muscle_lb_above_weight, assertThrows(ProfileMeasurementError::class.java) {
            units.muscleKg("300", null, 70.0)
        }.messageId)
    }

    @Test fun usOnboardingLayout() = capture(true, "us-onboarding")
    @Test fun usEditorLayout() = capture(false, "us-editor")

    @Test @Config(qualifiers = "en-rUS-w320dp-h640dp-xhdpi")
    fun usLargeOnboardingLayout() = capture(true, "us-onboarding-large", large = true)

    @Test @Config(qualifiers = "en-rUS-w320dp-h640dp-xhdpi")
    fun usLargeEditorLayout() = capture(false, "us-editor-large", large = true)

    @Test @Config(qualifiers = "ko-rKR-w360dp-h800dp-xhdpi")
    fun koreanOnboardingLayout() = capture(true, "ko-onboarding")

    @Test @Config(qualifiers = "ko-rKR-w360dp-h800dp-xhdpi")
    fun koreanEditorLayout() = capture(false, "ko-editor")

    @Test @Config(qualifiers = "ko-rKR-w320dp-h640dp-xhdpi")
    fun koreanLargeOnboardingLayout() = capture(true, "ko-onboarding-large", large = true)

    @Test @Config(qualifiers = "ko-rKR-w320dp-h640dp-xhdpi")
    fun koreanLargeEditorLayout() = capture(false, "ko-editor-large", large = true)

    private fun capture(firstRun: Boolean, name: String, large: Boolean = false) {
        if (large) RuntimeEnvironment.setFontScale(2f)
        open(firstRun, profile)
        val pounds = WorkoutUnitStore(app).defaultUnitIsPounds()
        val height = if (pounds) R.string.profile_height_ft else R.string.profile_height
        if (firstRun) {
            if (large) onboardingInput(R.string.profile_age_short).performScrollTo()
            onboardingInput(height).assertIsDisplayed()
            onboardingInput(if (pounds) R.string.profile_weight_lb else R.string.profile_weight).assertIsDisplayed()
        } else {
            editorInput(if (pounds) R.string.profile_muscle_lb else R.string.profile_muscle).performScrollTo().assertIsDisplayed()
            editorInput(height).assertIsDisplayed()
        }
        System.getenv("PROFILE_MEASUREMENT_SCREENSHOTS")?.let { compose.onRoot().captureRoboImage("$it/$name.png") }
    }
}
