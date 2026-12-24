package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorManager
import org.robolectric.util.ReflectionHelpers
import android.os.Looper
import android.os.SystemClock
import android.os.Vibrator
import dev.kyungmin.watchcoach.core.*
import java.io.File
import java.time.Duration
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PullUpLiveServiceTest {
    private var sessionSeq = 0

    private fun replay(samples: List<SensorSample>, latencyMs: Long = 0, exerciseId: String = "pull_up"): List<Long> {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        fun field(name: String) = service.javaClass.getDeclaredField(name).apply { isAccessible = true }
        val counts = field("reps")
        val cues = mutableListOf<Long>()
        val vibrator = shadowOf(service.getSystemService(Vibrator::class.java))
        val loop = shadowOf(Looper.getMainLooper())
        try {
            fun sensor(type: Int, name: String): Sensor {
                val sensor = ShadowSensor.newInstance(type)
                ReflectionHelpers.setField(sensor, "mFifoMaxEventCount", 16)
                shadowOf(service.getSystemService(SensorManager::class.java)).addSensor(sensor)
                field(name).set(service, sensor)
                return sensor
            }
            val accelerometer = sensor(Sensor.TYPE_ACCELEROMETER, "accelerometer")
            val gyroscope = sensor(Sensor.TYPE_GYROSCOPE, "gyroscope")
            shadowOf(service.application as android.app.Application).grantPermissions(android.Manifest.permission.BODY_SENSORS)
            PhoneDetectorSupport.onHeartbeat(service, WearSync.heartbeat("phone", detectors = DetectorCompatibility.announced))
            val rev = (++sessionSeq).toLong()
            service.onStartCommand(Intent().putExtra("command", "START").putExtra("session", "pull-live-$exerciseId-$rev")
                .putExtra("exerciseId", exerciseId).putExtra("targetReps", 10)
                .putExtra("setId", "set-$rev").putExtra("attemptId", "attempt-$rev").putExtra("commandRevision", rev), 0, 1)
            loop.idleFor(Duration.ofMillis(250)) // A command waits up to 200 ms for batched samples of the set before it.
            assertFalse("$exerciseId waits for stillness", field("measurementReady").getBoolean(service))
            assertTrue(field("batchMotion").getBoolean(service))
            fun event(source: Sensor) = SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.newInstance(3).apply {
                    sensor = source
                    accuracy = 3
                }
            val acc = event(accelerometer)
            val gyro = event(gyroscope)
            val origin = SystemClock.elapsedRealtimeNanos()
            val first = samples.first()
            val preparation = List(65) { i -> first.copy(timestampNs = first.timestampNs - (65 - i) * 20_000_000L,
                gyroscopeX = 0f, gyroscopeY = 0f, gyroscopeZ = 0f) }
            for (s in preparation + samples) {
                val elapsed = s.timestampNs - preparation.first().timestampNs
                val ns = origin + elapsed
                loop.idleFor(Duration.ofNanos((ns + latencyMs * 1_000_000L - SystemClock.elapsedRealtimeNanos()).coerceAtLeast(0)))
                acc.timestamp = ns
                gyro.timestamp = ns
                acc.values[0] = s.accelerationX
                acc.values[1] = s.accelerationY
                acc.values[2] = s.accelerationZ
                gyro.values[0] = s.gyroscopeX
                gyro.values[1] = s.gyroscopeY
                gyro.values[2] = s.gyroscopeZ
                service.onSensorChanged(acc)
                service.onSensorChanged(gyro)
                loop.idle()
                if (s == first) assertTrue(field("measurementReady").getBoolean(service))
                if (counts.getInt(service) != cues.size) {
                    assertEquals(cues.size + 1, counts.getInt(service))
                    assertTrue("No vibration at $elapsed", vibrator.isVibrating)
                    cues += SystemClock.elapsedRealtimeNanos() - origin - 1_300_000_000L
                }
            }
        } finally { controller.destroy() }
        return cues
    }

    @Test fun startsAfterPreparationAndBuzzesOnEachReturn() {
        val samples = (0..330).map { i ->
            val phase = (i % 110) / 110.0
            val angle = .29 * sin(PI * phase).pow(2)
            val magnitude = 9.81 + .9 * sin(phase * 16 * PI)
            SensorSample((i+1)*20_000_000L, (magnitude*sin(angle)).toFloat(), 0f, (magnitude*cos(angle)).toFloat(),
                0f, (.42*sin(2*PI*phase)).toFloat(), 0f, 3)
        }
        for (id in listOf("pull_up", "chin_up", "neutral_grip_pull_up")) {
            val cues = replay(samples, latencyMs = 100, exerciseId = id)
            assertEquals(id, 3, cues.size)
            cues.forEachIndexed { i, ns -> assertTrue("$id: $ns", abs(ns - (i+1)*2_200_000_000L) <= 300_000_000L) }
        }
    }

    // Optional private fixtures. Each test owns a fresh service, including START, set-end guard and target haptic.
    private fun capture(index: Int, expected: Int) {
        val root = System.getenv("PULLUP_REPLAY_DIR")
        org.junit.Assume.assumeTrue(!root.isNullOrBlank())
        val dir = File(root!!)
        val file = File(dir.resolve("live-input").readLines()[index])
        val doc = file.inputStream().use { SensorCaptureFormat.read(it) }
        val cues = replay(doc.records.map { it.sample })
        dir.resolve("live-$index").writeText(cues.joinToString(" "))
        assertEquals(expected, cues.size)
        val reference = checkNotNull(HangReference.from(List(60) { doc.records.first().sample }))
        val phone = PhoneRepAnalyzer.analyze(doc, ExerciseTrackingProfiles.resolve("pull_up"), hangReference = reference).events
        assertEquals(expected, phone.size)
        phone.zip(cues).forEach { (event, ns) ->
            assertTrue(abs(event.endTimestampNs - doc.records.first().sample.timestampNs - ns) <= 2_000_000L)
        }
    }
    @Test fun firstCapture() = capture(0, 10)
    @Test fun secondCapture() = capture(1, 11) // observed wrist cycles only, last repetition unlabelled
    @Test fun thirdCapture() = capture(2, 10)
}
