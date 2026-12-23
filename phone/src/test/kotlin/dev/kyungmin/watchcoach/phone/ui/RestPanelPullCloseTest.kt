package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Bug #42: a downward drag anywhere on the big rest screen closes it, not only on the top handle. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class RestPanelPullCloseTest {
    @get:Rule
    val compose = createComposeRule()

    private var closes = 0
    private var adjusts = 0
    private var presets = 0
    private var pauses = 0

    private fun panel(heightDp: Int? = null) {
        compose.setContent {
            Box(if (heightDp == null) Modifier.fillMaxSize() else Modifier.height(heightDp.dp)) {
                ExpandedRestPanel(
                    RestClock(true, false, 70_000, 90_000), 90, false,
                    onClose = { closes++ },
                    onAdjust = { adjusts++ },
                    onPreset = { presets++ },
                    onTogglePause = { pauses++ },
                    onSkip = {},
                )
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun swipingDownOnEmptySpaceBelowTheControlsCloses() {
        panel()
        compose.onRoot().performTouchInput {
            swipeDown(startY = height * 0.85f, endY = height * 0.95f, durationMillis = 200)
        }
        compose.waitForIdle()
        assertEquals(1, closes)
    }

    @Test
    fun swipingDownOnTheRingCloses() {
        panel()
        compose.onRoot().performTouchInput { swipeDown(startY = height * 0.3f, endY = height * 0.5f, durationMillis = 200) }
        compose.waitForIdle()
        assertEquals(1, closes)
    }

    @Test
    @Config(qualifiers = "ko-rKR-w800dp-h360dp-xxhdpi")
    fun landscapeSwipingDownOnTheRingCloses() {
        panel()
        // Left half is the ring, which has no scrolling of its own.
        compose.onRoot().performTouchInput { swipe(Offset(width * 0.25f, height * 0.2f), Offset(width * 0.25f, height * 0.8f), durationMillis = 200) }
        compose.waitForIdle()
        assertEquals(1, closes)
    }

    @Test
    fun swipingUpDoesNotClose() {
        panel()
        compose.onRoot().performTouchInput { swipeUp(startY = height * 0.9f, endY = height * 0.5f, durationMillis = 200) }
        compose.waitForIdle()
        assertEquals(0, closes)
    }

    @Test
    fun tappingControlsRunsThemWithoutClosing() {
        panel()
        compose.onNodeWithContentDescription("10초 늘리기").performClick()
        compose.onNodeWithContentDescription("10초 줄이기").performClick()
        compose.onNodeWithContentDescription("일시정지").performClick()
        compose.onNodeWithText("1:00").performClick()
        compose.waitForIdle()
        assertEquals(2, adjusts)
        assertEquals(1, pauses)
        assertEquals(1, presets)
        assertEquals(0, closes)
    }

    @Test
    fun scrolledContentScrollsBackToTopBeforeClosing() {
        // Short screen: the presets sit below the fold, so the panel scrolls.
        panel(heightDp = 420)
        val scroller = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        scroller.performScrollToNode(hasText("0:30"))
        compose.waitForIdle()
        val scrolled = scroller.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        check(scrolled > 0f) { "panel did not scroll" }

        // A short pull down only scrolls the content back up.
        scroller.performTouchInput { swipeDown(startY = centerY, endY = centerY + scrolled * 0.6f, durationMillis = 400) }
        compose.waitForIdle()
        assertEquals(0, closes)

        // Once at the top, the next pull closes.
        scroller.performTouchInput { swipeDown(startY = top + 20f, endY = bottom - 20f, durationMillis = 400) }
        compose.waitForIdle()
        assertEquals(1, closes)
    }
}
