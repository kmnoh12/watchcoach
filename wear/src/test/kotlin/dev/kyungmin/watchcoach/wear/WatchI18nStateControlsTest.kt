package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchI18nStateControlsTest {
    @Test
    fun jogBarUsesShowingCountdownFlagInsteadOfKoreanLiteral() {
        val ctx = RuntimeEnvironment.getApplication()
        val bar = JogBar(ctx)
        bar.showingCountdown = false
        bar.centerLabel = "10s"
        assertEquals("휴식 시간 10초 조절", bar.contentDescription)

        bar.showingCountdown = true
        bar.centerLabel = "0:45"
        assertTrue(bar.contentDescription.toString().contains("0:45"))

        bar.stopwatch = true
        bar.centerLabel = "0:12"
        assertTrue(bar.contentDescription.toString().contains("0:12"))
    }

    @Test
    fun restPillUsesCompletionStyleFlagInsteadOfKoreanLiteral() {
        val ctx = RuntimeEnvironment.getApplication()
        val pill = RestPill(ctx, skip = false)
        pill.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(138, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(78, android.view.View.MeasureSpec.EXACTLY),
        )
        pill.layout(0, 0, 138, 78)
        val fillField = RestPill::class.java.getDeclaredField("fill").apply { isAccessible = true }

        pill.completionStyle = false
        pill.caption = "Done"
        pill.draw(Canvas(Bitmap.createBitmap(138, 78, Bitmap.Config.ARGB_8888)))
        val actionColor = (fillField.get(pill) as android.graphics.Paint).color

        pill.completionStyle = true
        pill.caption = "Done"
        pill.draw(Canvas(Bitmap.createBitmap(138, 78, Bitmap.Config.ARGB_8888)))
        val doneColor = (fillField.get(pill) as android.graphics.Paint).color

        assertEquals(WatchWorkoutFace.YELLOW, actionColor)
        assertEquals(WatchWorkoutFace.SAGE, doneColor)
        assertNotEquals(actionColor, doneColor)
        assertFalse(pill.caption == "완료")
    }

    @Test
    fun restCommandPreservesExerciseNameFromLegacyKoreanOrNewEmptyPhone() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(
                Intent(service, WearWorkoutService::class.java)
                    .putExtra(WearWorkoutService.EXTRA_COMMAND, "START")
                    .putExtra("session", "s-compat")
                    .putExtra("exerciseId", "lat_pull_down")
                    .putExtra("exerciseName", "Lat Pulldown")
                    .putExtra("setIndex", 0)
                    .putExtra("targetReps", 10)
                    .putExtra("restSeconds", 90),
                0,
                1,
            )
            // Legacy Korean phone sends exerciseId="" and exerciseName="휴식"
            service.onStartCommand(
                Intent(service, WearWorkoutService::class.java)
                    .putExtra(WearWorkoutService.EXTRA_COMMAND, "REST")
                    .putExtra("session", "s-compat")
                    .putExtra("exerciseId", "")
                    .putExtra("exerciseName", "휴식")
                    .putExtra("restSeconds", 90),
                0,
                2,
            )
            val nameField = WearWorkoutService::class.java.getDeclaredField("exerciseName").apply { isAccessible = true }
            assertEquals("Lat Pulldown", nameField.get(service))

            // New multilingual phone sends exerciseId="" and exerciseName=""
            service.onStartCommand(
                Intent(service, WearWorkoutService::class.java)
                    .putExtra(WearWorkoutService.EXTRA_COMMAND, "REST")
                    .putExtra("session", "s-compat")
                    .putExtra("exerciseId", "")
                    .putExtra("exerciseName", "")
                    .putExtra("restSeconds", 90),
                0,
                3,
            )
            assertEquals("Lat Pulldown", nameField.get(service))

            // Phone sends REST with next exerciseId + localized name
            service.onStartCommand(
                Intent(service, WearWorkoutService::class.java)
                    .putExtra(WearWorkoutService.EXTRA_COMMAND, "REST")
                    .putExtra("session", "s-compat")
                    .putExtra("exerciseId", "seated_row")
                    .putExtra("exerciseName", "Rudern sitzend")
                    .putExtra("restSeconds", 90),
                0,
                4,
            )
            assertEquals("Rudern sitzend", nameField.get(service))
        } finally {
            controller.destroy()
        }
    }
}
