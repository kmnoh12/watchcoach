package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.hardware.SensorManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HeartRateTest {
    private fun field(s: WearWorkoutService, name: String) = WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun set(s: WearWorkoutService, name: String, value: Any?) = field(s, name).set(s, value)
    private fun get(s: WearWorkoutService, name: String) = field(s, name).get(s)
    private fun call(s: WearWorkoutService, name: String) = WearWorkoutService::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(s)
    private fun service(): WearWorkoutService {
        val s = Robolectric.buildService(WearWorkoutService::class.java).get()
        set(s, "sensorManager", RuntimeEnvironment.getApplication().getSystemService(SensorManager::class.java))
        val sink = object : ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>()) { override fun execute(command: Runnable) {} }
        set(s, "outboundExecutor", sink); set(s, "captureTransferExecutor", sink)
        return s
    }
    private fun command(type: String, session: String = "session-new", revision: Long = 1) = Intent()
        .putExtra("command", type).putExtra("session", session).putExtra("exerciseId", "external_rotation")
        .putExtra("exerciseName", "외회전").putExtra("setIndex", 0).putExtra("targetReps", 10)
        .putExtra("restSeconds", 90).putExtra("commandRevision", revision)
    private fun start(s: WearWorkoutService) { s.onStartCommand(command("START"), 0, 1) }

    @Test fun startAndRestDoNotInventAHeartRate() {
        val s = service(); start(s)
        assertEquals(0, get(s, "heartRate"))
        s.onStartCommand(command("REST", revision = 2), 0, 2)
        assertEquals(0, get(s, "heartRate"))
    }
    @Test fun measuredHeartRateBelowSixtyIsPreservedDuringRest() {
        val s = service(); start(s); set(s, "heartRate", 48)
        s.onStartCommand(command("REST", revision = 2), 0, 2)
        assertEquals(48, get(s, "heartRate"))
    }
    @Test fun runtimeRecoveryWaitsForANewMeasurement() {
        val s = service(); start(s); set(s, "heartRate", 120); call(s, "checkpoint")
        val restored = service(); call(restored, "restoreRuntime")
        assertEquals(0, get(restored, "heartRate"))
    }
    private fun sendHeartEvent(
        s: WearWorkoutService,
        value: Float,
        accuracy: Int = SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM,
        timestampNs: Long = android.os.SystemClock.elapsedRealtimeNanos(),
    ) {
        val sensor = org.robolectric.shadows.ShadowSensor.newInstance(android.hardware.Sensor.TYPE_HEART_RATE)
        val event = android.hardware.SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.newInstance(1)
        event.sensor = sensor
        event.values[0] = value
        event.accuracy = accuracy
        event.timestamp = timestampNs
        s.onSensorChanged(event)
    }

    @Test fun invalidReadingsAreUnknownAndValidSensorReadingsArePreserved() {
        val s = service(); start(s)
        sendHeartEvent(s, 48f); assertEquals(48, get(s, "heartRate"))
        for (value in listOf(0f, Float.NaN, Float.POSITIVE_INFINITY, 300f, -1f)) {
            sendHeartEvent(s, value); assertEquals(0, get(s, "heartRate"))
        }
    }

    @Test fun unreliableAndNoContactReadingsDoNotPoisonHeartRateAndClearWhenStale() {
        val s = service(); start(s)
        val t0 = android.os.SystemClock.elapsedRealtimeNanos()
        sendHeartEvent(s, 118f, SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM, t0)
        assertEquals(118, get(s, "heartRate"))
        // Brief unreliable reading keeps the last valid BPM instead of poisoning the baseline with 72.
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
        sendHeartEvent(s, 72f, SensorManager.SENSOR_STATUS_UNRELIABLE, android.os.SystemClock.elapsedRealtimeNanos())
        assertEquals(118, get(s, "heartRate"))
        // Prolonged unreliable readings (>= 15 s) clear honestly to unknown.
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(14))
        sendHeartEvent(s, 72f, SensorManager.SENSOR_STATUS_UNRELIABLE, android.os.SystemClock.elapsedRealtimeNanos())
        assertEquals(0, get(s, "heartRate"))
        // Valid reading recovers immediately; NO_CONTACT clears immediately.
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
        sendHeartEvent(s, 115f, SensorManager.SENSOR_STATUS_ACCURACY_HIGH, android.os.SystemClock.elapsedRealtimeNanos())
        assertEquals(115, get(s, "heartRate"))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
        sendHeartEvent(s, 68f, SensorManager.SENSOR_STATUS_NO_CONTACT, android.os.SystemClock.elapsedRealtimeNanos())
        assertEquals(0, get(s, "heartRate"))
    }

    @Test fun staleCachedHeartRateEventIsIgnoredAndSetCompletionLogsBoundedDiagnostics() {
        val app = RuntimeEnvironment.getApplication()
        LocalExitDiagnostics.install(app)
        val s = service(); start(s)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(30))
        val nowNs = android.os.SystemClock.elapsedRealtimeNanos()
        sendHeartEvent(s, 114f, SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM, nowNs)
        assertEquals(114, get(s, "heartRate"))
        // 25 s old cached sensor event must not overwrite live heart rate.
        sendHeartEvent(s, 62f, SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM, nowNs - 25_000_000_000L)
        assertEquals(114, get(s, "heartRate"))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(100))
        sendHeartEvent(s, 70f, SensorManager.SENSOR_STATUS_UNRELIABLE, android.os.SystemClock.elapsedRealtimeNanos())
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Any>(s, "completeSet",
            org.robolectric.util.ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true))
        val runtime = LocalExitDiagnostics.readReports().getOrThrow().getValue("runtime-events.json")
        assertTrue(runtime.contains("\"kind\":\"heart-rate-set\""))
        assertTrue(runtime.contains("acc=1 raw=62..114 un=1 nc=0 z=0 st=1 sus=0 rst=0"))
        assertFalse(runtime.contains("external_rotation"))
    }
    @Test fun eachCaptureCarriesItsHeartEventsBesideTheManifestAndTheLastRestFollows() {
        val app = RuntimeEnvironment.getApplication()
        val s = service(); start(s)
        fun advance() = org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
        fun sample(i: Int) = org.robolectric.util.ReflectionHelpers.callInstanceMethod<Any>(s, "captureSensorSample",
            org.robolectric.util.ReflectionHelpers.ClassParameter.from(dev.kyungmin.watchcoach.core.SensorSample::class.java,
                dev.kyungmin.watchcoach.core.SensorSample(1_000_000_000L + i * 20_000_000L, 0f, 0f, 9.8f, 0f, 0f, 0f, 3)))
        fun complete() = org.robolectric.util.ReflectionHelpers.callInstanceMethod<Any>(s, "completeSet",
            org.robolectric.util.ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true))
        val log = (get(s, "heartRateTracker") as WearHeartRateTracker).log
        advance(); sendHeartEvent(s, 118f); advance(); sendHeartEvent(s, 70f, SensorManager.SENSOR_STATUS_UNRELIABLE)
        repeat(5) { sample(it) }
        complete()

        val heart = app.filesDir.listFiles()!!.single { it.name.endsWith(".heart") }
        val text = java.util.zip.GZIPInputStream(heart.inputStream()).use { String(it.readBytes()) }
        assertTrue(text, text.contains("app=${BuildConfig.VERSION_NAME}("))
        assertTrue(text, text.contains("SET_START") && text.contains("SET_END"))
        assertTrue(text, text.contains("ACCEPTED,118,OK,2,118") && text.contains("UNTRUSTED,70,UNRELIABLE,0,118"))
        val id = heart.name.removeSuffix(".heart")
        // An older phone keeps the manifest in backed-up settings, so no heart event may be in it.
        val manifest = java.io.File(app.filesDir, "$id.manifest").readText()
        assertFalse(manifest.contains("heart", ignoreCase = true) || manifest.contains("UNTRUSTED"))
        assertArrayEquals(heart.readBytes(), WearCaptureStorage.loadPendingCapture(app.filesDir, id).heartLog)

        // What follows waits in memory for the next capture or the end of the workout.
        assertTrue(log.isEmpty); assertEquals(id, log.lastCaptureId)
        s.onStartCommand(command("REST", revision = 2), 0, 2)
        advance(); sendHeartEvent(s, 105f)
        assertTrue(log.text("").contains("REST_START")); assertTrue(log.hasReadings)
        assertEquals(1, app.filesDir.listFiles()!!.count { it.name.endsWith(".heart") })

        (get(s, "captureTransfer") as WearCaptureTransferCoordinator).acknowledgeCapture(id)
        assertFalse(heart.exists())
        val sent = mutableListOf<String>()
        set(s, "outboundExecutor", object : ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>()) {
            override fun execute(command: Runnable) { sent += (command as WearOutboundDispatcher.OutboundTask).path }
        })
        s.onStartCommand(command("COMPLETE", revision = 3), 0, 3)
        assertEquals(1, sent.count { it == dev.kyungmin.watchcoach.core.WearSync.PATH_HEART_LOG_TAIL })
        assertTrue(log.isEmpty); assertEquals("", log.lastCaptureId)
    }

    @Test fun lowSetRecordsPrecedingRawRangesAndAcceptedValuesEvenWithGoodAccuracy() {
        val app = RuntimeEnvironment.getApplication()
        LocalExitDiagnostics.install(app)
        val s = service()
        start(s)
        s.onStartCommand(command("REST", revision = 2), 0, 2)
        fun advance(seconds: Long) = org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(seconds))
        sendHeartEvent(s, 120f)
        advance(65)
        sendHeartEvent(s, 112f)
        advance(20)
        sendHeartEvent(s, 90f)
        advance(10)
        sendHeartEvent(s, 69f, SensorManager.SENSOR_STATUS_UNRELIABLE)
        advance(1)
        sendHeartEvent(s, 75f)
        advance(1)
        s.onStartCommand(command("SET", revision = 3).putExtra("setIndex", 3), 0, 3)
        sendHeartEvent(s, 73f)
        advance(1)
        sendHeartEvent(s, 76f)
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Any>(s, "completeSet",
            org.robolectric.util.ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true))
        val runtime = LocalExitDiagnostics.readReports().getOrThrow().getValue("runtime-events.json")
        assertTrue(runtime.contains("set=4 pre10=-,-,112,-,90,69..75!"))
        assertTrue(runtime.contains("accepted=73..76"))
    }

    @Test fun silentSensorExpiresAtTheSameLimitAsUnreliableReadings() {
        val s = service()
        start(s)
        val broadcast = WearWorkoutService::class.java.getDeclaredMethod("broadcastState", Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
        sendHeartEvent(s, 119f)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(14))
        broadcast.invoke(s, true)
        assertEquals(119, get(s, "heartRate"))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
        broadcast.invoke(s, true)
        assertEquals(0, get(s, "heartRate"))
        sendHeartEvent(s, 116f)
        assertEquals(116, get(s, "heartRate"))
    }

    @Test fun pauseAndNewSessionWaitForNewHeartRate() {
        val s = service(); start(s); set(s, "heartRate", 120)
        s.onStartCommand(command("PAUSE", revision = 2), 0, 2)
        assertEquals(0, get(s, "heartRate"))
        set(s, "heartRate", 120)
        s.onStartCommand(command("START", "another-session", 3), 0, 3)
        assertEquals(0, get(s, "heartRate"))
    }

}
