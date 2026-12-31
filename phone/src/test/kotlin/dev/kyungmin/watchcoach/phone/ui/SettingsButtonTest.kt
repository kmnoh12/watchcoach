package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.phone.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.YearMonth

/** The settings button at the top right of every tab, on narrow, wide and large-text screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w840dp-h900dp-xhdpi")
class SettingsButtonTest {
    @get:Rule val compose = createComposeRule()
    @After fun reset() { KTheme.palette = KPalette.Dark }

    private var size by mutableStateOf(DpSize(360.dp, 780.dp))
    private var font by mutableStateOf(1f)
    private var tab by mutableIntStateOf(0)
    private var opened = 0

    private fun show() {
        val routines = WorkoutData.defaultRoutines().mapIndexed { i, it -> RoutineRowUi2(it, i + 1) }
        val home = HomeUi(listOf("월", "화", "수", "목", "금", "토", "일").mapIndexed { i, it -> WeekDayUi(it, null, i == 3, i > 3) }, 2, routines, routines.last())
        val month = YearMonth.of(2026, 12)
        val records = listOf(WorkoutRecord("$month-05", "등·이두", 68, 22, 7840.0))
        val open = { opened++; Unit }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
                Box(Modifier.requiredSize(size).background(KColors.Bg)) {
                    Box(Modifier.fillMaxSize().padding(bottom = if (tab == 2) 0.dp else 86.dp)) {
                        when (tab) {
                            0 -> HomeScreen(home, null, HomeActions({}, {}, {}, {}, {}, {}, {}, {}, {}, open), watch = true)
                            1 -> RecordsScreen(records, month, null, RecordsActions({}, {}, {}, openSettings = open))
                            2 -> StatsScreen(StatsUi("12월"), open)
                            else -> MenuScreen("0.2.66", MenuActions(open, UpdateActions({}, { null })))
                        }
                    }
                    Box(Modifier.align(Alignment.BottomCenter)) { FloatingTabBar(tab, true) {} }
                }
            }
        }
    }

    @Test fun everyTabKeepsItAtTheTopRightClearOfTheRest() {
        show()
        val screens = listOf(DpSize(360.dp, 780.dp) to 1f, DpSize(280.dp, 653.dp) to 1f, DpSize(360.dp, 780.dp) to 2f, DpSize(840.dp, 900.dp) to 1f)
        for ((next, scale) in screens) for (index in visibleTabs.indices) {
            size = next; font = scale; tab = index
            compose.waitForIdle()
            val at = "${next.width.value.toInt()}-$scale-$index"
            val button = compose.onNodeWithContentDescription("설정").assertIsDisplayed()
            val box = button.getUnclippedBoundsInRoot()
            assertEquals(at, 48f, (box.right - box.left).value, 0.6f)
            assertTrue("$at: near the top ($box)", box.bottom <= 90.dp)
            val before = opened
            button.performClick()
            assertEquals(at, before + 1, opened)
            // The icon itself is 24 dp in the middle; no text may run under it.
            for (label in listOf("이번 주 ", "12월", "연결됨")) compose.onAllNodesWithText(label, useUnmergedTree = true)
                .fetchSemanticsNodes().forEach { node ->
                    val text = node.boundsInRoot
                    with(compose.density) {
                        val clear = text.right <= (box.left + 12.dp).toPx() + 1 || text.top >= (box.bottom - 12.dp).toPx() - 1
                        assertTrue("$at: '$label' $text under the button $box", clear)
                    }
                }
            for ((name, palette) in listOf("dark" to KPalette.Dark, "light" to KPalette.Light)) {
                compose.runOnUiThread { KTheme.palette = palette }
                compose.waitForIdle()
                compose.onRoot().captureRoboImage("build/outputs/roborazzi/settings-button/$at-$name.png")
            }
        }
    }

    /** One UI's bottom bar: 77 dp between tabs and 59.5 dp high for any number of tabs. */
    @Test fun theTabBarKeepsItsPitchAndHeight() {
        show()
        size = DpSize(384.dp, 832.dp)
        compose.waitForIdle()
        fun tab(i: Int) = compose.onNodeWithTag("nav-item-$i", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(85f, (tab(0).right - tab(0).left).value, 1f)
        for (i in 1 until visibleTabs.size) assertEquals(77f, (tab(i).right - tab(i).left).value, 1f)
        assertEquals(51.5f, (tab(0).bottom - tab(0).top).value, 1f)
    }

    @Test fun settingsEndsWithTheUpdateAndTheVersion() {
        compose.setContent { SettingsScreen(SettingsActions({}), version = "0.2.66", update = UpdateActions({}, { null })) }
        compose.onNodeWithText("현재 버전").performScrollTo().assertIsDisplayed()
        for ((name, palette) in listOf("dark" to KPalette.Dark, "light" to KPalette.Light)) {
            compose.runOnUiThread { KTheme.palette = palette }
            compose.waitForIdle()
            compose.onRoot().captureRoboImage("build/outputs/roborazzi/settings-button/settings-$name.png")
        }
    }
}
