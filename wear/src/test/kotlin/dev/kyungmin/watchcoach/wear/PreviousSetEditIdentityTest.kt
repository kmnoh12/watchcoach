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

/** A count edited for the just-finished set names that set, so a later checked set on the phone cannot take it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PreviousSetEditIdentityTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
    private val service get() = controller.get()
    private var startId = 1
    private var revision = 1L
    private fun command(type: String, more: Intent.() -> Unit = {}) = service.onStartCommand(Intent().putExtra("command", type)
        .putExtra("session", "prev").putExtra("exerciseId", "external_rotation").putExtra("setId", "b1").putExtra("attemptId", "try-b1")
        .apply(more), 0, ++startId)
    private fun fromPhone(type: String, more: Intent.() -> Unit = {}) = command(type) {
        putExtra("targetReps", 10); putExtra("weightKg", 40.0); putExtra("weightUnit", "kg"); putExtra("restEndAtMs", System.currentTimeMillis() + 60_000)
        putExtra("restRev", if (type == "START") 1L else 2L); putExtra("commandRevision", revision++); more()
    }
    private fun restWithLastSet(named: Boolean) {
        fromPhone("START")
        fromPhone("REST") {
            putExtra("lastSetReps", 8); putExtra("lastSetWeight", "30.0")
            if (named) { putExtra("lastSetId", "a3"); putExtra("lastSetAttemptId", "try-a3") }
        }
    }
    private fun editPreviousReps(reps: Int) = command("EDIT_SET") {
        putExtra("which", "PREVIOUS"); putExtra("reps", reps); putExtra("weightKg", Double.NaN)
    }
    @After fun close() { controller.destroy() }

    @Test fun aPreviousSetEditCarriesTheSetItWasTypedFor() {
        restWithLastSet(named = true)
        editPreviousReps(12)
        val edit = WatchWorkoutOutbox(app).pending().single { it.action == WatchWorkoutAction.EDIT_SET }
        assertEquals("a3", edit.editSetId)
        assertEquals("try-a3", edit.editAttemptId)
    }

    @Test fun anOlderPhoneWithoutASetNameKeepsTheOldBehaviour() {
        restWithLastSet(named = false)
        editPreviousReps(12)
        val edit = WatchWorkoutOutbox(app).pending().single { it.action == WatchWorkoutAction.EDIT_SET }
        assertNull(edit.editSetId)
        assertNull(edit.editAttemptId)
    }
}
