package dev.kyungmin.watchcoach.wear

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = DiagnosticsTestApplication::class)
class WatchExitDiagnosticsTest {
    @Test fun exceptionHandlerDelegatesWithoutSavingThrowableMessages() {
        val app = RuntimeEnvironment.getApplication()
        val original = Thread.getDefaultUncaughtExceptionHandler()
        var delegated: Throwable? = null
        try {
            Thread.setDefaultUncaughtExceptionHandler { _, error -> delegated = error }
            LocalExitDiagnostics.install(app)
            val error = IllegalStateException("private workout facts")
            Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), error)
            assertSame(error, delegated)
            val report = LocalExitDiagnostics.readReports().getOrThrow().getValue("last-exception.json")
            assertFalse(report.contains("private workout facts"))
            assertTrue(report.contains("IllegalStateException"))
            assertTrue("memory at the moment of the crash", report.contains("heapMaxMb"))
        } finally { Thread.setDefaultUncaughtExceptionHandler(original) }
    }
    @Test fun interruptionAndRecoveryAreSeparateBoundedEventsWithOriginalSampleWatermarks() {
        repeat(50) { LocalExitDiagnostics.event("runtime-interrupted-sensor", "private-session", "PAUSED", 123L) }
        LocalExitDiagnostics.event("recovery-restored", "private-session", "WORKING", 123L)
        val report = LocalExitDiagnostics.readReports().getOrThrow().getValue("runtime-events.json")
        assertTrue(report.toByteArray().size <= 48 * 1024)
        assertFalse(report.contains("private-session"))
        val events = JSONObject(report).getJSONArray("events")
        assertEquals(32, events.length())
        assertEquals("runtime-interrupted-sensor", events.getJSONObject(30).getString("kind"))
        assertEquals("recovery-restored", events.getJSONObject(31).getString("kind"))
        assertEquals(123L, events.getJSONObject(31).getLong("lastSampleNs"))
        assertFalse(events.getJSONObject(31).has("measuredDowntimeMs"))
    }

    @Test fun deviceFactsSnapshotIncludesRuntimePermissions() {
        val app = RuntimeEnvironment.getApplication()
        LocalExitDiagnostics.install(app)
        val deviceInfo = JSONObject(LocalExitDiagnostics.readReports().getOrThrow().getValue("device-info.json"))
        assertTrue(deviceInfo.has("postNotificationsGranted"))
        assertTrue(deviceInfo.has("bodySensorsGranted"))
        assertTrue(deviceInfo.has("activityRecognitionGranted"))
    }

    @Test fun unchangedWorkoutPhaseAvoidsFiveSecondRewritesWhilePhaseChangesWriteImmediately() {
        val app = RuntimeEnvironment.getApplication()
        LocalExitDiagnostics.install(app)
        LocalExitDiagnostics.workoutPhase("RESTING", "sess-1", 100L)
        val firstAtMs = JSONObject(LocalExitDiagnostics.readReports().getOrThrow().getValue("last-state.json")).getLong("atMs")
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(10))
        LocalExitDiagnostics.workoutPhase("RESTING", "sess-1", 100L)
        val secondAtMs = JSONObject(LocalExitDiagnostics.readReports().getOrThrow().getValue("last-state.json")).getLong("atMs")
        assertEquals("Unchanged resting phase must not rewrite last-state.json every 5 s", firstAtMs, secondAtMs)
        LocalExitDiagnostics.workoutPhase("WORKING", "sess-1", 200L)
        val updated = JSONObject(LocalExitDiagnostics.readReports().getOrThrow().getValue("last-state.json"))
        assertEquals("WORKING", updated.getString("phase"))
        assertEquals(200L, updated.getLong("lastSampleNs"))
    }

    @Test fun activeWorkoutActivityStopRecordsUiStoppedWithoutEvictingEventHistory() {
        val app = RuntimeEnvironment.getApplication()
        LocalExitDiagnostics.install(app)
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).create().start().resume()
        LocalExitDiagnostics.workoutPhase("WORKING", "active-session", 500L)
        activity.pause().stop()
        val reports = LocalExitDiagnostics.readReports().getOrThrow()
        val runtime = reports.getValue("runtime-events.json")
        assertTrue(runtime.contains("\"kind\":\"ui-stopped\""))
        assertTrue(runtime.contains("interactive="))
        assertFalse("ui-stopped must not evict event-history.json", reports["event-history.json"].orEmpty().contains("ui-stopped"))
    }
}
