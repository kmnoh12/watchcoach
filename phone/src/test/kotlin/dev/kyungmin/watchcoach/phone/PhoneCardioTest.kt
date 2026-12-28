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

    @Test fun reconnectAndWatchChangesStayBoundToTheSameSession() {
        val store = PhoneCardio(context)
        val values = CardioSettings(CardioMachine.INCLINE, speedTenths = 42)
        assertTrue(store.start(values))
        assertFalse(store.start(values))
        val start = store.pending().single()
        assertEquals(start, CardioCommand.decode(start.encode()))
        assertEquals(0L, store.current()!!.acknowledgedAt)
        store.receive(start)
        assertTrue(store.current()!!.acknowledgedAt > 0)
        val pause = start.copy(phase = CardioPhase.PAUSED, elapsedMs = 13000, watchSequence = 1)
        store.receive(pause)
        store.receive(start)
        assertEquals(pause, PhoneCardio(context).pending().single())
        store.change(start.id, CardioPhase.RUNNING)
        val resumed = store.pending().single()
        assertEquals(2L, resumed.revision)
        store.receive(pause)
        assertEquals(CardioPhase.RUNNING, store.current()!!.command.phase)
        store.receive(resumed.copy(phase = CardioPhase.FINISHED, watchSequence = 1))
        assertNull(store.current())
        assertTrue(store.pending().isEmpty())
    }

    @Test fun offlineResultIsReplacedOnlyOnceByTheEditedWatchResult() {
        val store = PhoneCardio(context)
        val history = CardioHistory(context)
        assertTrue(store.start(CardioSettings(CardioMachine.BIKE)))
        val start = store.pending().single()
        store.change(start.id, CardioPhase.FINISHED)
        val finish = PhoneCardio(context).pending().single()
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
