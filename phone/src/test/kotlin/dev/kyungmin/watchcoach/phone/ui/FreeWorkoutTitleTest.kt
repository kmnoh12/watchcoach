package dev.kyungmin.watchcoach.phone.ui

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** QA2-06: the free-workout screen showed a fixed "7월 27일, 밤 운동" whatever the day. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FreeWorkoutTitleTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun titleFollowsTodayAndThePartOfTheDay() {
        assertEquals("12월 1일, 아침 운동", freeWorkoutTitle(app, LocalDateTime.of(2026, 12, 1, 7, 30)))
        assertEquals("12월 1일, 오후 운동", freeWorkoutTitle(app, LocalDateTime.of(2026, 12, 1, 13, 0)))
        assertEquals("12월 1일, 저녁 운동", freeWorkoutTitle(app, LocalDateTime.of(2026, 12, 1, 19, 0)))
        assertEquals("12월 1일, 밤 운동", freeWorkoutTitle(app, LocalDateTime.of(2026, 12, 1, 23, 10)))
        assertEquals("1월 2일, 밤 운동", freeWorkoutTitle(app, LocalDateTime.of(2027, 1, 2, 2, 0)))
    }
}
