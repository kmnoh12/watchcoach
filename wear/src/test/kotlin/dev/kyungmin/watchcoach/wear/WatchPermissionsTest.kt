package dev.kyungmin.watchcoach.wear

import android.Manifest
import android.content.pm.PackageManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The watch asks only for what it reads: heart rate, cardio steps, and notifications for the running workout. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchPermissionsTest {
    @Test fun onlyThePermissionsForMeasuredValuesAreAskedFor() {
        val app = RuntimeEnvironment.getApplication()
        val declared = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions!!.toList()
        assertTrue(Manifest.permission.ACTIVITY_RECOGNITION in declared)
        // The "health" foreground service needs one of its prerequisites; this declared one holds even if heart rate is refused.
        assertTrue(Manifest.permission.HIGH_SAMPLING_RATE_SENSORS in declared)
        assertTrue(Manifest.permission.BODY_SENSORS in declared)

        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            val asked = shadowOf(controller.get()).lastRequestedPermission.requestedPermissions.toList()
            assertEquals(listOf(Manifest.permission.BODY_SENSORS, Manifest.permission.ACTIVITY_RECOGNITION, Manifest.permission.POST_NOTIFICATIONS), asked)
        } finally {
            controller.destroy()
        }
    }
}
