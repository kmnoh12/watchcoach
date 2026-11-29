package dev.kyungmin.watchcoach.wear

import android.Manifest
import android.content.Intent
import android.hardware.Sensor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensor
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RestHeartRateTest {
    @Test fun lowersTheRequestedRateOnlyDuringRestAndClearsItAtSessionEnd() {
        val owner = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val service = owner.get()
            shadowOf(service.application).grantPermissions(Manifest.permission.BODY_SENSORS)
            val heart = ShadowSensor.newInstance(Sensor.TYPE_HEART_RATE)
            ReflectionHelpers.setField(heart, "mMaxDelay", 1_500_000)
            ReflectionHelpers.setField(service, "heartRateSensor", heart)
            fun period() = ReflectionHelpers.getField<Int?>(service, "registeredHeartPeriod")
            fun cmd(type: String, rev: Long) = Intent().putExtra("command", type).putExtra("commandRevision", rev)
                .putExtra("session", "heart-rate-rest").putExtra("exerciseId", "dumbbell_curl")
                .putExtra("setId", "set").putExtra("attemptId", "attempt")
            service.onStartCommand(cmd("START", 1), 0, 1)
            assertEquals(200_000, period())
            service.onStartCommand(cmd("REST", 2).putExtra("restEndAtMs", System.currentTimeMillis() + 60_000), 0, 2)
            assertEquals(1_500_000, period())
            service.onStartCommand(cmd("PAUSE", 3), 0, 3)
            assertNull(period())
            service.onStartCommand(cmd("RESUME", 4), 0, 4)
            assertEquals(1_500_000, period())
            service.onStartCommand(cmd("SET", 5).putExtra("setId", "next"), 0, 5)
            assertEquals(200_000, period())
            service.onStartCommand(cmd("STOP", 6).putExtra("setId", "next"), 0, 6)
            assertNull(period())
        } finally { owner.destroy() }
    }
}
