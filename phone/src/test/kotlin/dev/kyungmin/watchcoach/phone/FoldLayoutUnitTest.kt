package dev.kyungmin.watchcoach.phone

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.kyungmin.watchcoach.phone.ui.FoldState
import dev.kyungmin.watchcoach.phone.ui.Hinge
import dev.kyungmin.watchcoach.phone.ui.hasTwoPanes
import dev.kyungmin.watchcoach.phone.ui.isTabletop
import dev.kyungmin.watchcoach.phone.ui.splitAt
import dev.kyungmin.watchcoach.phone.ui.splitAtVertical
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FoldLayoutUnitTest {
    @After
    fun resetFoldState() {
        FoldState.hinge = null
        FoldState.keyboardPx = 0
    }

    @Test
    fun twoPanesUsesThresholdAndHysteresisSlack() {
        assertFalse(hasTwoPanes(659.dp, 800.dp, showing = false))
        assertFalse(hasTwoPanes(750.dp, 539.dp, showing = false))
        assertTrue(hasTwoPanes(660.dp, 540.dp, showing = false))
        // Once showing two panes, a divider sitting slightly below 660/540 stays stable within 24dp slack.
        assertTrue(hasTwoPanes(640.dp, 520.dp, showing = true))
        assertFalse(hasTwoPanes(635.dp, 800.dp, showing = true))
        assertFalse(hasTwoPanes(750.dp, 515.dp, showing = true))
    }

    @Test
    fun tabletopRequiresHorizontalHalfOpenHingeWithRoomOnBothSides() {
        val density = Density(2f)
        // 750dp = 1500px; hinge at 740..760px leaves 370dp top and 370dp bottom.
        val halfHoriz = Hinge(vertical = false, halfOpen = true, start = 740, end = 760)
        assertTrue(isTabletop(750.dp, originY = 0, hinge = halfHoriz, density = density))
        // Status bar originY=60px shifts top to 340dp, bottom to 400dp -> still tabletop.
        assertTrue(isTabletop(750.dp, originY = 60, hinge = halfHoriz, density = density))
        // Flat or vertical hinge is not tabletop.
        assertFalse(isTabletop(750.dp, 0, Hinge(vertical = false, halfOpen = false, start = 740, end = 760), density))
        assertFalse(isTabletop(750.dp, 0, Hinge(vertical = true, halfOpen = true, start = 740, end = 760), density))
        assertFalse(isTabletop(750.dp, 0, null, density))
        // Split-screen window whose bottom stops right at the hinge has no bottom pane -> not tabletop.
        assertFalse(isTabletop(380.dp, originY = 0, hinge = halfHoriz, density = density))
    }

    @Test
    fun splitAtAlignsToCenterHingeAndStaysBoundsSafe() {
        val hinge = Hinge(vertical = true, halfOpen = false, start = 740, end = 760)
        assertEquals(740 to 760, splitAt(width = 1500, originX = 0, hinge = hinge, gap = 0))
        // With a wider gap than hinge width, widens symmetrically around the hinge.
        assertEquals(736 to 764, splitAt(width = 1500, originX = 0, hinge = hinge, gap = 28))
        // An edge hinge (outside 30%..70%) falls back to an even 50:50 split.
        val edgeHinge = Hinge(vertical = true, halfOpen = false, start = 100, end = 120)
        assertEquals(740 to 760, splitAt(width = 1500, originX = 0, hinge = edgeHinge, gap = 20))
        // Zero / tiny transient resize widths never return invalid coordinates.
        assertEquals(0 to 0, splitAt(width = 0, originX = 0, hinge = hinge, gap = 28))
        val (s, e) = splitAt(width = 10, originX = 0, hinge = null, gap = 28)
        assertTrue("start=$s end=$e", s in 0..10 && e in s..10)
    }

    @Test
    fun splitAtVerticalAlignsToHorizontalHingeAndClamps() {
        val hinge = Hinge(vertical = false, halfOpen = true, start = 700, end = 720)
        assertEquals(640 to 660, splitAtVertical(height = 1400, originY = 60, hinge = hinge, gap = 0))
        assertEquals(0 to 0, splitAtVertical(height = 0, originY = 0, hinge = hinge, gap = 16))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun settleHingesDebouncesOnlyAngleFlipOnSameOrientation() = runTest {
        val flow = MutableSharedFlow<Hinge?>(extraBufferCapacity = 8)
        val job = launch { settleHinges(flow) }
        runCurrent()

        val flat = Hinge(vertical = false, halfOpen = false, start = 740, end = 760)
        val half = Hinge(vertical = false, halfOpen = true, start = 740, end = 760)

        // Appearing hinge applies immediately.
        flow.tryEmit(flat)
        runCurrent()
        assertEquals(flat, FoldState.hinge)

        // Angle flip (flat -> halfOpen) waits POSTURE_SETTLE_MS.
        flow.tryEmit(half)
        runCurrent()
        assertEquals(flat, FoldState.hinge)
        advanceTimeBy(POSTURE_SETTLE_MS - 1)
        runCurrent()
        assertEquals(flat, FoldState.hinge)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(half, FoldState.hinge)

        // Vanishing hinge (folding closed) applies immediately without waiting.
        flow.tryEmit(null)
        runCurrent()
        assertNull(FoldState.hinge)

        job.cancel()
    }
}
