package dev.kyungmin.watchcoach.wear

import android.app.AlarmManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RestDeadlineWakeTest {
    @Test fun movingDeadlineReplacesWakeupAndCancelReleasesIt() {
        val context = RuntimeEnvironment.getApplication()
        val alarms = context.getSystemService(AlarmManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        val wake = RestDeadlineWake(alarms, power, Handler(Looper.getMainLooper()))
        val shadow = shadowOf(alarms)
        val now = System.currentTimeMillis()
        assertTrue(wake.arm(now + 60_000) {})
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, shadow.scheduledAlarms.single().type)
        val first = shadow.scheduledAlarms.single().triggerAtTime
        assertTrue(wake.arm(now + 90_000) {})
        assertTrue(shadow.scheduledAlarms.single().triggerAtTime - first in 29_900L..30_100L)
        wake.cancel()
        assertTrue(shadow.scheduledAlarms.isEmpty())
    }

    @Test fun shortRestHoldsOnlyTheHandoffAndPauseReleasesIt() {
        val context = RuntimeEnvironment.getApplication()
        val power = context.getSystemService(PowerManager::class.java)
        val wake = RestDeadlineWake(context.getSystemService(AlarmManager::class.java), power, Handler(Looper.getMainLooper()))
        assertTrue(wake.arm(System.currentTimeMillis() + 2_000) {})
        val lock = org.robolectric.shadows.ShadowPowerManager.getLatestWakeLock()
        assertTrue(lock.isHeld)
        wake.cancel(keepHandoff = true)
        assertTrue(lock.isHeld)
        wake.cancel()
        assertFalse(lock.isHeld)
    }
}
