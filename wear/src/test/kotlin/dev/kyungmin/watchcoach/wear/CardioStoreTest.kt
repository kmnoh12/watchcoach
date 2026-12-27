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

    @Test fun duplicateCommandsCannotUndoWatchPauseOrRestartFinishedWorkout() {
        val start = CardioCommand(java.util.UUID.randomUUID().toString(), 100, CardioSettings(CardioMachine.STAIRS))
        val current = CardioSession(start.settings, 70.0, start.startedMs, 1000, start.id, revision = start.revision)
        val paused = current.pause(4000).copy(watchSequence = 1)
        assertEquals(paused, paused.apply(start, 5000))
        val resumed = paused.apply(start.copy(revision = 2), 6000)
        assertEquals(0L, resumed.watchSequence)
        assertEquals(4000L, resumed.elapsed(7000))
        val finished = resumed.apply(start.copy(phase = CardioPhase.FINISHED, revision = 3), 8000)
        assertTrue(finished.editing)
        assertEquals(finished, finished.apply(start.copy(revision = 4), 9000))
        assertEquals(finished, CardioSession.decode(finished.encode()))
    }

    @Test fun offlineQueueSurvivesUntilMatchingAck() {
        val context = RuntimeEnvironment.getApplication()
        val store = CardioStore(context)
        val values = CardioSettings(CardioMachine.BIKE)
        val command = CardioCommand(java.util.UUID.randomUUID().toString(), 100, values)
        assertTrue(store.start(command))
        assertFalse(store.start(command))
        assertTrue(store.persist(store.current()!!.finish(60000)))
        val edited = values.copy(watts = 120)
        assertTrue(store.save(edited))
        assertFalse(store.save(edited))
        val restarted = CardioStore(context)
        assertNull(restarted.current())
        assertFalse(restarted.start(command))
        val row = restarted.pending().single()
        assertEquals(edited, row.settings)
        assertNull(row.steps)
        restarted.acknowledge("other")
        assertEquals(row, restarted.pending().single())
        restarted.acknowledge(row.id)
        assertTrue(store.pending().isEmpty())
    }
}
