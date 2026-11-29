package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.SystemClock
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensor
import org.robolectric.shadows.ShadowSensorManager
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchMotionBatchTest {
    @Test fun anAutomaticSetMergesFifosBeforeCaptureAndFlushesBeforePause() {
        val owner = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            val service = owner.get()
            fun field(name: String) = service.javaClass.getDeclaredField(name).apply { isAccessible = true }
            val accel = ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER)
            val gyro = ShadowSensor.newInstance(Sensor.TYPE_GYROSCOPE)
            ReflectionHelpers.setField(accel, "mFifoMaxEventCount", 16)
            ReflectionHelpers.setField(gyro, "mFifoMaxEventCount", 16)
            val manager = service.getSystemService(SensorManager::class.java)
            val shadow = shadowOf(manager)
            shadow.addSensor(accel)
            shadow.addSensor(gyro)
            service.checkSelfPermission(android.Manifest.permission.BODY_SENSORS)
            shadowOf(service.application as android.app.Application).grantPermissions(android.Manifest.permission.BODY_SENSORS)
            field("accelerometer").set(service, accel)
            field("gyroscope").set(service, gyro)
            fun command(type: String, rev: Long) = Intent().putExtra("command", type).putExtra("session", "batch-workout")
                .putExtra("exerciseId", "dumbbell_curl").putExtra("setId", "set").putExtra("attemptId", "attempt")
                .putExtra("commandRevision", rev)
            service.onStartCommand(command("START", 1L), 0, 1)
            assertTrue(field("batchMotion").getBoolean(service))
            field("measurementReady").setBoolean(service, true)
            val t = SystemClock.elapsedRealtimeNanos()
            fun emit(sensor: Sensor, offset: Long) {
                val event = ShadowSensorManager.createSensorEvent(3)
                event.sensor = sensor
                event.timestamp = t + offset
                event.accuracy = 3
                event.values[2] = if (sensor.type == Sensor.TYPE_ACCELEROMETER) 9.8f else 0f
                service.onSensorChanged(event)
            }
            emit(gyro, 20_000_000)
            emit(gyro, 40_000_000)
            assertEquals(0, field("captureSampleCount").getInt(service))
            emit(accel, 19_999_000)
            emit(accel, 39_999_000)
            assertEquals(1, field("captureSampleCount").getInt(service))
            service.onStartCommand(command("PAUSE", 2L), 0, 2)
            if (field("flushingMotion").getBoolean(service)) {
                service.onFlushCompleted(gyro)
                service.onFlushCompleted(accel)
            }
            assertEquals(2, field("captureSampleCount").getInt(service))
            assertTrue(field("paused").getBoolean(service))
            assertFalse(field("batchMotion").getBoolean(service))
        } finally { owner.destroy() }
    }
}
