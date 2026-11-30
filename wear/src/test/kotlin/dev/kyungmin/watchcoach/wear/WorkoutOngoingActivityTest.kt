package dev.kyungmin.watchcoach.wear

import android.content.Intent
import androidx.wear.ongoing.SerializationHelper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** WEAR-001: once the watch drops back to the watch face, a running workout must stay reachable in one tap. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkoutOngoingActivityTest {
    @Test fun theWorkoutNotificationIsAnOngoingActivityThatOpensTheWorkoutScreen() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(Intent().putExtra("command", "START").putExtra("session", "ongoing")
                .putExtra("exerciseId", "external_rotation").putExtra("commandRevision", 1L), 0, 1)
            val notification = requireNotNull(shadowOf(service).lastForegroundNotification)
            assertTrue(SerializationHelper.hasOngoingActivity(notification))
            assertEquals(android.app.Notification.CATEGORY_WORKOUT, notification.category)
            val opened = shadowOf(requireNotNull(notification.contentIntent)).savedIntent
            assertEquals(MainActivity::class.java.name, opened.component?.className)
        } finally { controller.destroy() }
    }
}
