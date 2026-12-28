package dev.kyungmin.watchcoach.phone

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkoutVitalsStoreTest {
    @Test fun keepsFreshHeartRateImmediatelyAfterSwitchingToRest() {
        val store = WorkoutVitalsStore(ApplicationProvider.getApplicationContext())
        store.receive("1|short-transition|10000000000|100|0|3|WORKING", 10_000)
        store.receive("1|short-transition|11000000000|154|0|3|RESTING", 11_000)
        store.receive("1|short-transition|11500000000|190|0|3|RESTING", 11_500)
        store.receive("1|short-transition|16000000000|150|0|3|RESTING", 16_000)

        val summary = store.summary("short-transition", 10_000, 16_000)

        assertEquals(listOf(100, 154, 150), summary.points.map { it.bpm })
        assertEquals(145.0, requireNotNull(summary.average), 0.0)
        assertEquals(154, summary.maximum)
    }
}
