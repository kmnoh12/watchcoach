package dev.kyungmin.watchcoach.wear

import android.Manifest
import android.content.Intent
import android.hardware.Sensor
import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensor
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

/**
 * After a set the watch waits for the phone's rest. If the phone never answers, nothing is being measured,
 * so the optical heart sensor must not stay on for as long as the workout owner lives.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneGoneHeartSensorTest {
    private fun cmd(type: String, rev: Long) = Intent().putExtra("command", type).putExtra("commandRevision", rev)
        .putExtra("session", "phone-gone").putExtra("exerciseId", "dumbbell_curl")
        .putExtra("setId", "set").putExtra("attemptId", "attempt")

    @Test fun waitingForAMissingPhoneReleasesTheHeartSensorAndTheNextCommandRestoresIt() {
        val owner = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val service = owner.get()
            shadowOf(service.application).grantPermissions(Manifest.permission.BODY_SENSORS)
            ReflectionHelpers.setField(service, "heartRateSensor", ShadowSensor.newInstance(Sensor.TYPE_HEART_RATE))
            fun period() = ReflectionHelpers.getField<Int?>(service, "registeredHeartPeriod")
            service.onStartCommand(cmd("START", 1), 0, 1)
            assertNotNull(period())
            ReflectionHelpers.callInstanceMethod<Any>(service, "completeSet",
                ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true))
            assertFalse(ReflectionHelpers.getField<Boolean>(service, "running"))
            // Phone connected: the rest arrives within seconds, keep the reading.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
            assertNotNull(period())
            ReflectionHelpers.callInstanceMethod<Any>(service, "resetForPhoneDisconnect")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
            assertNull("heart sensor left on with no phone and nothing to measure", period())
            service.onStartCommand(cmd("REST", 2).putExtra("restEndAtMs", System.currentTimeMillis() + 60_000), 0, 2)
            assertNotNull(period())
        } finally { owner.destroy() }
    }

    @Test fun aRestAndASetKeepTheHeartSensorWhileThePhoneIsAway() {
        val owner = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val service = owner.get()
            shadowOf(service.application).grantPermissions(Manifest.permission.BODY_SENSORS)
            ReflectionHelpers.setField(service, "heartRateSensor", ShadowSensor.newInstance(Sensor.TYPE_HEART_RATE))
            fun period() = ReflectionHelpers.getField<Int?>(service, "registeredHeartPeriod")
            service.onStartCommand(cmd("START", 1), 0, 1)
            ReflectionHelpers.callInstanceMethod<Any>(service, "resetForPhoneDisconnect")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
            assertNotNull("a running set keeps measuring offline", period())
            service.onStartCommand(cmd("REST", 2).putExtra("restEndAtMs", System.currentTimeMillis() + 60_000), 0, 2)
            ReflectionHelpers.callInstanceMethod<Any>(service, "resetForPhoneDisconnect")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
            assertNotNull("a rest keeps its heart reading offline", period())
        } finally { owner.destroy() }
    }
}
