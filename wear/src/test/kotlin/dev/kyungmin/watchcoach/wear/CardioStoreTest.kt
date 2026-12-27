package dev.kyungmin.watchcoach.wear

import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardioStoreTest {
    @Test fun pauseRestoreAndEdit() {
        val settings = CardioSettings(CardioMachine.INCLINE)
        val start = CardioSession(settings, 70.0, 100, 1000)
        val paused = start.sample(true, 120).pause(61000)
        val restored = CardioSession.decode(paused.encode())
        assertEquals(60000L, restored.elapsed(100000))
        val done = restored.sample(true, 200).resume(100000).sample(true, 140).finish(160000)
        assertEquals(120000L, done.elapsed(300000))
        assertEquals(2, done.steps)
        assertEquals(130, done.average)
        assertEquals(done, CardioSession.decode(done.encode()))
    }

    @Test fun offlineQueueSurvivesUntilMatchingAck() {
        val context = RuntimeEnvironment.getApplication()
        val store = CardioStore(context)
        val values = CardioSettings(CardioMachine.BIKE)
        assertTrue(store.start(values))
        assertFalse(store.start(values))
        assertTrue(store.persist(store.current()!!.finish(60000)))
        val edited = values.copy(watts = 120)
        assertTrue(store.save(edited))
        assertFalse(store.save(edited))
        val restarted = CardioStore(context)
        assertNull(restarted.current())
        assertEquals(edited, restarted.previous(values.machine))
        val row = restarted.pending().single()
        assertEquals(edited, row.settings)
        assertNull(row.steps)
        restarted.acknowledge("other")
        assertEquals(row, restarted.pending().single())
        restarted.acknowledge(row.id)
        assertTrue(store.pending().isEmpty())
    }
}
