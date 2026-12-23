package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorManager
import android.os.SystemClock
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensor
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import kotlin.math.*

/** Watches that deliver faster than asked, or lack a motion sensor. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OtherWatchSensorTest {
    private fun start() = Intent().putExtra("command", "START").putExtra("session", "other-watch")
        .putExtra("exerciseId", "barbell_biceps_curl").putExtra("setId", "set").putExtra("attemptId", "attempt")
        .putExtra("targetReps", 10).putExtra("commandRevision", 1L)

    private fun WearWorkoutService.field(name: String) =
        WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }.get(this)

    @Test fun aFiftyHertzWatchCountsAndRecordsEverySample() = curls(20)

    @Test fun aTwoHundredHertzWatchCountsAndRecordsLikeAFiftyHertzOne() = curls(5)

    private fun curls(stepMs: Int) {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        fun sample(angle: Double, rate: Double) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(stepMs.toLong()))
            val ns = SystemClock.elapsedRealtimeNanos()
            listOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE).forEach { type ->
                val event = SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
                    .apply { isAccessible = true }.newInstance(3)
                event.sensor = ShadowSensor.newInstance(type); event.timestamp = ns; event.accuracy = 3
                if (type == Sensor.TYPE_ACCELEROMETER) {
                    event.values[1] = (9.80665 * sin(angle)).toFloat(); event.values[2] = (9.80665 * cos(angle)).toFloat()
                } else event.values[0] = rate.toFloat()
                service.onSensorChanged(event)
            }
        }
        try {
            service.onStartCommand(start(), 0, 1)
            val perSecond = 1000 / stepMs
            repeat(4 * perSecond) { sample(0.0, 0.0) }
            val before = service.field("captureSampleCount") as Int
            val amplitude = 100 * PI / 180
            repeat(3) {
                for (i in 1..perSecond) { val p = i / perSecond.toDouble(); sample(amplitude * (1 - cos(PI * p)) / 2, amplitude * PI * sin(PI * p) / 2) }
                for (i in 1..3 * perSecond) { val p = i / (3.0 * perSecond); sample(amplitude * (1 + cos(PI * p)) / 2, -amplitude * PI * sin(PI * p) / 6) }
            }
            assertEquals("$stepMs ms", 3, service.field("reps"))
            assertEquals("$stepMs ms", 600.0, ((service.field("captureSampleCount") as Int) - before).toDouble(), 2.0)
        } finally { controller.destroy() }
    }

    @Test fun aWatchWithoutAGyroscopeAsksForTheCountInsteadOfWaitingForever() {
        val app = RuntimeEnvironment.getApplication()
        val shadow = shadowOf(app.getSystemService(SensorManager::class.java))
        shadow.addSensor(ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER))
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            controller.get().onStartCommand(start(), 0, 1)
            controller.get().onStartCommand(Intent().putExtra("command", "QUERY"), 0, 2)
            assertTrue(shadowOf(app).broadcastIntents.last { it.action == WearWorkoutService.ACTION_STATE }
                .getBooleanExtra("manualRequired", false))
        } finally { controller.destroy() }
    }
}
