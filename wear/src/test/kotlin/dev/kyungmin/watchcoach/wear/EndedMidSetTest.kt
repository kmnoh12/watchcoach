package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Looper
import dev.kyungmin.watchcoach.core.WearSync
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** The phone ends the workout right after the last rep, before the quiet that closes the set: the count still goes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EndedMidSetTest {
    private val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
    private val service get() = controller.get()
    private var startId = 0
    private fun field(name: String) = WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
    private fun command(type: String, session: String = "ending") {
        service.onStartCommand(Intent().putExtra("command", type).putExtra("session", session).putExtra("exerciseId", "external_rotation")
            .putExtra("setId", "set-$session").putExtra("attemptId", "try").putExtra("targetReps", 10), 0, ++startId)
        idle()
    }
    private fun counted(reps: Int) {
        command("START")
        field("measurementReady").set(service, true)
        repeat(reps) { WearWorkoutService::class.java.getDeclaredMethod("recordDetectedRep").apply { isAccessible = true }.invoke(service); idle() }
    }
    private fun completion() = (field("pendingCompletion").get(service) as String?)?.let(WearSync::parse)

    @After fun close() { controller.destroy() }

    @Test fun aStopSendsTheCountAsOfTheLastRep() {
        counted(5)
        val lastRepBy = System.currentTimeMillis()
        Thread.sleep(1_200)
        command("STOP")
        val sent = requireNotNull(completion()) { "the counted reps were dropped" }
        assertEquals("5", sent[5]); assertEquals("SET_COMPLETE", sent[9]); assertEquals("set-ending", sent[17])
        assertTrue("sent with the time of the last rep", sent[11].toLong() <= lastRepBy)
        assertEquals("", field("sessionId").get(service))
    }

    @Test fun aPausedSetGoesToo() {
        counted(3)
        command("PAUSE")
        command("COMPLETE")
        assertEquals("3", requireNotNull(completion())[5])
    }

    @Test fun aNewWorkoutPushingTheSetAwayStillSendsIt() {
        counted(4)
        val sent = java.util.Collections.synchronizedList(mutableListOf<String>())
        @Suppress("UNCHECKED_CAST")
        val keys = field("pendingDeliveryKeys").get(service) as MutableSet<String>
        field("outboundExecutor").set(service, object : java.util.concurrent.ThreadPoolExecutor(1, 1, 0,
            java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue<Runnable>()) {
            override fun execute(command: Runnable) { sent.addAll(keys) }
        })
        command("START", "next")
        assertTrue("$sent", sent.any { "SET_COMPLETE" in it && "set-ending" in it })
    }

    @Test fun nothingCountedSendsNothing() {
        counted(0)
        command("STOP")
        assertNull(completion())
    }
}
