package dev.kyungmin.watchcoach.wear

import android.app.AlertDialog
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog

/** Small round faces: a line refits to its new text, the number dialogs keep everything on screen, words stay whole. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class WatchSmallFaceTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
    private fun start(): Pair<MainActivity, View> {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        return activity to activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
    }
    private fun layout(root: View) {
        val side = root.resources.displayMetrics.widthPixels
        root.measure(View.MeasureSpec.makeMeasureSpec(side, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(side, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, side, side)
    }
    private fun state(phase: String, extras: Intent.() -> Unit = {}) {
        app.sendBroadcast(Intent(WearWorkoutService.ACTION_STATE).setPackage(app.packageName)
            .putExtra("session", "small").putExtra("setId", "set").putExtra("attemptId", "attempt")
            .putExtra("exerciseId", "curl").putExtra("exerciseName", "덤벨 컬").putExtra("paired", true)
            .putExtra("running", true).putExtra("reps", 8).putExtra("targetReps", 12).putExtra("weightKg", 20.0)
            .putExtra("phase", phase).apply(extras))
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun assertWhole(view: TextView) {
        assertEquals("'${view.text}' is cut off", 0, view.layout.getEllipsisCount(0))
    }

    @Config(qualifiers = "ko-rKR-w227dp-h227dp-round-xhdpi") @Test fun aNewNoticeIsFittedAgain() {
        val (_, root) = start()
        val face = views(root).filterIsInstance<WatchWorkoutFace>().single()
        for (phase in listOf("MANUAL_PENDING", "MANUAL_CONFLICT")) { state(phase); layout(root) }
        assertWhole(face.hint)
    }

    @Config(qualifiers = "ko-rKR-w216dp-h216dp-round-xhdpi") @Test fun aNewResultStatusIsFittedAgain() {
        val (activity, root) = start()
        val result = views(root).filterIsInstance<WorkoutResultView>().single()
        result.visibility = View.VISIBLE
        for (status in listOf(R.string.watch_requesting_phone, R.string.watch_check_active_on_phone)) {
            result.bind("12:00", null, activity.getString(status), WatchWorkoutFace.ORANGE, false); layout(root)
        }
        assertWhole(result.note)
    }

    @Config(qualifiers = "de-rDE-w192dp-h192dp-round-xhdpi") @Test fun theNumberDialogFitsASmallFace() {
        val (activity, _) = start()
        state("WORKING")
        MainActivity::class.java.getDeclaredMethod("keypadFor", EditPageView.Field::class.java).apply { isAccessible = true }
            .invoke(activity, EditPageView.Field.WEIGHT)
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        val window = dialog.window!!.decorView
        val side = window.resources.displayMetrics.widthPixels
        window.measure(View.MeasureSpec.makeMeasureSpec(side, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(side, View.MeasureSpec.AT_MOST))
        window.layout(0, 0, side, window.measuredHeight)
        val cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
        val apply = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        assertEquals("the buttons stay in one row", apply.top, cancel.top)
        val input = views(window).filterIsInstance<android.widget.EditText>().single()
        assertTrue("the number is not squeezed: ${input.height} < ${input.lineHeight}", (input.parent as View).height >= input.height && input.height >= input.lineHeight)
    }

    @Config(qualifiers = "ko-rKR-w216dp-h216dp-round-xhdpi") @Test fun theFailureNoticeKeepsKoreanWordsWhole() {
        val (_, root) = start()
        val notice = MainActivity::class.java.getDeclaredField("failureNotice").apply { isAccessible = true }
            .get(root.context) as TextView
        notice.visibility = View.VISIBLE; layout(root)
        val text = notice.text.toString()
        for (line in 0 until notice.layout.lineCount - 1) {
            val end = notice.layout.getLineEnd(line)
            assertTrue("a word is split before '${text.substring(end)}'", text[end - 1].isWhitespace())
        }
    }
}
