package dev.kyungmin.watchcoach.wear

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import com.google.android.gms.wearable.Wearable
import dev.kyungmin.watchcoach.core.EmulatorBridgeClient
import dev.kyungmin.watchcoach.core.WearSync
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowBuild
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@Implements(EmulatorBridgeClient::class)
class TelemetryCaptureBridge {
    @Implementation fun start() = Unit
    @Implementation fun stop() = Unit
    @Implementation fun send(path: String, payload: String): Boolean {
        sent += path to payload
        return true
    }

    companion object { val sent = mutableListOf<Pair<String, String>>() }
}

/** No Play services: the emulator relay is the only link. */
@Implements(Wearable::class)
class TelemetryNoWearable {
    companion object {
        @JvmStatic @Implementation fun getNodeClient(context: Context): com.google.android.gms.wearable.NodeClient = error("no data layer")
        @JvmStatic @Implementation fun getMessageClient(context: Context): com.google.android.gms.wearable.MessageClient = error("no data layer")
        @JvmStatic @Implementation fun getDataClient(context: Context): com.google.android.gms.wearable.DataClient = error("no data layer")
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [TelemetryCaptureBridge::class, TelemetryNoWearable::class])
class SetCompactTelemetryServiceTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var controller: org.robolectric.android.controller.ServiceController<WearWorkoutService>
    private lateinit var service: WearWorkoutService

    private fun declared(target: Any, name: String) = target.javaClass.declaredFields
        .first { it.name == name }.apply { isAccessible = true }

    private fun waitForOutbound() {
        val executor = declared(service, "outboundExecutor").get(service) as? ThreadPoolExecutor
            ?: return
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            if (executor.queue.isEmpty() && executor.activeCount == 0) return
            Thread.sleep(10)
        }
        error("outbound executor did not finish")
    }

    private fun startIntent() = Intent()
        .putExtra("command", "START")
        .putExtra("session", "set-compact-session")
        .putExtra("exerciseId", "chest_press")
        .putExtra("exerciseName", "체스트 프레스")
        .putExtra("setId", "set-1")
        .putExtra("attemptId", "attempt-1")
        .putExtra("targetReps", 5)
        .putExtra("restSeconds", 60)
        .putExtra("commandRevision", 1L)

    @Before fun startService() {
        ShadowBuild.setFingerprint("generic")
        TelemetryCaptureBridge.sent.clear()
        RestTelemetry.peers.forget(RestTelemetry.EMULATOR_PEER)
        controller = Robolectric.buildService(WearWorkoutService::class.java)
        service = controller.get()
        controller.create()
        service.onStartCommand(startIntent(), 0, 1)
        shadowOf(Looper.getMainLooper()).idle()
        waitForOutbound()
        TelemetryCaptureBridge.sent.clear()
    }

    @After fun stopService() {
        TelemetryCaptureBridge.sent.clear()
        RestTelemetry.peers.forget(RestTelemetry.EMULATOR_PEER)
        controller.destroy()
    }

    private fun sendLive(phase: String, recording: Boolean, force: Boolean) {
        declared(service, "lastStateAtMs").set(service, 0L)
        WearWorkoutService::class.java.getDeclaredMethod(
            "sendLiveState",
            String::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
        ).apply { isAccessible = true }.invoke(service, phase, recording, force, false, false, false)
        waitForOutbound()
    }

    private fun sentPaths() = TelemetryCaptureBridge.sent.map { it.first }

    @Test
    fun periodicWorkingTickSendsOnlyLiveToASetCapablePhone() {
        val now = SystemClock.elapsedRealtime()
        RestTelemetry.peers.onHeartbeat(
            RestTelemetry.EMULATOR_PEER,
            WearSync.heartbeat("phone", compactRest = true, compactSet = true),
            now,
        )
        TelemetryCaptureBridge.sent.clear()
        sendLive("WORKING", recording = true, force = false)

        assertEquals(listOf(WearSync.PATH_LIVE), sentPaths())
        assertTrue(TelemetryCaptureBridge.sent.single().second.startsWith("2|set-compact-session|chest_press|"))
    }

    @Test
    fun periodicWorkingTickStillSendsLiveAndStateToLegacyRestOnlyOrUnknownPhones() {
        val now = SystemClock.elapsedRealtime()
        RestTelemetry.peers.onHeartbeat(
            RestTelemetry.EMULATOR_PEER,
            WearSync.heartbeat("phone", compactRest = true),
            now,
        )
        sendLive("WORKING", recording = true, force = false)
        assertEquals(listOf(WearSync.PATH_LIVE, WearSync.PATH_STATE), sentPaths())
        assertEquals("2|set-compact-session|chest_press|", TelemetryCaptureBridge.sent[0].second.take("2|set-compact-session|chest_press|".length))
        assertTrue(TelemetryCaptureBridge.sent[1].second.startsWith("1|set-compact-session|chest_press|"))

        RestTelemetry.peers.forget(RestTelemetry.EMULATOR_PEER)
        TelemetryCaptureBridge.sent.clear()
        sendLive("WORKING", recording = true, force = false)
        assertEquals(listOf(WearSync.PATH_LIVE, WearSync.PATH_STATE), sentPaths())
    }

    @Test
    fun phaseChangeAndExpiredSetCapabilityKeepBothMessages() {
        val stale = SystemClock.elapsedRealtime() - 12_001L
        RestTelemetry.peers.onHeartbeat(
            RestTelemetry.EMULATOR_PEER,
            WearSync.heartbeat("phone", compactRest = true, compactSet = true),
            stale,
        )
        sendLive("WORKING", recording = true, force = false)
        assertEquals(listOf(WearSync.PATH_LIVE, WearSync.PATH_STATE), sentPaths())

        RestTelemetry.peers.onHeartbeat(
            RestTelemetry.EMULATOR_PEER,
            WearSync.heartbeat("phone", compactRest = true, compactSet = true),
            SystemClock.elapsedRealtime(),
        )
        TelemetryCaptureBridge.sent.clear()
        sendLive("PAUSED", recording = false, force = true)
        assertEquals(listOf(WearSync.PATH_LIVE, WearSync.PATH_STATE), sentPaths())
    }

    @Test
    fun countedRepReplacesTheOlderPerSecondReadingStillWaitingToBeSent() {
        val executor = declared(service, "outboundExecutor").get(service) as ThreadPoolExecutor
        val entered = java.util.concurrent.CountDownLatch(1)
        val gate = java.util.concurrent.CountDownLatch(1)
        val send = WearWorkoutService::class.java.getDeclaredMethod("sendLiveState", String::class.java,
            Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
        val enqueue = WearWorkoutService::class.java.declaredMethods.first { it.name == "enqueueOutbound" }.apply { isAccessible = true }
        enqueue.invoke(service, "test-gate", 0, false, { entered.countDown(); gate.await(5, TimeUnit.SECONDS); Unit })
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        try {
            declared(service, "lastStateAtMs").set(service, 0L)
            send.invoke(service, "WORKING", true, false, false, false, false)
            assertEquals("the per-second reading waits", 1, executor.queue.size)
            WearWorkoutService::class.java.declaredMethods.first { it.name == "sendToPhone" }.apply { isAccessible = true }
                .invoke(service, WearSync.PATH_LIVE, "newer-rep", true, null, true)
            assertEquals("only the newer rep waits", 1, executor.queue.size)
        } finally { gate.countDown() }
        waitForOutbound()
        assertEquals(listOf(WearSync.PATH_LIVE to "newer-rep"), TelemetryCaptureBridge.sent.toList())
    }

    @Test
    fun preparingSetStartSendsLiveStateOnceWhenWristIsNotReady() {
        TelemetryCaptureBridge.sent.clear()
        val nextSet = startIntent()
            .putExtra("command", "SET")
            .putExtra("setId", "set-2")
            .putExtra("attemptId", "attempt-2")
            .putExtra("setIndex", 1)
            .putExtra("commandRevision", 2L)
        service.onStartCommand(nextSet, 0, 2)
        shadowOf(Looper.getMainLooper()).idle()
        waitForOutbound()

        assertEquals(false, declared(service, "measurementReady").get(service))
        assertEquals(1, declared(service, "liveStateCount").get(service))
        assertEquals(
            listOf(WearSync.PATH_LIVE, WearSync.PATH_STATE),
            sentPaths().filter { it == WearSync.PATH_LIVE || it == WearSync.PATH_STATE },
        )
    }
}
