package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.LiveStairs
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveStairsStateTest {
    @Test fun onlyNewerStepsReplaceWhatIsShown() {
        val one = LiveStairs("run").plus(listOf(1, 1))
        val two = one.plus(listOf(0))
        listOf(two.encode(), one.encode(), "nonsense", two.encode()).forEach(LiveStairsState::receive)
        assertEquals(two, LiveStairsState.latest)
        LiveStairsState.receive(LiveStairs("next").encode())
        assertEquals(LiveStairs("next"), LiveStairsState.latest)
    }
}
