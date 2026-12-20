package dev.kyungmin.watchcoach.wear

import android.Manifest
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorManager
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
    @Test fun keepsOneContinuousHeartSensorRegistrationAcrossSetAndRestAndClearsOnPauseAndStop() {
        val owner = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val service = owner.get()
            shadowOf(service.application).grantPermissions(Manifest.permission.BODY_SENSORS)
            val heart = ShadowSensor.newInstance(Sensor.TYPE_HEART_RATE)
            ReflectionHelpers.setField(heart, "mMaxDelay", 1_500_000)
            ReflectionHelpers.setField(service, "heartRateSensor", heart)
            val sm = service.getSystemService(SensorManager::class.java)
            val shadowSm = shadowOf(sm)
            fun period() = ReflectionHelpers.getField<Int?>(service, "registeredHeartPeriod")
            fun cmd(type: String, rev: Long) = Intent().putExtra("command", type).putExtra("commandRevision", rev)
                .putExtra("session", "heart-rate-rest").putExtra("exerciseId", "dumbbell_curl")
                .putExtra("setId", "set").putExtra("attemptId", "attempt")
            service.onStartCommand(cmd("START", 1), 0, 1)
            assertEquals(200_000, period())
            assertTrue(shadowSm.hasListener(service, heart))
            // Detach the shadow listener externally without changing service state: any re-registration during
            // REST or SET (the 6cf03811 cold-restart regression) would re-attach it.
            sm.unregisterListener(service, heart)
            assertFalse(shadowSm.hasListener(service, heart))
            service.onStartCommand(cmd("REST", 2).putExtra("restEndAtMs", System.currentTimeMillis() + 60_000), 0, 2)
            assertEquals(200_000, period())
            assertFalse("REST must not unregister and re-register the heart sensor", shadowSm.hasListener(service, heart))
            service.onStartCommand(cmd("SET", 3).putExtra("setId", "next"), 0, 3)
            assertEquals(200_000, period())
            assertFalse("SET after REST must keep the warm heart sensor without re-registering", shadowSm.hasListener(service, heart))
            service.onStartCommand(cmd("PAUSE", 4).putExtra("setId", "next"), 0, 4)
            assertNull(period())
            service.onStartCommand(cmd("RESUME", 5).putExtra("setId", "next"), 0, 5)
            assertEquals(200_000, period())
            assertTrue("RESUME after PAUSE must re-register the heart sensor", shadowSm.hasListener(service, heart))
            service.onStartCommand(cmd("STOP", 6).putExtra("setId", "next"), 0, 6)
            assertNull(period())
            assertFalse(shadowSm.hasListener(service, heart))
        } finally { owner.destroy() }
    }
}
