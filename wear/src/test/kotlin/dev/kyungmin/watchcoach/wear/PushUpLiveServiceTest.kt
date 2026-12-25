package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorManager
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
import org.robolectric.shadows.ShadowVibrator

/** Push-ups through the whole watch path: preparation, counting, vibration and the end of the set. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PushUpLiveServiceTest {
    private class Watch(target: Int) : AutoCloseable {
        init {   // a new service would continue the set of the one before
            val app = org.robolectric.RuntimeEnvironment.getApplication()
            File(app.dataDir, "shared_prefs").listFiles().orEmpty().forEach { app.getSharedPreferences(it.name.removeSuffix(".xml"), 0).edit().clear().commit() }
            app.filesDir.listFiles().orEmpty().forEach { it.deleteRecursively() }
        }
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service: WearWorkoutService = controller.get()
        private fun field(name: String) = service.javaClass.getDeclaredField(name).apply { isAccessible = true }
        val reps get() = field("reps").getInt(service)
        val running get() = field("running").getBoolean(service)
        val ready get() = field("measurementReady").getBoolean(service)
        private val loop = shadowOf(Looper.getMainLooper())
        private fun sensor(type: Int, name: String): SensorEvent {
            val sensor = ShadowSensor.newInstance(type)
            shadowOf(service.getSystemService(SensorManager::class.java)).addSensor(sensor)
            field(name).set(service, sensor)
            return SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType).apply { isAccessible = true }.newInstance(3)
                .apply { this.sensor = sensor; accuracy = 3 }
        }
        private val acc: SensorEvent
        private val gyro: SensorEvent
        private var angle = 0.0
        /** One entry per change of the count: how many were added and the vibration that announced them. */
        val cues = mutableListOf<Pair<Int, String>>()

        init {
            acc = sensor(Sensor.TYPE_ACCELEROMETER, "accelerometer"); gyro = sensor(Sensor.TYPE_GYROSCOPE, "gyroscope")
            shadowOf(service.application as android.app.Application).grantPermissions(android.Manifest.permission.BODY_SENSORS)
            PhoneDetectorSupport.onHeartbeat(service, WearSync.heartbeat("phone", detectors = DetectorCompatibility.announced))
            service.onStartCommand(command("START", 1).putExtra("targetReps", target), 0, 1)
        }
        fun command(type: String, revision: Long) = Intent().putExtra("command", type).putExtra("session", "push-live")
            .putExtra("exerciseId", "push_up").putExtra("setId", "set").putExtra("attemptId", "attempt").putExtra("commandRevision", revision)

        fun until(ns: Long) = loop.idleFor(Duration.ofNanos((ns - SystemClock.elapsedRealtimeNanos()).coerceAtLeast(0)))
        fun feed(gyroscope: Boolean, ns: Long, x: Float, y: Float, z: Float) {
            val before = reps
            ShadowVibrator.reset()
            val event = if (gyroscope) gyro else acc
            event.timestamp = ns
            event.values[0] = x; event.values[1] = y; event.values[2] = z
            service.onSensorChanged(event)
            if (reps != before) shadowOf(service.getSystemService(Vibrator::class.java)).let {
                cues += (reps - before) to (it.pattern?.joinToString(" ") ?: it.milliseconds.toString())
            }
        }
        fun sample(gravity: Double, at: Double, rate: Double) {
            val ns = SystemClock.elapsedRealtimeNanos() + 20_000_000
            until(ns)
            feed(false, ns, (-gravity * cos(at)).toFloat(), (gravity * sin(at)).toFloat(), 0f)
            feed(true, ns, 0f, 0f, rate.toFloat())
        }
        fun move(to: Double, frames: Int) {
            val from = angle
            for (i in 1..frames) {
                angle = from + (to - from) * (1 - cos(PI * i / frames)) / 2
                sample(9.81, angle, (to - from) * PI * 25 * sin(PI * i / frames) / frames)
            }
        }
        fun pushUp(times: Int = 1) = repeat(times) { move(.4, 25); move(0.0, 25) }
        /** Arm swing and steps until the set ends, at most [seconds]. */
        fun walk(seconds: Int) {
            var i = 0
            while (running && i < seconds * 50) {
                val u = i++ * 2 * PI / 55
                sample(9.81 + 1.8 * sin(2 * u), angle + .3 * sin(u), .3 * cos(u) * 2 * PI / 1.1)
            }
        }
        /** The start pose is found, a knock loses it, and [strokes] go by before the wrist is still again. */
        fun lateStart(strokes: Int) {
            move(0.0, 60)
            assertTrue(ready)
            sample(24.0, 0.0, 0.0)
            pushUp(strokes)
            assertEquals(0, reps)
            move(0.0, 23)
        }
        override fun close() { controller.destroy() }
    }

    private val tick = "100"
    private val target = "0 300 100 300"

    @Test fun repsRecognisedLateAreAnnouncedOnceAndTheSetGoesOn() = Watch(10).use { w ->
        w.lateStart(3)
        w.pushUp(3)
        assertEquals(listOf(4 to tick, 1 to tick, 1 to tick), w.cues)
        assertTrue(w.running)
    }

    @Test fun aTargetPassedByRepsRecognisedLateStillGetsItsDoublePulse() = Watch(3).use { w ->
        w.lateStart(3)
        w.pushUp(2)
        assertEquals(listOf(4 to target, 1 to tick), w.cues)
        assertTrue("Going past the target keeps counting", w.running)
    }

    @Test fun repsTypedOnThePhoneWhileNothingWasCountedAreNotAddedAgain() = Watch(10).use { w ->
        w.lateStart(2)
        w.service.onStartCommand(w.command("SYNC", 2).putExtra("targetReps", 10).putExtra("syncPhase", "WORKING").putExtra("repAdjustment", 2), 0, 2)
        w.pushUp()
        assertEquals("Two were typed, this is the third", 1, w.reps)
        w.pushUp()
        assertEquals(2, w.reps)
    }

    @Test fun aRestAtTheTopKeepsTheSetAndStillnessEndsIt() = Watch(10).use { w ->
        w.move(0.0, 60)
        w.pushUp(4)
        w.move(0.0, 250)
        assertTrue(w.running)
        w.pushUp(2)
        assertEquals(6, w.reps)
        w.move(0.0, 400)
        assertFalse(w.running)
    }

    @Test fun gettingUpAndWalkingOffEndsTheSetAndCountsNothingMore() {
        for (reps in listOf(3, 6)) Watch(10).use { w ->
            w.move(0.0, 60)
            w.pushUp(reps)
            w.move(1.3, 40)
            w.move(.1, 40)
            w.walk(5)
            assertFalse(w.running)
            assertEquals(reps, w.reps)
        }
        // Too short to know the posture: moving keeps the set open as in every exercise, but steps are no push-ups.
        Watch(10).use { w ->
            w.move(0.0, 60)
            w.pushUp(2)
            w.move(1.3, 40)
            w.move(.1, 40)
            w.walk(30)
            assertEquals(2, w.reps)
            w.move(.1, 450)
            assertFalse(w.running)
        }
    }

    @Test fun restingDownAfterTargetEndsTheSetWithoutCountingStandUp() = Watch(5).use { w ->
        w.move(0.0, 60)
        w.pushUp(5)
        assertEquals(5, w.reps)
        // Lower to the floor right after hitting target, rest still for 2.8 s, then push up.
        w.move(.4, 25)
        w.move(.4, 140)
        assertFalse("Stillness at the bottom after target must close the set", w.running)
        assertEquals(5, w.reps)
    }
}
