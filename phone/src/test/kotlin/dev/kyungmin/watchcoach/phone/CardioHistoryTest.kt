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
    @Test fun oldPulseAndDeletionReceiptsSurviveMigration() {
        val context = RuntimeEnvironment.getApplication()
        val row = CardioRecord(UUID.randomUUID().toString(), 1700000000000, 42000,
            CardioSettings(CardioMachine.STAIRS), 75, 15, 121)
        val deleted = UUID.randomUUID().toString()
        context.getSharedPreferences("cardio-history", 0).edit()
            .putString(row.id, row.copy(averageBpm = null).encode()).putString(deleted, "").commit()
        context.getSharedPreferences("cardio-pulse", 0).edit().putInt(row.id, 121).commit()
        val store = CardioHistory(context)
        store.migrate()
        store.migrate()
        assertEquals(listOf(row), store.load())
        assertFalse(store.receive(row.copy(id = deleted)))
        assertEquals(1, WorkoutLogStore(context).load().size)
    }

    @Test fun anUnreadableOldRowIsKeptAndDoesNotStopTheAppOrTheOtherRows() {
        val context = RuntimeEnvironment.getApplication()
        val row = CardioRecord(UUID.randomUUID().toString(), 1700000000000, 42000,
            CardioSettings(CardioMachine.STAIRS), 75, 15, 121)
        val old = context.getSharedPreferences("cardio-history", 0)
        old.edit().putString("broken", "not a record").putString(row.id, row.encode()).commit()
        org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup()
        assertEquals(listOf(row), CardioHistory(context).load())
        assertEquals(mapOf("broken" to "not a record"), old.all)
    }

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
        assertEquals(row.id, WorkoutLogStore(context).load().single().sessionId)
        assertEquals(row, FinishedWorkoutStore(context).allEvidence().single().snapshot.plannedSets.single().cardioRecord)
        FinishedWorkoutStore(context).delete(row.id)
        assertFalse(history.receive(row))
        assertTrue(history.load().isEmpty())
    }
}
