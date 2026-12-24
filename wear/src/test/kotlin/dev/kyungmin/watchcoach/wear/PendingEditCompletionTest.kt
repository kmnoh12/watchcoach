package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Looper
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A weight/rep edit waiting for the phone must not block finishing the set or adjusting its time. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ko-rKR-w216dp-h216dp-round-xhdpi")
class PendingEditCompletionTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun edit(id: String = "edit") = WatchWorkoutControl(id, WatchWorkoutAction.EDIT_SET, "session", "set", "attempt",
        which = "PREVIOUS", reps = 8, seq = 1)
    private fun state(phase: String, hold: Boolean, clockMs: Long) {
        app.sendBroadcast(Intent(WearWorkoutService.ACTION_STATE).setPackage(app.packageName)
            .putExtra("paired", true).putExtra("running", true).putExtra("resting", false).putExtra("paused", false)
            .putExtra("session", "session").putExtra("setId", "set").putExtra("attemptId", "attempt")
            .putExtra("exerciseId", "plank").putExtra("exerciseName", "플랭크").putExtra("setIndex", 0)
            .putExtra("targetReps", 10).putExtra("holdExercise", hold).putExtra("holdTargetSeconds", 60)
            .putExtra("holdElapsedMs", if (hold) 30_000L else -1L)
            .putExtra("setClockRemaining", clockMs).putExtra("setClockTotal", 60_000L).putExtra("phase", phase))
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun submitted(): List<WatchWorkoutControl> {
        val result = mutableListOf<WatchWorkoutControl>()
        while (true) {
            val intent = shadowOf(app).nextStartedService ?: break
            if (intent.getStringExtra("command") == "WORKOUT_CONTROL_SUBMIT")
                result += WatchWorkoutControl.decode(intent.getStringExtra("payload")!!)
        }
        return result
    }
    private fun field(activity: MainActivity, name: String): Any = MainActivity::class.java
        .getDeclaredField(name).apply { isAccessible = true }.get(activity)!!

    @Test fun aPendingEditDoesNotBlockFinishCommands() {
        val outbox = WatchWorkoutOutbox(app)
        val edit = edit()
        assertTrue(outbox.enqueue(edit))
        assertTrue(outbox.enqueue(WatchWorkoutControl("done", WatchWorkoutAction.COMPLETE_MANUAL_SET, "session", "set", "attempt")))
        assertEquals(2, outbox.pending().size)
    }

    @Test fun aPendingEditDoesNotBlockSetTimeAdjust() {
        val outbox = WatchWorkoutOutbox(app)
        assertTrue(outbox.enqueue(edit()))
        assertTrue(outbox.enqueue(WatchWorkoutControl("adjust", WatchWorkoutAction.SET_ADJUST, "session", "set", "attempt", deltaSeconds = 10)))
        assertEquals(2, outbox.pending().size)
    }

    @Test fun otherCompletionCommandsStillNeedTheirOwnSlot() {
        val outbox = WatchWorkoutOutbox(app)
        assertTrue(outbox.enqueue(WatchWorkoutControl("done", WatchWorkoutAction.COMPLETE_MANUAL_SET, "session", "set", "attempt")))
        assertFalse(outbox.enqueue(WatchWorkoutControl("other", WatchWorkoutAction.COMPLETE_OTHER_SIDE, "session", "set", "attempt")))
        assertEquals(1, outbox.pending().size)
    }

    @Test fun watchButtonsWorkWhileAnEditWaits() {
        assertTrue(WatchWorkoutOutbox(app).receivePhoneHello(listOf("1", "phone", "0", "WORKOUT_CONTROL_V1")))
        assertTrue(WatchWorkoutOutbox(app).enqueue(edit()))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val face = field(activity, "face") as WatchWorkoutFace
            state("WORKING", hold = true, clockMs = -1L)
            assertTrue(face.setTiming)
            assertTrue("완료 버튼이 눌려야 한다", face.restPause.isEnabled)
            face.restPause.performClick()
            assertEquals(WatchWorkoutAction.COMPLETE_MANUAL_SET, submitted().single().action)

            state("OTHER_SIDE_WORKING", hold = true, clockMs = -1L)
            face.restPause.performClick()
            assertEquals(WatchWorkoutAction.COMPLETE_OTHER_SIDE, submitted().single().action)

            state("WORKING", hold = false, clockMs = 30_000L)
            val adjust = MainActivity::class.java.getDeclaredMethod("adjustRest", Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
            adjust.invoke(activity, 10)
            assertEquals(WatchWorkoutAction.SET_ADJUST, submitted().single().action)
        } finally { controller.pause().stop().destroy() }
    }
}
