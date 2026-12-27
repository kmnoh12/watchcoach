package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A rest that ended without the phone: the next set has no count yet, not even the previous set's. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReadyScreenCountTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun ready(): MainActivity {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        app.sendBroadcast(Intent(WearWorkoutService.ACTION_STATE).setPackage(app.packageName).putExtra("paired", true)
            .putExtra("session", "ready").putExtra("exerciseId", "external_rotation").putExtra("setId", "two").putExtra("attemptId", "try")
            .putExtra("setIndex", 1).putExtra("targetReps", 10).putExtra("reps", 10).putExtra("phase", "READY"))
        shadowOf(Looper.getMainLooper()).idle()
        while (shadowOf(app).nextStartedService != null) Unit
        return activity
    }
    private fun call(activity: MainActivity, name: String) = MainActivity::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(activity)
    private fun editor(activity: MainActivity) = MainActivity::class.java.getDeclaredField("editPage").apply { isAccessible = true }.get(activity) as EditPageView
    private fun submitted() = generateSequence { shadowOf(app).nextStartedService }.any { it.getStringExtra("command") == "MANUAL_SUBMIT" }

    @Test fun theFinishButtonAsksForACountInsteadOfOfferingThePreviousOne() {
        val activity = ready()
        assertNull(call(activity, "displayedCount"))
        assertEquals(app.getString(R.string.watch_enter_reps), editor(activity).finish.text.toString())
        call(activity, "finishCurrentSet")
        assertFalse(submitted())
    }

    @Test fun plusStartsFromNothing() {
        val activity = ready()
        MainActivity::class.java.getDeclaredMethod("editValue", EditPageView.Field::class.java, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(activity, EditPageView.Field.REPS, 1)
        assertEquals(1, call(activity, "displayedCount"))
    }

    @Test fun keypadEditOnReadyScreenStartsMeasuredFromZero() {
        val activity = ready()
        MainActivity::class.java.getDeclaredMethod("showManualCount", Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(activity, true)
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        val input = shadowOf(dialog).view.let { view ->
            (view as android.view.ViewGroup).let { row -> (0 until row.childCount).map(row::getChildAt).filterIsInstance<android.widget.EditText>().single() }
        }
        input.setText("4")
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        // When the next set starts (measured=0 -> 3), those 3 reps must add to 4 instead of being swallowed by the old set's 10.
        assertEquals(7, WristCount(app).get("ready", "two", "try", 3))
    }
}
