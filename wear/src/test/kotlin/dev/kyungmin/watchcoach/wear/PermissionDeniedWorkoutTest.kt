package dev.kyungmin.watchcoach.wear

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioSettings
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensor

/** Refusing heart rate or steps costs only that number, and an answer given during the workout counts at once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 33, 34])
class PermissionDeniedWorkoutTest {
    private val app = RuntimeEnvironment.getApplication()
    private val manager = app.getSystemService(SensorManager::class.java)
    private var owner: ServiceController<WearWorkoutService>? = null
    private val attempt = java.util.UUID.randomUUID().toString()

    private fun sensor(type: Int) = ShadowSensor.newInstance(type).also(shadowOf(manager)::addSensor)
    private fun service() = (owner ?: Robolectric.buildService(WearWorkoutService::class.java).create().also { owner = it }).get()
    private fun send(type: String, change: Intent.() -> Unit = {}) = service().onStartCommand(Intent().putExtra("command", type)
        .putExtra("session", "denied").putExtra("exerciseId", "dumbbell_curl").putExtra("setId", "set")
        .putExtra("attemptId", attempt).putExtra("targetReps", 10).apply(change), 0, 1)
    private fun listening(sensor: Sensor) = shadowOf(manager).hasListener(service(), sensor)

    @After fun close() { owner?.destroy() }

    @Test fun setsAreStillMeasuredWithoutTheHeartRatePermission() {
        shadowOf(app).denyPermissions(Manifest.permission.BODY_SENSORS)
        val motion = listOf(sensor(Sensor.TYPE_ACCELEROMETER), sensor(Sensor.TYPE_GYROSCOPE))
        val heart = sensor(Sensor.TYPE_HEART_RATE)
        send("START")
        motion.forEach { assertTrue(it.type.toString(), listening(it)) }
        assertFalse(listening(heart))
    }

    @Test fun heartRateStartsAsSoonAsItIsAllowedInTheMiddleOfASet() {
        shadowOf(app).denyPermissions(Manifest.permission.BODY_SENSORS)
        val motion = sensor(Sensor.TYPE_ACCELEROMETER)
        val heart = sensor(Sensor.TYPE_HEART_RATE)
        send("START")
        assertTrue(listening(motion)); assertFalse(listening(heart))
        answer(Manifest.permission.BODY_SENSORS)
        assertTrue(listening(heart))
        assertTrue(listening(motion))
    }

    @Test fun stepsStartAsSoonAsTheyAreAllowedInTheMiddleOfCardio() {
        shadowOf(app).denyPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
        val steps = sensor(Sensor.TYPE_STEP_COUNTER)
        send("START") {
            putExtra("exerciseId", "cardio_incline"); putExtra("holdExercise", true)
            putExtra("cardioSettings", CardioSettings(CardioMachine.INCLINE).encode())
            putExtra("holdClockValue", System.currentTimeMillis() - 60_000)
        }
        assertFalse(listening(steps))
        answer(Manifest.permission.ACTIVITY_RECOGNITION)
        assertTrue(listening(steps))
    }

    @Test fun anAnswerWithoutAWorkoutTurnsNoSensorOn() {
        val heart = sensor(Sensor.TYPE_HEART_RATE)
        service()
        answer(Manifest.permission.BODY_SENSORS)
        assertFalse(listening(heart))
    }

    /** The system prompt closes with "allow"; whatever the screen sends to the workout service is delivered. */
    private fun answer(permission: String) {
        val screen = Robolectric.buildActivity(MainActivity::class.java).create()
        shadowOf(app).grantPermissions(permission)
        while (shadowOf(app).nextStartedService != null) Unit
        screen.get().onRequestPermissionsResult(42, arrayOf(permission), intArrayOf(PackageManager.PERMISSION_GRANTED))
        generateSequence { shadowOf(app).nextStartedService }.filter { it.component?.className == WearWorkoutService::class.java.name }
            .toList().forEach { service().onStartCommand(it, 0, 2) }
        screen.destroy()
    }
}
