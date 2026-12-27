package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardioHistoryTest {
    @Test fun replayAndDeletionKeepStrengthAndPulseSeparate() {
        val context = RuntimeEnvironment.getApplication()
        val history = CardioHistory(context)
        val row = CardioRecord(UUID.randomUUID().toString(), System.currentTimeMillis(), 600000,
            CardioSettings(CardioMachine.INCLINE), 1200, 99, 130)
        assertTrue(history.receive(row))
        assertFalse(CardioHistory(context).receive(row))
        assertEquals(listOf(row), history.load())
        val summary = row.summary(context)
        assertTrue(summary.contains("10:00"))
        assertFalse(summary.contains("km/h"))
        assertFalse(summary.contains("%"))
        assertEquals(1, WatchOverviewPublisher.snapshot(context).getInt("weekWorkoutCount"))
        assertTrue(WorkoutLogStore(context).load().isEmpty())
        val saved = context.getSharedPreferences("cardio-history", 0).getString(row.id, null)!!
        assertNull(CardioRecord.decode(saved).averageBpm)
        history.delete(listOf(row.id))
        assertFalse(context.getSharedPreferences("cardio-pulse", 0).contains(row.id))
        assertFalse(history.receive(row))
        assertTrue(history.load().isEmpty())
    }
}
