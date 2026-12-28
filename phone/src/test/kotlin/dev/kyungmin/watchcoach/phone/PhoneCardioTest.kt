package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneCardioTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun priorRunningSessionRestoresAsOrdinaryTimedExercise() {
        val id = java.util.UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val command = CardioCommand(id, now - 50000, CardioSettings(CardioMachine.INCLINE),
            CardioPhase.PAUSED, 13000)
        context.getSharedPreferences("phone-cardio", 0).edit().putString("active", PhoneCardioRun(command, now).encode()).commit()
        val store = PhoneCardio(context)
        store.migrateActive()
        store.migrateActive()
        val snapshot = SessionStore(context).loadActive().getOrThrow()!!
        assertEquals(id, snapshot.sessionId)
        assertEquals(13000L, SetClock.holdElapsedMs(snapshot, now))
        assertEquals(command.settings, snapshot.plannedSets.single().cardioSettings)
        assertNull(store.current())
        assertEquals(CardioPhase.FINISHED, store.pending().single().phase)
    }

    @Test fun offlineResultIsReplacedOnlyOnceByTheEditedWatchResult() {
        val store = PhoneCardio(context)
        val history = CardioHistory(context)
        val start = CardioCommand(java.util.UUID.randomUUID().toString(), System.currentTimeMillis(), CardioSettings(CardioMachine.BIKE))
        val finish = start.copy(phase = CardioPhase.FINISHED)
        context.getSharedPreferences("phone-cardio", 0).edit().putString("finish:${start.id}", finish.encode()).commit()
        history.provisional(CardioRecord(start.id, start.startedMs, 10000, start.settings, null, 8, null))
        assertEquals(CardioPhase.FINISHED, finish.phase)
        assertEquals(finish, store.pendingFor(start.id))
        assertEquals(start.id, history.load().single().id)
        val result = CardioRecord(start.id, start.startedMs, 40000, start.settings.copy(watts = 110), null, 20, 124)
        assertTrue(history.receive(result))
        store.delivered(result.id)
        assertFalse(history.receive(result))
        assertEquals(listOf(result), history.load())
        assertNull(store.pendingFor(start.id))
        assertTrue(store.pending().isEmpty())
        assertEquals(start.id, WorkoutLogStore(context).load().single().sessionId)
    }
}
