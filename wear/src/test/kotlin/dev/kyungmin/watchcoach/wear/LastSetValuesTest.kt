package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Looper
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

/** The rest screen's "set just finished" edits what was saved for that set, whatever the screen itself saw. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LastSetValuesTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private var controller: ServiceController<WearWorkoutService> = Robolectric.buildService(WearWorkoutService::class.java).create()
    private val service get() = controller.get()
    private var startId = 1
    private fun field(name: String) = WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun rep(times: Int) = repeat(times) { WearWorkoutService::class.java.getDeclaredMethod("recordDetectedRep").apply { isAccessible = true }.invoke(service) }
    private fun command(type: String, set: String = "one", more: Intent.() -> Unit = {}) = service.onStartCommand(Intent().putExtra("command", type)
        .putExtra("session", "last").putExtra("exerciseId", "external_rotation").putExtra("setId", set).putExtra("attemptId", "try-$set")
        .putExtra("targetReps", 10).putExtra("weightKg", 30.0).apply(more), 0, ++startId)
    private fun finishOneSet() {
        command("START"); field("measurementReady").set(service, true)
        rep(10)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3_100))
        rest()
    }
    private fun rest(more: Intent.() -> Unit = {}) = command("REST", "two") { putExtra("restEndAtMs", System.currentTimeMillis() + 60_000); more() }
    private fun state(): Intent {
        command("QUERY", "two")
        return shadowOf(app).broadcastIntents.last { it.action == WearWorkoutService.ACTION_STATE }
    }
    /** A screen made only now, after the set, as when the watch app is opened again. */
    private fun tap(field: EditPageView.Field, delta: Int): List<Intent> {
        val ui = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = ui.get()
            app.sendBroadcast(Intent(state()).setPackage(app.packageName))
            shadowOf(Looper.getMainLooper()).idle()
            MainActivity::class.java.getDeclaredField("restEditSegment").apply { isAccessible = true }.set(activity, 0)
            while (shadowOf(app).nextStartedService != null) Unit
            MainActivity::class.java.getDeclaredMethod("editValue", EditPageView.Field::class.java, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(activity, field, delta)
            return generateSequence { shadowOf(app).nextStartedService }.filter { it.getStringExtra("command") == "EDIT_SET" }.toList()
        } finally { ui.destroy() }
    }

    @After fun close() { controller.destroy() }

    @Test fun plusOnAScreenOpenedAfterTheSetAddsToTheFinishedSet() {
        finishOneSet()
        assertEquals(11, tap(EditPageView.Field.REPS, 1).single().getIntExtra("reps", -1))
        assertEquals(31.0, tap(EditPageView.Field.WEIGHT, 1).single().getDoubleExtra("weightKg", 0.0), 0.0)
    }

    @Test fun theSecondTapContinuesFromTheFirstAlsoAfterARestart() {
        finishOneSet()
        command("EDIT_SET", "two") { putExtra("which", "PREVIOUS"); putExtra("reps", 11); putExtra("weightKg", Double.NaN) }
        controller.destroy()
        controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        assertEquals(12, tap(EditPageView.Field.REPS, 1).single().getIntExtra("reps", -1))
    }

    @Test fun aSetTheWatchNeverSawFinishCannotBeChangedByPlusAndMinus() {
        command("START"); rest() // finished on the phone
        assertTrue(field("resting").getBoolean(service))
        assertTrue(tap(EditPageView.Field.REPS, 1).isEmpty())
        assertTrue(tap(EditPageView.Field.WEIGHT, 1).isEmpty())
    }

    @Test fun thePhonesSavedValuesWinOverTheWatchsOwn() {
        finishOneSet()
        rest { putExtra("lastSetReps", 8); putExtra("lastSetWeight", "27.5") }
        assertEquals(9, tap(EditPageView.Field.REPS, 1).single().getIntExtra("reps", -1))
    }

    @Test fun aLaterRestForAnotherSetForgetsTheWatchsOwnValues() {
        finishOneSet()
        command("REST", "three") { putExtra("restEndAtMs", System.currentTimeMillis() + 60_000) }
        assertEquals(-1, state().getIntExtra("doneReps", 0))
    }

    @Test fun aRestNamingADifferentUncountedSetForgetsTheWatchsOwnValues() {
        command("START"); field("measurementReady").set(service, true)
        rep(10)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3_100))
        // Before REST for "two" arrived, the phone checked off "two" without reps and sent REST for "three".
        command("REST", "three") {
            putExtra("restEndAtMs", System.currentTimeMillis() + 60_000)
            putExtra("lastSetId", "two")
            putExtra("lastSetAttemptId", "try-two")
        }
        assertEquals(-1, state().getIntExtra("doneReps", 0))
        assertFalse(state().getBooleanExtra("doneWeightKnown", true))
        assertTrue(tap(EditPageView.Field.REPS, 1).isEmpty())
    }
}
