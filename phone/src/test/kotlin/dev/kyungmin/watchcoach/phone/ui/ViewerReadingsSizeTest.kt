package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The live readings on the exercise card move with its corner while it shrinks, at the same size. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class ViewerReadingsSizeTest {
    @get:Rule val compose = createComposeRule()

    private fun sizes(fontScale: Float, file: String) {
        val context = RuntimeEnvironment.getApplication()
        fun line(phase: String) = LiveLine("", "t").also { it.show(LivePanelText.of(context, phase, 10, 12, 112)) }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                Column(Modifier.background(KColors.Bg).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (phase in listOf("RESTING", "WORKING")) for ((name, height, collapse) in listOf(Triple("full", 190.dp, 0f), Triple("flat", 151.dp, 1f))) {
                        Box(Modifier.fillMaxWidth().height(height).background(KColors.Viewer)) {
                            WorkoutViewerOverlay("랫풀다운", "등, 이두", { collapse }, { _, _ -> true }, onInfo = {}) {
                                LivePanel(line(phase), LiveLine("", "t"), Modifier.testTag("$phase-$name"))
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/$file.png")
        for (phase in listOf("RESTING", "WORKING")) {
            // boundsInRoot includes the layer scale, unlike the layout size.
            val full = compose.onNodeWithTag("$phase-full").fetchSemanticsNode().boundsInRoot
            val flat = compose.onNodeWithTag("$phase-flat").fetchSemanticsNode().boundsInRoot
            assertEquals("$phase width", full.width, flat.width, 1f)
            assertEquals("$phase height", full.height, flat.height, 1f)
        }
    }

    @Test fun readingsKeepTheirSizeOnTheShrunkCard() = sizes(1f, "viewer_readings")
    @Test fun readingsKeepTheirSizeWithLargerText() = sizes(1.3f, "viewer_readings_large")
}
