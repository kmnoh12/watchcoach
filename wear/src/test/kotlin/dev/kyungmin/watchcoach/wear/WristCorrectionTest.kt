package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Looper
import dev.kyungmin.watchcoach.core.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.time.Duration

/** A count or weight typed on the wrist is what the phone gets, also when the set then ends on its own. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WristCorrectionTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val service get() = controller.get()
    private var controller: ServiceController<WearWorkoutService> = Robolectric.buildService(WearWorkoutService::class.java).create()
    private var startId = 1
    private fun field(name: String) = WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun rep(times: Int = 1) = repeat(times) { WearWorkoutService::class.java.getDeclaredMethod("recordDetectedRep").apply { isAccessible = true }.invoke(service) }
    private fun command(type: String, more: Intent.() -> Unit = {}) = service.onStartCommand(Intent().putExtra("command", type).putExtra("session", "wrist")
        .putExtra("exerciseId", "external_rotation").putExtra("setId", "set").putExtra("attemptId", "try").putExtra("targetReps", 10).apply(more), 0, ++startId)
    private fun begin() { command("START"); field("measurementReady").set(service, true) }
    private fun quiet(ms: Long = 7_500) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun manual() = ManualSetOutbox(app).pending()

    /** What the editor page does for one tap on + or − while the set runs. */
    private fun tap(delta: Int) {
        val ui = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            val activity = ui.get()
            fun put(name: String, value: Any?) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.set(activity, value)
            put("sessionId", "wrist"); put("setId", "set"); put("attemptId", "try"); put("exerciseId", "external_rotation")
            put("running", true); put("resting", false); put("reps", field("reps").getInt(service))
            MainActivity::class.java.getDeclaredMethod("editValue", EditPageView.Field::class.java, Int::class.javaPrimitiveType).apply { isAccessible = true }
                .invoke(activity, EditPageView.Field.REPS, delta)
        } finally { ui.destroy() }
    }

    @After fun close() { controller.destroy() }

    @Test fun aCountTypedDuringTheSetIsSentWhenTheSetEndsByItself() {
        begin(); rep(8)
        command("COUNTING_PAUSE"); tap(1); tap(1); command("COUNTING_RESUME")
        quiet()
        assertFalse(field("running").getBoolean(service))
        assertEquals(listOf(10), manual().map { it.performedReps })
        assertEquals(ManualSetOperation.COMPLETE, manual().single().operation)
        assertNull("the measured count must not compete with the typed one", field("pendingCompletion").get(service))
        assertEquals(10, field("reps").getInt(service))
    }

    @Test fun repsDoneAfterTheCorrectionAreAddedToIt() {
        begin(); rep(5)
        command("COUNTING_PAUSE"); tap(-1); command("COUNTING_RESUME")
        rep(3); quiet()
        assertEquals(listOf(7), manual().map { it.performedReps })
    }

    @Test fun theCorrectionSurvivesARestartOfTheWatchApp() {
        begin(); rep(8)
        command("COUNTING_PAUSE"); tap(2); command("COUNTING_RESUME")
        controller.destroy()
        controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        assertEquals(8, field("reps").getInt(service))
        field("recoveryQuiet").set(service, null)
        WearWorkoutService::class.java.getDeclaredMethod("completeSet", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(service, false)
        assertEquals(listOf(10), manual().map { it.performedReps })
    }

    private fun shownReps(): Int {
        command("QUERY")
        return shadowOf(app).broadcastIntents.last { it.action == WearWorkoutService.ACTION_STATE }.getIntExtra("reps", -1)
    }

    @Test fun thePhonesCorrectionIsNotAddedTwiceToACountSentByTheSetEnd() {
        begin(); rep(8)
        field("repAdjustment").set(service, 2) // the phone's + twice, already on the wrist screen
        WristCount(app).set("wrist", "set", "try", 11, 10)
        assertEquals(10, shownReps())
        quiet()
        assertEquals(listOf(11), manual().map { it.performedReps })
        assertEquals(11, shownReps())
        field("repAdjustment").set(service, 2) // the phone says it again before the count reaches it
        assertEquals(11, shownReps())
        controller.destroy()
        controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        assertEquals(11, shownReps())
    }

    @Test fun aWeightEditTellsThePhoneHowLongAgoItWasTyped() {
        begin()
        command("REST") { putExtra("restEndAtMs", System.currentTimeMillis() + 60_000) }
        command("EDIT_SET") { putExtra("which", "PREVIOUS"); putExtra("reps", -1); putExtra("weightKg", 40.0) }
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(90))
        val row = WatchWorkoutOutbox(app).pending().single()
        val sent = WireCodec.decode(WatchWorkoutOutbox(app).payload(row))
        assertEquals(90_000L, sent.payload.getValue("ageMs").toLong())
        assertEquals("the command itself is unchanged", row, WatchWorkoutControl.decode(WatchWorkoutOutbox(app).payload(row)))
    }

    @Test fun aTimedSetsFinishSaysHowLongAgoItWasTapped() {
        val outbox = WatchWorkoutOutbox(app)
        val command = WatchWorkoutControl("finish", WatchWorkoutAction.COMPLETE_MANUAL_SET, "wrist", "set", "try")
        assertTrue(outbox.enqueue(command))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(300))
        assertEquals(300_000L, WatchWorkoutControl.ageMs(outbox.payload(command)))
    }

    @Test fun aSetWithoutACorrectionStillSendsTheMeasuredCount() {
        begin(); rep(8); quiet()
        assertTrue(manual().isEmpty())
        assertEquals("8", WearSync.parse(field("pendingCompletion").get(service) as String)[5])
    }

    @Test fun quickTapsCarryTheirOrderSoARetriedOneCannotWin() {
        begin()
        command("REST") { putExtra("restEndAtMs", System.currentTimeMillis() + 60_000) }
        listOf(9, 10, 11).forEach { reps -> command("EDIT_SET") { putExtra("which", "PREVIOUS"); putExtra("reps", reps); putExtra("weightKg", Double.NaN) } }
        val edits = WatchWorkoutOutbox(app).pending()
        assertEquals(listOf(9, 10, 11), edits.map { it.reps })
        assertTrue(edits.toString(), edits.map { it.seq }.zipWithNext().all { (a, b) -> b > a } && edits.first().seq > 0)
        // A refused count edit is not a refused rest change of the same number.
        val refused = edits.first()
        WatchWorkoutOutbox(app).acknowledge(WatchWorkoutControlAck(refused.commandId, refused.sessionId, refused.setId, refused.attemptId, WatchWorkoutControlStatus.STALE))
        assertFalse(WatchWorkoutOutbox(app).restRefused("wrist", refused.seq))
    }

    /** The phone finished and started another workout while the last count was still waiting for the link. */
    @Test fun anUndeliveredCountIsSentBeforeTheNextWorkoutReplacesIt() {
        begin(); rep(8); quiet()
        val count = field("pendingCompletion").get(service) as String
        val sent = java.util.Collections.synchronizedList(mutableListOf<Any?>())
        field("outboundExecutor").set(service, object : java.util.concurrent.ThreadPoolExecutor(1, 1, 0, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue<Runnable>()) {
            override fun execute(command: Runnable) { sent.add((field("pendingDeliveryKeys").get(service) as Set<*>).toList()) }
        })
        (field("pendingDeliveryKeys").get(service) as MutableSet<*>).clear()
        service.onStartCommand(Intent().putExtra("command", "START").putExtra("session", "another").putExtra("exerciseId", "external_rotation")
            .putExtra("setId", "other").putExtra("attemptId", "other").putExtra("commandRevision", 5L), 0, ++startId)
        assertEquals("another", field("sessionId").get(service))
        assertTrue(sent.toString(), sent.any { (it as List<*>).any { key -> key.toString().endsWith(count) } })
    }

    /** The battery died: another boot, the clock of the sensors starts again. */
    private fun rebootWatch() {
        controller.destroy()
        val name = "workout-runtime"
        val state = org.json.JSONObject(app.getSharedPreferences(name, 0).getString("state", null)!!).put("bootCount", 99).put("runtimeElapsedMs", 9_999_999_999L)
        app.getSharedPreferences(name, 0).edit().putString("state", state.toString()).commit()
        controller = Robolectric.buildService(WearWorkoutService::class.java).create()
    }

    @Test fun aDeadBatteryKeepsTheCountedRepsAndTheSet() {
        begin(); rep(6); rebootWatch()
        assertEquals(6, field("reps").getInt(service)); assertEquals("set", field("setId").get(service)); assertEquals("try", field("attemptId").get(service))
        assertTrue(field("running").getBoolean(service))
    }

    @Test fun aDeadBatteryAfterTheSetStillDeliversTheSameCompletion() {
        begin(); rep(8); quiet()
        val count = field("pendingCompletion").get(service) as String
        rebootWatch()
        assertEquals(count, field("pendingCompletion").get(service)); assertFalse(field("running").getBoolean(service))
    }
}
