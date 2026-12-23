package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.phone.ui.LiveLine
import dev.kyungmin.watchcoach.phone.ui.LivePanelText
import dev.kyungmin.watchcoach.phone.ui.liveCountVisible
import org.junit.Assert.assertEquals
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], qualifiers = "ko-rKR")
class LivePanelTextTest {
    @Test fun workingShowsOnlyTheCountAndHeartRate() {
        val expected = LivePanelText("7", "/10회", "", 112)
        assertEquals(expected, LivePanelText.of(org.robolectric.RuntimeEnvironment.getApplication(), "WORKING_START_CONFIRMED", 7, 10, 112))
        assertEquals(expected, LivePanelText.of(org.robolectric.RuntimeEnvironment.getApplication(), "WORKING_START_BYPASSED", 7, 10, 112))
        assertEquals(expected, LivePanelText.of(org.robolectric.RuntimeEnvironment.getApplication(), "WORKING", 7, 10, 112))
    }

    @Test fun restAndCompletionKeepTheHeartRate() {
        assertEquals(LivePanelText("휴식 중", "", "", 98), LivePanelText.of(org.robolectric.RuntimeEnvironment.getApplication(), "RESTING", 0, 10, 98))
        assertEquals(LivePanelText("10", "회 완료", "", 98), LivePanelText.of(org.robolectric.RuntimeEnvironment.getApplication(), "SET_COMPLETE", 10, 10, 98))
    }

    @Test fun preparationIsGuidanceWithoutAHeart() {
        assertEquals(LivePanelText("측정 준비 중", "", "흔들림 없이 1.2초 유지", 0), LivePanelText.of(org.robolectric.RuntimeEnvironment.getApplication(), "PREPARING", 0, 10, 98))
    }

    @Test fun theCountShowsOnlyForTheOpenSetOnItsOwnPage() {
        val read = 1 to 2
        assertEquals(true, liveCountVisible(read, pageIndex = 1, resting = false, setCompleted = false))
        assertEquals(false, liveCountVisible(read, pageIndex = 2, resting = false, setCompleted = false))
        assertEquals(false, liveCountVisible(read, pageIndex = 1, resting = true, setCompleted = false))
        assertEquals(false, liveCountVisible(read, pageIndex = 1, resting = false, setCompleted = true))
        assertEquals(false, liveCountVisible(null, pageIndex = 0, resting = false, setCompleted = null))
    }

    @Test fun plainStatusClearsTheLiveCount() {
        val line = LiveLine("", "t")
        line.show(LivePanelText.of(org.robolectric.RuntimeEnvironment.getApplication(), "WORKING", 7, 10, 112))
        line.text = "Watch8 연결 확인 중"
        assertEquals("", line.suffix)
        assertEquals(0, line.heartRate)
    }
}
