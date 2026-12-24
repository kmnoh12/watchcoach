package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Looper
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** A counted set the phone never acknowledged belongs to its old session and must not hold up the next workout. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OldCountAndNewWorkoutTest {
    private val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
    private val service get() = controller.get()
    private var startId = 0
    private fun field(name: String) = WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
    private fun command(type: String, session: String, revision: Long, setId: String, attemptId: String) {
        service.onStartCommand(Intent().putExtra("command", type).putExtra("session", session).putExtra("exerciseId", "external_rotation")
            .putExtra("exerciseName", "외회전").putExtra("setId", setId).putExtra("attemptId", attemptId)
            .putExtra("targetReps", 10).putExtra("restSeconds", 90).putExtra("commandRevision", revision), 0, ++startId)
        idle()
    }
    private fun counted(reps: Int) {
        field("measurementReady").set(service, true)
        repeat(reps) { WearWorkoutService::class.java.getDeclaredMethod("recordDetectedRep").apply { isAccessible = true }.invoke(service); idle() }
    }

    @After fun close() { controller.destroy() }

    @Test fun aNewSessionRunsThoughAnOldSessionsCountStillWaits() {
        command("START", "old-session", 1, "set-old", "try-old")
        counted(5)
        command("STOP", "old-session", 2, "set-old", "try-old")
        assertNotNull("the old count is still waiting for its answer", field("pendingCompletion").get(service))
        assertEquals("", field("sessionId").get(service))

        command("START", "new-session", 3, "set-new", "try-new")
        assertEquals("new-session", field("sessionId").get(service))
        command("SET", "new-session", 4, "set-new", "try-new")
        assertEquals("the new set is not blocked by the old count", 4L, field("lastCommandRevision").get(service))
        assertEquals(true, field("running").get(service))
        assertTrue("the old count still waits to be answered", (field("pendingCompletion").get(service) as String).startsWith("2|old-session|"))
    }
}
