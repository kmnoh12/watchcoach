package dev.kyungmin.watchcoach.wear

import android.content.Intent
import dev.kyungmin.watchcoach.core.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A saved workout keeps what the watch measured for the cardio that was running; a dropped one does not. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardioServiceTest {
    private val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
    private val attempt = java.util.UUID.randomUUID().toString()
    private var startId = 0
    private fun send(type: String, change: Intent.() -> Unit = {}) = controller.get().onStartCommand(Intent()
        .putExtra("command", type).putExtra("session", "run").putExtra("exerciseId", "cardio_incline")
        .putExtra("setId", "cardio").putExtra("attemptId", attempt).putExtra("holdExercise", true)
        .putExtra("cardioSettings", CardioSettings(CardioMachine.INCLINE).encode())
        .putExtra("holdClockValue", System.currentTimeMillis() - 600_000).apply(change), 0, ++startId)
    private fun queued() = RuntimeEnvironment.getApplication().getSharedPreferences("cardio", 0).all
        .filterKeys { it.startsWith("measurement:") }.values.map { CardioMeasurement.decode(it as String) }

    @After fun close() { controller.destroy() }

    @Test fun aSavedEndDeliversTheMeasurement() {
        send("START")
        send("COMPLETE") { putExtra("exerciseId", ""); putExtra("setId", ""); putExtra("attemptId", ""); putExtra("doneAttempts", arrayOf(attempt)) }
        val sent = queued().single()
        assertEquals(listOf("run", "cardio", attempt), listOf(sent.sessionId, sent.setId, sent.attemptId))
        assertTrue(sent.record.elapsedMs >= 600_000)
    }

    @Test fun aDroppedWorkoutOrAnOpenCardioDeliversNothing() {
        send("START")
        send("COMPLETE") { putExtra("doneAttempts", arrayOf("another")) }
        assertTrue(queued().isEmpty())
        send("START") { putExtra("session", "second") }
        send("STOP") { putExtra("session", "second") }
        assertTrue(queued().isEmpty())
    }
}
