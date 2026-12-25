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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The next set's reps and weight on the wrist follow what was typed there or on the phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NextSetEditTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
    private val service get() = controller.get()
    private var startId = 1
    private var revision = 1L
    private fun field(name: String) = WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun command(type: String, more: Intent.() -> Unit = {}) = service.onStartCommand(Intent().putExtra("command", type)
        .putExtra("session", "next").putExtra("exerciseId", "external_rotation").putExtra("setId", "two").putExtra("attemptId", "try")
        .apply(more), 0, ++startId)
    private fun fromPhone(type: String, reps: Int, kg: Double, more: Intent.() -> Unit = {}) = command(type) {
        putExtra("targetReps", reps); putExtra("weightKg", kg); putExtra("weightUnit", "kg"); putExtra("restRev", if (type == "START") 1L else 2L)
        putExtra("commandRevision", revision++); more()
    }
    private fun rest() {
        fromPhone("START", 10, 40.0)
        fromPhone("REST", 10, 40.0) { putExtra("restEndAtMs", System.currentTimeMillis() + 60_000) }
        assertTrue(field("resting").getBoolean(service))
    }
    private fun edit(reps: Int = -1, kg: Double = Double.NaN) = command("EDIT_SET") { putExtra("which", "NEXT"); putExtra("reps", reps); putExtra("weightKg", kg) }
    private fun shown(): Pair<Int, Double> {
        command("QUERY")
        val state = shadowOf(app).broadcastIntents.last { it.action == WearWorkoutService.ACTION_STATE }
        return state.getIntExtra("targetReps", -1) to state.getDoubleExtra("weightKg", Double.NaN)
    }
    private fun answer(status: WatchWorkoutControlStatus) = WatchWorkoutOutbox(app).pending().forEach {
        command("WORKOUT_CONTROL_ACK") { putExtra("payload", WatchWorkoutControlAck(it.commandId, it.sessionId, it.setId, it.attemptId, status).encode()) }
    }

    @After fun close() { controller.destroy() }

    @Test fun whatIsTypedForTheNextSetStaysOnTheWatch() {
        rest()
        edit(reps = 11); edit(kg = 42.5)
        assertEquals(11 to 42.5, shown())
    }

    @Test fun thePhonesValuesReachTheWatchWithoutAnewRest() {
        rest()
        fromPhone("SYNC", 12, 45.0) { putExtra("syncPhase", "RESTING") }
        assertEquals(12 to 45.0, shown())
    }

    @Test fun anOlderPhoneStateDoesNotUndoAnUnansweredEdit() {
        rest()
        edit(reps = 11); edit(kg = 42.5)
        fromPhone("SYNC", 10, 40.0) { putExtra("syncPhase", "RESTING") }
        assertEquals(11 to 42.5, shown())
    }

    @Test fun aRefusedEditGivesWayToThePhonesValues() {
        rest()
        edit(reps = 11)
        answer(WatchWorkoutControlStatus.STALE)
        fromPhone("SYNC", 10, 40.0) { putExtra("syncPhase", "RESTING") }
        assertEquals(10 to 40.0, shown())
    }

    @Test fun aRefusedEditAsksThePhoneForItsState() {
        rest()
        edit(reps = 11)
        val sent = java.util.Collections.synchronizedList(mutableListOf<String>())
        field("outboundExecutor").set(service, object : java.util.concurrent.ThreadPoolExecutor(1, 1, 0, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue<Runnable>()) {
            override fun execute(command: Runnable) { sent.add(command.javaClass.getDeclaredField("path").apply { isAccessible = true }.get(command) as String) }
        })
        answer(WatchWorkoutControlStatus.STALE)
        assertTrue(sent.toString(), WearSync.PATH_RECONNECT in sent)
    }

    @Test fun anUnansweredNextEditSurvivesTransitionToSet() {
        rest()
        edit(reps = 12); edit(kg = 45.0)
        fromPhone("SET", 10, 40.0) { putExtra("restRev", 3L) }
        assertEquals(12 to 45.0, shown())
    }

    @Test fun anUnansweredCurrentWeightEditSurvivesDuplicateActiveSync() {
        fromPhone("START", 10, 40.0)
        command("EDIT_SET") { putExtra("which", "CURRENT"); putExtra("reps", -1); putExtra("weightKg", 42.5) }
        fromPhone("SYNC", 10, 40.0) { putExtra("syncPhase", "WORKING"); putExtra("restRev", 2L) }
        assertEquals(10 to 42.5, shown())
    }
}
