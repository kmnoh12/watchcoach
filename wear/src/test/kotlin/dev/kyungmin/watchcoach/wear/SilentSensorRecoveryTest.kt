package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorManager
import android.os.Looper
import android.os.SystemClock
import dev.kyungmin.watchcoach.core.*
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
import java.time.Duration

/** A set must end correctly after the process died, and a motion sensor that goes quiet must never end it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SilentSensorRecoveryTest {
    private lateinit var controller: ServiceController<WearWorkoutService>
    private val service get() = controller.get()

    private fun open() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(android.Manifest.permission.BODY_SENSORS)
        val sensors = shadowOf(app.getSystemService(SensorManager::class.java))
        sensors.addSensor(ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER))
        sensors.addSensor(ShadowSensor.newInstance(Sensor.TYPE_GYROSCOPE))
        controller = Robolectric.buildService(WearWorkoutService::class.java).create()
    }
    private fun restart() { controller.destroy(); controller = Robolectric.buildService(WearWorkoutService::class.java).create() }

    private fun field(name: String) = WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }
    private val reps get() = field("reps").getInt(service)
    private val running get() = field("running").getBoolean(service)
    private val registeredAt get() = field("motionRegistrationNs").getLong(service)
    private fun rep(times: Int) = repeat(times) {
        WearWorkoutService::class.java.getDeclaredMethod("recordDetectedRep").apply { isAccessible = true }.invoke(service)
    }
    private fun command(type: String) = service.onStartCommand(Intent().putExtra("command", type)
        .putExtra("session", "silent-session").putExtra("setId", "set").putExtra("attemptId", "attempt"), 0, 2)
    private fun start() {
        open()
        service.onStartCommand(Intent().putExtra("command", "START").putExtra("session", "silent-session")
            .putExtra("exerciseId", "external_rotation").putExtra("setId", "set").putExtra("attemptId", "attempt")
            .putExtra("targetReps", 10), 0, 1)
        field("measurementReady").set(service, true)
    }
    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun emit(timestampNs: Long, gyro: Float) {
        for ((type, values) in listOf(Sensor.TYPE_ACCELEROMETER to floatArrayOf(0f, 0f, 9.8f), Sensor.TYPE_GYROSCOPE to floatArrayOf(gyro, 0f, 0f))) {
            val event = SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType).apply { isAccessible = true }.newInstance(3)
            event.sensor = ShadowSensor.newInstance(type); event.timestamp = timestampNs; event.accuracy = 3
            values.copyInto(event.values); service.onSensorChanged(event)
        }
    }
    /** [ms] of 50 Hz motion delivered as it happens; the main looper (timers) runs along. */
    private fun feed(ms: Long, gyro: Float = 0f) = repeat((ms / 20).toInt()) { idle(20); emit(SystemClock.elapsedRealtimeNanos(), gyro) }
    private fun lost(): Boolean {
        command("QUERY")
        return shadowOf(RuntimeEnvironment.getApplication()).broadcastIntents.last { it.action == WearWorkoutService.ACTION_STATE }
            .getBooleanExtra("sensorLost", false)
    }
    private fun completedCount() = (field("pendingCompletion").get(service) as String?)?.let { WearSync.parse(it)[5] }

    // --- process death mid-set ---

    @Test fun quietCountingDoesNotRedrawTheWatchOnEverySensorTick() {
        start()
        try {
            feed(500)
            val before = field("uiBroadcastCount").getInt(service)
            val samples = field("captureSampleCount").getInt(service)
            feed(2_000)
            assertEquals(100, field("captureSampleCount").getInt(service) - samples)
            assertEquals(2, field("uiBroadcastCount").getInt(service) - before)
            rep(1)
            assertEquals(3, field("uiBroadcastCount").getInt(service) - before)
        } finally { controller.destroy() }
    }

    @Test fun aRestoredSetAtItsTargetEndsOnceTheWristIsStill() = restoredSetEnds(10)

    @Test fun aRestoredSetShortOfItsTargetEndsOnceTheWristIsStill() = restoredSetEnds(8)

    @Test fun aRestoredSetWithOnlyAPhoneCorrectionCanFinish() {
        start()
        try {
            feed(500)
            field("repAdjustment").setInt(service, 8)
            restart()
            assertEquals(0, reps)
            assertTrue(field("measurementReady").getBoolean(service))
            feed(6_000)
            assertTrue(running)
            feed(1_500)
            assertFalse(running)
            assertEquals(8, field("doneReps").getInt(service))
        } finally { controller.destroy() }
    }

    private fun restoredSetEnds(count: Int) {
        start()
        try {
            feed(500); rep(count); restart()
            assertEquals(count, reps)
            assertTrue("already counting before the restart", field("measurementReady").getBoolean(service))
            idle(8_000)
            assertTrue("time without sensor samples cannot end the set", running)
            feed(6_000)
            assertTrue("not before a full quiet wait", running)
            feed(1_500)
            assertFalse(running)
            assertEquals("$count", completedCount())
        } finally { controller.destroy() }
    }

    @Test fun aRestoredSetNeverEndsWhileTheWristKeepsMoving() {
        start()
        try {
            feed(500); rep(10); restart()
            feed(30_000, gyro = 2f)
            assertTrue(running)
            assertEquals(10, reps)
        } finally { controller.destroy() }
    }

    @Test fun aPauseRightAfterTheRestoreDoesNotForgetTheCountedSetOnTheNextRestart() = holdAfterRestore("PAUSE", "RESUME")

    @Test fun anEditorOpenedRightAfterTheRestoreDoesNotForgetTheCountedSetOnTheNextRestart() = holdAfterRestore("COUNTING_PAUSE", "COUNTING_RESUME")

    private fun holdAfterRestore(hold: String, release: String) {
        start()
        try {
            feed(500); rep(10); restart()
            command(hold); restart()
            command(release)
            feed(15_000)
            assertFalse(running)
            assertEquals("10", completedCount())
        } finally { controller.destroy() }
    }

    // --- a sensor that never delivers or stops ---

    @Test fun aSensorThatNeverDeliversIsRegisteredAgainAFewTimesOnly() {
        start()
        try {
            val renewals = mutableSetOf(registeredAt)
            repeat(120) { idle(1_000); renewals += registeredAt }
            assertEquals("first registration and three retries", 4, renewals.size)
            assertTrue(lost())
            assertTrue(running)
            assertNull(completedCount())
        } finally { controller.destroy() }
    }

    @Test fun aSensorThatStopsMidSetKeepsTheCountAndDoesNotEndTheSet() {
        start()
        try {
            feed(2_000); rep(8)
            val before = registeredAt
            idle(60_000)
            assertTrue("missing motion is not stillness", running)
            assertEquals(8, reps)
            assertTrue(lost())
            assertNotEquals(before, registeredAt)
        } finally { controller.destroy() }
    }

    @Test fun motionComingBackRestartsTheQuietWait() {
        start()
        try {
            feed(2_000); rep(8)
            idle(20_000)
            feed(5_000)
            assertFalse(lost())
            assertTrue("the blind time is not quiet time", running)
            feed(4_000)
            assertFalse(running)
            assertEquals("8", completedCount())
        } finally { controller.destroy() }
    }

    @Test fun aShortHoleInTheSamplesIsNotCountedAsQuietEither() {
        start()
        try {
            feed(2_000); rep(8)
            idle(8_000)
            feed(1_000)
            assertTrue(running)
            assertEquals(8, reps)
        } finally { controller.destroy() }
    }

    @Test fun lateBatchesAreNotASilentSensor() {
        start()
        try {
            feed(1_000)
            val before = registeredAt
            var from = SystemClock.elapsedRealtimeNanos()
            repeat(10) {
                idle(2_500)
                val now = SystemClock.elapsedRealtimeNanos()
                while (from + 20_000_000L <= now) { from += 20_000_000L; emit(from, 0f) }
            }
            assertEquals(before, registeredAt)
            assertFalse(lost())
        } finally { controller.destroy() }
    }

    @Test fun aPausedSetOrARestIsNeverReportedSilent() {
        start()
        try {
            feed(1_000)
            command("PAUSE")
            val before = registeredAt
            idle(60_000)
            assertEquals(before, registeredAt)
            assertFalse(lost())
            command("RESUME")
            field("running").set(service, false); field("resting").set(service, true)
            val resumed = registeredAt
            idle(60_000)
            assertEquals(resumed, registeredAt)
            assertFalse(lost())
        } finally { controller.destroy() }
    }

    @Test fun theScreenOffersHandEntryInsteadOfWaitingForASensorThatIsGone() {
        val app = RuntimeEnvironment.getApplication()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        fun value(name: String, v: Any) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.set(activity, v)
        fun face(name: String): String {
            val face = MainActivity::class.java.getDeclaredField("face").apply { isAccessible = true }.get(activity) as WatchWorkoutFace
            return (WatchWorkoutFace::class.java.getDeclaredField(name).apply { isAccessible = true }.get(face) as android.widget.TextView).text.toString()
        }
        for ((name, v) in listOf("running" to true, "sessionId" to "silent-session", "setId" to "set", "attemptId" to "attempt",
            "runtimePhase" to "PREPARING", "reps" to 0, "paired" to true, "sensorLost" to true)) value(name, v)
        MainActivity::class.java.getDeclaredMethod("updateUi").apply { isAccessible = true }.invoke(activity)
        assertEquals("—", face("value"))
        assertEquals(app.getString(R.string.watch_swipe_up_reps), face("hint"))
    }

    @Test fun aSilentSetIsStillFinishedByHandWithItsCount() {
        start()
        try {
            feed(1_000); rep(6)
            idle(30_000)
            WearWorkoutService::class.java.getDeclaredMethod("completeSet", Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(service, true)
            assertEquals("6", completedCount())
            assertFalse(lost())
        } finally { controller.destroy() }
    }
}
