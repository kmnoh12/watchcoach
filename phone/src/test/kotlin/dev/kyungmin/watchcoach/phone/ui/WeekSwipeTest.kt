package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.phone.HomeWeeks
import dev.kyungmin.watchcoach.phone.WorkoutData
import dev.kyungmin.watchcoach.phone.WorkoutRecord
import java.time.LocalDate
import org.junit.After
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
class WeekSwipeTest {
    @get:Rule val compose = createComposeRule()
    @After fun back() { KTheme.palette = KPalette.Dark }

    private val today = LocalDate.of(2026, 12, 23)

    private fun record(date: String, minutes: Int = 60, sets: Int = 20) = WorkoutRecord(date, "운동", minutes, sets, 1000.0)

    /** This week 2, last week 3, the week of 12.7 4 (the first). */
    private val records = listOf(
        record("2026-12-21"), record("2026-12-23", 30, 9),
        record("2026-12-14", 80, 26), record("2026-12-16"), record("2026-12-18", 40, 12),
        record("2026-12-07"), record("2026-12-09", 90, 28), record("2026-12-10", 20, 6), record("2026-12-13"),
    )

    private fun ui(records: List<WorkoutRecord> = this.records, today: LocalDate = this.today): HomeUi {
        val weeks = HomeWeeks(records, today)
        val now = weeks.week(0)
        val rows = WorkoutData.defaultRoutines().mapIndexed { i, r -> RoutineRowUi2(r, if (i == 0) null else i * 3) }
        return HomeUi(now.days, now.count, rows, rows.last(), weeks.weeksBack, weeks::week)
    }

    private var tab = 0
    private var shown by mutableStateOf<HomeUi?>(null)

    private fun show(first: HomeUi = ui()) {
        shown = first
        compose.setContent {
            Box(Modifier.fillMaxSize().background(KColors.Bg)) {
                Box(Modifier.fillMaxSize().padding(bottom = 86.dp)) {
                    HomeScreen(shown!!, null, HomeActions({}, {}, {}, {}, {}, {}, {}, {}, {}))
                }
                Box(Modifier.align(Alignment.BottomCenter)) { FloatingTabBar(tab, true) { tab = it } }
            }
        }
    }

    private val strip get() = compose.onNodeWithTag("week-strip")
    private fun older() { strip.performTouchInput { swipeRight() }; compose.waitForIdle() }
    private fun newer() { strip.performTouchInput { swipeLeft() }; compose.waitForIdle() }

    private fun assertWeek(label: String, count: Int) {
        compose.onNodeWithText("$label ").assertIsDisplayed()
        strip.assertContentDescriptionEquals("$label ${count}회")
    }

    private fun actions() = strip.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()

    @Test fun swipesBackTwoWeeksAndReturnsWithoutGoingIntoTheFuture() {
        show()
        assertWeek("이번 주", 2)
        newer()
        assertWeek("이번 주", 2)
        older()
        assertWeek("지난주", 3)
        older()
        assertWeek("12.7–12.13", 4)
        older()
        assertWeek("12.7–12.13", 4)
        newer()
        assertWeek("지난주", 3)
        newer()
        assertWeek("이번 주", 2)
        newer()
        assertWeek("이번 주", 2)
    }

    @Test fun emptyHistoryStillReachesLastWeekOnly() {
        show(ui(emptyList()))
        assertWeek("이번 주", 0)
        older()
        assertWeek("지난주", 0)
        older()
        assertWeek("지난주", 0)
    }

    @Test fun weeksCrossTheYear() {
        val weeks = HomeWeeks(listOf(record("2026-12-31"), record("2027-01-02")), LocalDate.of(2027, 1, 13))
        assertEquals(2, weeks.weeksBack)
        assertEquals("12.28–1.3", weeks.week(2).label)
        assertEquals(2, weeks.week(2).count)
        assertEquals(listOf(3, 5), weeks.week(2).days.indices.filter { weeks.week(2).days[it].load != null })
        assertEquals(0, weeks.week(1).count)
    }

    @Test fun onlyTheCurrentWeekMarksTodayAndCountsEveryRecord() {
        val weeks = HomeWeeks(records + record("2026-12-23"), today)
        assertEquals(3, weeks.week(0).count)
        assertEquals(listOf(2), weeks.week(0).days.indices.filter { weeks.week(0).days[it].isToday })
        assertEquals(0, weeks.week(1).days.count { it.isToday || it.isFuture })
    }

    @Test fun talkBackActionsMoveBetweenWeeks() {
        show()
        assertEquals(listOf("이전 주"), actions().map { it.label })
        compose.runOnUiThread { actions().single().action() }
        compose.waitForIdle()
        assertWeek("지난주", 3)
        assertEquals(listOf("이전 주", "다음 주"), actions().map { it.label })
        compose.runOnUiThread { actions().first().action() }
        compose.waitForIdle()
        assertEquals(listOf("다음 주"), actions().map { it.label })
        compose.runOnUiThread { actions().single().action() }
        compose.waitForIdle()
        assertWeek("지난주", 3)
    }

    @Test fun otherGesturesLeaveTheWeekAloneAndTheTabBarStillSlides() {
        show()
        older()
        compose.onNodeWithText("내 루틴").performTouchInput { swipeRight() }
        compose.onNodeWithText("내 루틴").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertWeek("지난주", 3)
        compose.onNodeWithTag("nav-gesture").performTouchInput { swipeRight(startX = 20f, endX = right - 20f) }
        compose.waitForIdle()
        assertEquals(4, tab)
        assertWeek("지난주", 3)
        val before = strip.getUnclippedBoundsInRoot().top
        strip.performTouchInput { swipeUp(startY = height - 2f, endY = -400f) }
        compose.waitForIdle()
        assertEquals(true, strip.getUnclippedBoundsInRoot().top <= before)
        strip.assertContentDescriptionEquals("지난주 3회")
    }

    @Test fun aNewHomeScreenStartsOnTheCurrentWeek() {
        show()
        older()
        shown = ui()
        compose.waitForIdle()
        assertWeek("이번 주", 2)
    }

    @Test fun captures() {
        show()
        val shots = listOf("dark" to KPalette.Dark, "light" to KPalette.Light)
        fun shoot(name: String) = shots.forEach { (folder, palette) ->
            compose.runOnUiThread { KTheme.palette = palette }
            compose.mainClock.advanceTimeBy(600)
            compose.waitForIdle()
            compose.onRoot().captureRoboImage("build/outputs/roborazzi/week/$folder-$name.png")
        }
        shoot("1-this")
        older()
        shoot("2-last")
        older()
        shoot("3-older")
        newer()
        strip.performTouchInput { down(center); moveBy(Offset(width * 0.45f, 0f)) }
        compose.waitForIdle()
        shoot("4-mid")
        strip.performTouchInput { up() }
    }
}
