package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioSettings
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
                LibraryScreen(WorkoutData.catalog, LibraryActions({}, {}, {}, cardio = { selected.value = it })) {
                    android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext())
                }
            } else CardioSetup(CardioSettings(machine), { selected.value = null }) { started = it }
        }
        compose.onNodeWithText("유산소").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/cardio_library.png")
        compose.onNodeWithText("인클라인 러닝머신").performClick()
        compose.onNodeWithContentDescription("속도 +").performClick()
        compose.onNodeWithContentDescription("경사 −").performClick()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/cardio_setup.png")
        compose.onNodeWithText("시작").performClick()
        assertEquals(CardioSettings(CardioMachine.INCLINE, speedTenths = 41, gradeHalves = 28), started)
    }
}
