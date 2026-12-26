package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchWorkoutUiTest {
    private fun texts(view: View): List<TextView> = (if (view is TextView) listOf(view) else emptyList()) +
        (if (view is ViewGroup) (0 until view.childCount).flatMap { texts(view.getChildAt(it)) } else emptyList())
    private fun dispatched(): Intent {
        val app = shadowOf(RuntimeEnvironment.getApplication())
        while (true) {
            val intent = app.nextStartedService ?: error("No workout request dispatched")
            if (intent.getStringExtra("command") == "WORKOUT_CONTROL_SUBMIT") return intent
        }
    }
    @Test fun preparedRoutineNeverAddsACompetingWatchStartButton() {
        val app = RuntimeEnvironment.getApplication()
        val offer = WatchWorkoutOffer("session", "수동 루틴", "레그 프레스", "set", "attempt", "a".repeat(64), Long.MAX_VALUE)
        WatchWorkoutOutbox(app).receiveOffer(offer.encode())
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        assertFalse(texts(controller.get().window.decorView).any { it.text.contains("워치에서 루틴 시작") || it.text == "운동 시작" })
        assertTrue(WatchWorkoutOutbox(app).pending().isEmpty())
        assertTrue(texts(controller.get().window.decorView).any { it.text == "이번 주 운동" })
        assertFalse(texts(controller.get().window.decorView).any { it.text.contains("스마트폰 연결 대기") })
        controller.pause().stop().destroy()
    }
    @Test fun preparingASetNeverShowsAPhoneViewingQuestion() {
        val app = RuntimeEnvironment.getApplication()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        app.sendBroadcast(Intent(WearWorkoutService.ACTION_STATE).setPackage(app.packageName)
            .putExtra("session", "session").putExtra("setId", "set-2").putExtra("attemptId", "attempt-2")
            .putExtra("exerciseId", "dumbbell_curl").putExtra("exerciseName", "덤벨 컬")
            .putExtra("running", true).putExtra("resting", false).putExtra("phase", "PREPARING")
            .putExtra("reps", 0).putExtra("targetReps", 10))
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(dialog == null || !dialog.isShowing)
        assertTrue(texts(controller.get().window.decorView).any { it.text == "준비" })
        controller.pause().stop().destroy()
    }

    @Test fun previousCountIsNotShownBetweenRestCompletionAndTheNextSet() {
        val app = RuntimeEnvironment.getApplication()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        app.sendBroadcast(Intent(WearWorkoutService.ACTION_STATE).setPackage(app.packageName)
            .putExtra("session", "session").putExtra("setId", "set-2").putExtra("attemptId", "attempt-2")
            .putExtra("exerciseId", "dumbbell_curl").putExtra("exerciseName", "덤벨 컬")
            .putExtra("running", false).putExtra("resting", false).putExtra("phase", "READY")
            .putExtra("reps", 12).putExtra("targetReps", 10))
        shadowOf(Looper.getMainLooper()).idle()
        val values = texts(activity.window.decorView).map { it.text.toString() }
        assertFalse("The finished set's 12 must not appear as the next set's count", values.contains("12"))
        assertTrue(values.contains("준비"))
        controller.pause().stop().destroy()
    }

    @Test fun nextButtonCarriesTheDisplayedNextSetIdentityAndDoesNotInventACompletionCount() {
        val app = RuntimeEnvironment.getApplication()
        WatchWorkoutOutbox(app).receivePhoneHello(listOf("1", "phone", "0", "WORKOUT_CONTROL_V1"))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        app.sendBroadcast(Intent(WearWorkoutService.ACTION_STATE).setPackage(app.packageName)
            .putExtra("session", "session").putExtra("setId", "next-set").putExtra("attemptId", "next-attempt")
            .putExtra("exerciseId", "leg_press").putExtra("exerciseName", "레그 프레스")
            .putExtra("running", false).putExtra("resting", true).putExtra("phase", "RESTING"))
        shadowOf(Looper.getMainLooper()).idle()
        fun pills(view: android.view.View): List<RestPill> = (if (view is RestPill) listOf(view) else emptyList()) +
            if (view is android.view.ViewGroup) (0 until view.childCount).flatMap { pills(view.getChildAt(it)) } else emptyList()
        // The skip button on the rest screen carries the next set's identity.
        pills(activity.window.decorView).single { it.contentDescription == "건너뛰기" }.performClick()
        val command = WatchWorkoutControl.decode(dispatched().getStringExtra("payload")!!)
        assertEquals(WatchWorkoutAction.NEXT_SET, command.action)
        assertEquals("next-set", command.setId)
        assertEquals("next-attempt", command.attemptId)
        assertNull(command.planHash)
        assertFalse(WireCodec.decode(command.encode()).payload.containsKey("performedReps"))
        controller.pause().stop().destroy()
    }

    @Test fun watchDistinguishesPrepProgressEditPauseDisconnectAndSensorErrorQuietly() {
        val app = RuntimeEnvironment.getApplication()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        fun <T> field(obj: Any, name: String): T = obj.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(obj) as T
        val face: WatchWorkoutFace = field(activity, "face")
        val editPage: EditPageView = field(activity, "editPage")
        val restRing: View = field(activity, "restRing")
        val pager: WatchPager = field(activity, "pager")

        // 1) Preparation progress fills the rim ring without extra text.
        app.sendBroadcast(Intent(WearWorkoutService.ACTION_STATE).setPackage(app.packageName)
            .putExtra("session", "s").putExtra("setId", "set-1").putExtra("attemptId", "a-1")
            .putExtra("exerciseId", "dumbbell_curl").putExtra("exerciseName", "덤벨 컬")
            .putExtra("paired", true).putExtra("running", true).putExtra("phase", "PREPARING")
            .putExtra("reps", 0).putExtra("targetReps", 10)
            .putExtra("preparationHoldMs", 1_000L).putExtra("preparationHoldTargetMs", 2_000L))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0.5f, field<Float?>(restRing, "preparationProgress")!!, 0.01f)
        assertFalse(face.disconnectedMark)

        // 2) Opening the editor pauses auto counting and sets the quiet pause mark on EditPageView.
        app.sendBroadcast(Intent(WearWorkoutService.ACTION_STATE).setPackage(app.packageName)
            .putExtra("session", "s").putExtra("setId", "set-1").putExtra("attemptId", "a-1")
            .putExtra("exerciseId", "dumbbell_curl").putExtra("exerciseName", "덤벨 컬")
            .putExtra("paired", true).putExtra("running", true).putExtra("phase", "WORKING")
            .putExtra("reps", 4).putExtra("targetReps", 10).putExtra("countingPaused", true))
        pager.show(-1)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(editPage.countingPaused)
        pager.show(0)

        // 3) Disconnected active workout turns on the quiet amber mark beside the clock.
        app.sendBroadcast(Intent(WearWorkoutService.ACTION_STATE).setPackage(app.packageName)
            .putExtra("session", "s").putExtra("setId", "set-1").putExtra("attemptId", "a-1")
            .putExtra("exerciseId", "dumbbell_curl").putExtra("exerciseName", "덤벨 컬")
            .putExtra("paired", false).putExtra("running", true).putExtra("phase", "WORKING")
            .putExtra("reps", 4).putExtra("targetReps", 10))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(face.disconnectedMark)

        // 4) Sensor error activates the red rim cue while preserving manual entry and keeping normal manual distinct.
        app.sendBroadcast(Intent(WearWorkoutService.ACTION_STATE).setPackage(app.packageName)
            .putExtra("session", "s").putExtra("setId", "set-1").putExtra("attemptId", "a-1")
            .putExtra("exerciseId", "dumbbell_curl").putExtra("exerciseName", "덤벨 컬")
            .putExtra("paired", true).putExtra("running", true).putExtra("phase", "WORKING")
            .putExtra("reps", 4).putExtra("targetReps", 10).putExtra("sensorLost", true))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(field<Boolean>(restRing, "sensorError"))

        app.sendBroadcast(Intent(WearWorkoutService.ACTION_STATE).setPackage(app.packageName)
            .putExtra("session", "s").putExtra("setId", "set-2").putExtra("attemptId", "a-2")
            .putExtra("exerciseId", "leg_press").putExtra("exerciseName", "레그 프레스")
            .putExtra("paired", true).putExtra("running", true).putExtra("phase", "WORKING")
            .putExtra("reps", 4).putExtra("targetReps", 10).putExtra("manualRequired", true).putExtra("sensorLost", false))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(field<Boolean>(restRing, "sensorError"))
        controller.pause().stop().destroy()
    }
}
