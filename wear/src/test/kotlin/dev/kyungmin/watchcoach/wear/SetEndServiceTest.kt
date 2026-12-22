package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Looper
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SetEndServiceTest {
    private fun field(name: String) = WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun rep(service: WearWorkoutService) = WearWorkoutService::class.java.getDeclaredMethod("recordDetectedRep").apply { isAccessible = true }.invoke(service)
    private fun start(service: WearWorkoutService) {
        service.onStartCommand(Intent().putExtra("command", "START").putExtra("session", "set-end-session")
            .putExtra("exerciseId", "external_rotation").putExtra("targetReps", 10), 0, 1)
        field("measurementReady").set(service, true)
    }
    @Test fun tenThenQuietCompletesWithoutAButtonAndLateRepCannotChangeIt() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            start(service)
            repeat(10) { rep(service) }
            assertTrue(field("running").getBoolean(service))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3100))
            assertFalse(field("running").getBoolean(service))
            rep(service)
            assertEquals(10, field("reps").getInt(service))
            assertEquals("SET_COMPLETE", WearSync.parse(field("pendingCompletion").get(service) as String)[9])
        } finally { controller.destroy() }
    }
    @Test fun currentWeightAndSameAttemptSyncPreserveCountingAndAutomaticCompletion() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            start(service)
            field("setId").set(service, "set"); field("attemptId").set(service, "attempt")
            repeat(5) { rep(service) }
            val detector = field("forearmRotationDetector").get(service)
            fun command(type: String) = Intent().putExtra("command", type).putExtra("session", "set-end-session")
                .putExtra("exerciseId", "external_rotation").putExtra("setId", "set").putExtra("attemptId", "attempt")
                .putExtra("weightKg", 35.0)
            service.onStartCommand(command("EDIT_SET").putExtra("which", "CURRENT").putExtra("reps", -1), 0, 2)
            service.onStartCommand(command("SYNC").putExtra("syncPhase", "WORKING"), 0, 3)
            assertEquals(35.0, field("weightKg").get(service) as Double, 0.0)
            assertEquals(5, field("reps").getInt(service))
            assertSame(detector, field("forearmRotationDetector").get(service))
            assertTrue(field("measurementReady").getBoolean(service))
            repeat(5) { rep(service) }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3100))
            assertFalse(field("running").getBoolean(service))
            assertEquals("10", WearSync.parse(field("pendingCompletion").get(service) as String)[5])
        } finally { controller.destroy() }
    }

    @Test fun continuousExtraRepsReachTwelveBeforeAutomaticCompletion() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            start(service)
            repeat(12) {
                rep(service)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(900))
            }
            assertEquals(12, field("reps").getInt(service))
            assertTrue(field("running").getBoolean(service))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2200))
            assertFalse(field("running").getBoolean(service))
            assertEquals("12", WearSync.parse(field("pendingCompletion").get(service) as String)[5])
        } finally { controller.destroy() }
    }
    @Test fun manualExerciseNeverUsesInactivityToComplete() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            start(service)
            field("trackingProfile").set(service, ExerciseTrackingProfiles.resolve("leg_extension"))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(4000))
            assertTrue(field("running").getBoolean(service))
            assertEquals(0, field("reps").getInt(service))
        } finally { controller.destroy() }
    }
    @Test fun editorPauseBlocksRepsAndEndGateAndSurvivesRestart() {
        var controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        var service = controller.get()
        start(service)
        rep(service)
        fun edit(type: String) = Intent().putExtra("command", type).putExtra("session", "set-end-session")
            .putExtra("setId", "set").putExtra("attemptId", "attempt")
        field("setId").set(service, "set"); field("attemptId").set(service, "attempt")
        service.onStartCommand(edit("COUNTING_PAUSE"), 0, 2)
        val detector = field("forearmRotationDetector").get(service) as ForearmRotationRepDetector
        val diagnostics = detector.diagnostics()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(20))
        fun sample(type: Int, values: FloatArray) {
            val event = android.hardware.SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.newInstance(3)
            event.sensor = org.robolectric.shadows.ShadowSensor.newInstance(type)
            event.timestamp = android.os.SystemClock.elapsedRealtimeNanos(); event.accuracy = 3
            values.copyInto(event.values); service.onSensorChanged(event)
        }
        sample(android.hardware.Sensor.TYPE_ACCELEROMETER, floatArrayOf(0f, 0f, 9.8f))
        sample(android.hardware.Sensor.TYPE_GYROSCOPE, floatArrayOf(2f, 0f, 0f))
        assertEquals(diagnostics, detector.diagnostics())
        assertEquals(1, field("captureSampleCount").getInt(service))
        repeat(3) { rep(service) }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(4000))
        assertEquals(1, field("reps").getInt(service))
        assertTrue(field("running").getBoolean(service))
        controller.destroy()
        controller = Robolectric.buildService(WearWorkoutService::class.java).create(); service = controller.get()
        try {
            assertTrue(field("countingPaused").getBoolean(service))
            rep(service)
            assertEquals(1, field("reps").getInt(service))
            service.onStartCommand(edit("COUNTING_RESUME"), 0, 3)
            assertFalse(field("countingPaused").getBoolean(service))
            assertNotSame(detector, field("forearmRotationDetector").get(service))
            rep(service)
            assertEquals(2, field("reps").getInt(service))
            service.onStartCommand(edit("COUNTING_PAUSE"), 0, 4)
            WearWorkoutService::class.java.getDeclaredMethod("completeSet", Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(service, true)
            assertFalse(field("countingPaused").getBoolean(service))
            assertEquals(2, field("reps").getInt(service))
        } finally { controller.destroy() }
    }

    private fun edit(type: String) = Intent().putExtra("command", type).putExtra("session", "set-end-session")
        .putExtra("setId", "set").putExtra("attemptId", "attempt")
    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test fun closingTheEditorAfterTheLastRepRestartsTheQuietWaitWithoutCountingTheEdit() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            start(service)
            field("setId").set(service, "set"); field("attemptId").set(service, "attempt")
            repeat(8) { rep(service) }
            service.onStartCommand(edit("COUNTING_PAUSE"), 0, 2)
            idle(20_000)
            assertTrue("an open editor never ends the set", field("running").getBoolean(service))
            service.onStartCommand(edit("COUNTING_RESUME"), 0, 3)
            idle(6_500)
            assertTrue("the edit itself is not part of the quiet wait", field("running").getBoolean(service))
            idle(1_000)
            assertFalse(field("running").getBoolean(service))
            assertEquals("8", WearSync.parse(field("pendingCompletion").get(service) as String)[5])
        } finally { controller.destroy() }
    }

    @Test fun aRepAfterTheEditorMovesTheQuietWaitToThatRep() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            start(service)
            field("setId").set(service, "set"); field("attemptId").set(service, "attempt")
            repeat(3) { rep(service) }
            // Opening the editor twice before another rep keeps the last rep as the basis.
            repeat(2) { i ->
                service.onStartCommand(edit("COUNTING_PAUSE"), 0, 2 + i * 2)
                idle(5_000)
                service.onStartCommand(edit("COUNTING_RESUME"), 0, 3 + i * 2)
            }
            idle(5_000)
            rep(service)
            idle(5_000)
            assertTrue(field("running").getBoolean(service))
            idle(2_500)
            assertFalse(field("running").getBoolean(service))
            assertEquals("4", WearSync.parse(field("pendingCompletion").get(service) as String)[5])
        } finally { controller.destroy() }
    }

    @Test fun editingBeforeTheFirstRepNeverEndsTheSet() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            start(service)
            field("setId").set(service, "set"); field("attemptId").set(service, "attempt")
            service.onStartCommand(edit("COUNTING_PAUSE"), 0, 2)
            idle(3_000)
            service.onStartCommand(edit("COUNTING_RESUME"), 0, 3)
            idle(15_000)
            assertTrue(field("running").getBoolean(service))
        } finally { controller.destroy() }
    }

    @Test fun theLastRepBeforeTheEditorSurvivesARestartButNotTheNextSet() {
        var controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        var service = controller.get()
        start(service)
        field("setId").set(service, "set"); field("attemptId").set(service, "attempt")
        repeat(8) { rep(service) }
        service.onStartCommand(edit("COUNTING_PAUSE"), 0, 2)
        controller.destroy()
        controller = Robolectric.buildService(WearWorkoutService::class.java).create(); service = controller.get()
        try {
            service.onStartCommand(edit("COUNTING_RESUME"), 0, 3)
            idle(15_000)
            assertTrue("a restarted set first waits for the still start", field("running").getBoolean(service))
            val begin = WearWorkoutService::class.java.getDeclaredMethod("beginMeasurementCounting").apply { isAccessible = true }
            begin.invoke(service)
            idle(6_500)
            assertTrue(field("running").getBoolean(service))
            idle(1_000)
            assertFalse(field("running").getBoolean(service))
            assertEquals("8", WearSync.parse(field("pendingCompletion").get(service) as String)[5])

            field("pendingCompletion").set(service, null) // the phone acknowledged the finished set
            service.onStartCommand(Intent().putExtra("command", "SET").putExtra("session", "set-end-session")
                .putExtra("exerciseId", "external_rotation").putExtra("targetReps", 10).putExtra("setIndex", 1)
                .putExtra("setId", "next").putExtra("attemptId", "next-attempt"), 0, 4)
            assertEquals("next", field("setId").get(service))
            begin.invoke(service)
            idle(15_000)
            assertTrue("the next set has no rep yet", field("running").getBoolean(service))
        } finally { controller.destroy() }
    }

    /** Sensor events of one instant; the clock moves on by [advanceMs] first. */
    private fun sample(service: WearWorkoutService, advanceMs: Long = 20): Long {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(advanceMs))
        val now = android.os.SystemClock.elapsedRealtimeNanos()
        for ((type, z) in listOf(android.hardware.Sensor.TYPE_ACCELEROMETER to 9.8f, android.hardware.Sensor.TYPE_GYROSCOPE to 0f)) {
            val event = android.hardware.SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType).apply { isAccessible = true }.newInstance(3)
            event.sensor = org.robolectric.shadows.ShadowSensor.newInstance(type); event.timestamp = now; event.accuracy = 3
            event.values[2] = z; service.onSensorChanged(event)
        }
        return now
    }
    private fun manifestMarks(service: WearWorkoutService): Pair<List<CountingExclusion>, SensorCaptureDocument> {
        val files = service.filesDir.listFiles().orEmpty()
        val manifest = WireCodec.decode(files.single { it.name.endsWith(".manifest") }.readText())
        return CountingExclusion.decode(manifest.payload.getValue(CountingExclusion.PAYLOAD_KEY)) to
            files.single { it.name.startsWith("capture-") && it.name.endsWith(".kcs") }.inputStream().use(SensorCaptureFormat::read)
    }
    private fun complete(service: WearWorkoutService) = WearWorkoutService::class.java.getDeclaredMethod("completeSet", Boolean::class.javaPrimitiveType)
        .apply { isAccessible = true }.invoke(service, true)

    @Test fun theRecordingMarksEveryEditAcrossARestartAndUpToTheEndOfTheSet() {
        var controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        var service = controller.get()
        start(service)
        field("setId").set(service, "set"); field("attemptId").set(service, "attempt")
        val counted = mutableListOf<Long>(); val edited = mutableListOf<Long>()
        repeat(3) { counted += sample(service) }
        service.onStartCommand(edit("COUNTING_PAUSE"), 0, 2)
        repeat(3) { edited += sample(service) }
        controller.destroy()
        controller = Robolectric.buildService(WearWorkoutService::class.java).create(); service = controller.get()
        try {
            repeat(2) { edited += sample(service) }
            service.onStartCommand(edit("COUNTING_RESUME"), 0, 3)
            field("measurementReady").set(service, true)
            repeat(3) { counted += sample(service) }
            service.onStartCommand(edit("COUNTING_PAUSE"), 0, 4)
            repeat(2) { edited += sample(service) }
            complete(service)
            val (marks, recording) = manifestMarks(service)
            assertEquals(2, marks.size)
            val times = recording.records.map { it.sample.timestampNs }
            assertEquals("the original samples all stay", (counted + edited).sorted(), times)
            assertEquals(counted, times.filter { t -> marks.none { t in it } })
            assertEquals("the next recording starts unmarked", 0, (field("countingExclusions").get(service) as List<*>).size)
            assertNull(field("countingExcludedAfterNs").get(service))
        } finally { controller.destroy() }
    }

    @Test fun aSetWithoutAnEditCarriesNoMark() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            start(service)
            repeat(4) { sample(service) }
            complete(service)
            assertTrue(manifestMarks(service).first.isEmpty())
        } finally { controller.destroy() }
    }

    @Test fun pausingTheWorkoutWhileEditingClosesTheMarkThere() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            start(service)
            field("setId").set(service, "set"); field("attemptId").set(service, "attempt")
            val first = sample(service)
            service.onStartCommand(edit("COUNTING_PAUSE"), 0, 2)
            sample(service)
            for (name in listOf("pauseSession", "resumeSession")) WearWorkoutService::class.java.declaredMethods
                .first { it.name == name }.apply { isAccessible = true }.let { m -> if (m.parameterCount == 0) m.invoke(service) else m.invoke(service, null) }
            field("measurementReady").set(service, true)
            val last = sample(service)
            complete(service)
            val (marks, recording) = manifestMarks(service)
            assertEquals(listOf(first, last), recording.records.map { it.sample.timestampNs }.filter { t -> marks.none { t in it } })
        } finally { controller.destroy() }
    }

    private fun send(service: WearWorkoutService, type: String, id: Int) =
        service.onStartCommand(Intent().putExtra("command", type).putExtra("session", "set-end-session"), 0, id)

    @Test fun resumingAPausedWorkoutAfterTheLastRepStillEndsTheSet() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            start(service)
            repeat(8) { rep(service) }
            send(service, "PAUSE", 2)
            assertTrue(field("paused").getBoolean(service))
            send(service, "PAUSE", 3)   // a repeated message must not lose it
            idle(20_000)
            assertNull("a paused workout never ends the set", field("pendingCompletion").get(service))
            send(service, "RESUME", 4)
            assertTrue(field("running").getBoolean(service))
            if (!field("measurementReady").getBoolean(service)) WearWorkoutService::class.java.getDeclaredMethod("beginMeasurementCounting")
                .apply { isAccessible = true }.invoke(service)
            idle(6_500)
            assertTrue("the pause itself is not part of the quiet wait", field("running").getBoolean(service))
            idle(1_000)
            assertFalse(field("running").getBoolean(service))
            assertEquals("8", WearSync.parse(field("pendingCompletion").get(service) as String)[5])
        } finally { controller.destroy() }
    }

    @Test fun aPausedSetSurvivesARestartAndStillEndsAfterResuming() {
        var controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        var service = controller.get()
        start(service)
        repeat(8) { rep(service) }
        send(service, "PAUSE", 2)
        controller.destroy()
        controller = Robolectric.buildService(WearWorkoutService::class.java).create(); service = controller.get()
        try {
            assertTrue(field("paused").getBoolean(service))
            assertEquals(8, field("reps").getInt(service))
            send(service, "RESUME", 3)
            WearWorkoutService::class.java.getDeclaredMethod("beginMeasurementCounting").apply { isAccessible = true }.invoke(service)
            idle(7_500)
            assertFalse(field("running").getBoolean(service))
            assertEquals("8", WearSync.parse(field("pendingCompletion").get(service) as String)[5])
        } finally { controller.destroy() }
    }

    @Test fun pausingBeforeTheFirstRepNeverEndsTheSet() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            start(service)
            send(service, "PAUSE", 2); send(service, "RESUME", 3)
            field("measurementReady").set(service, true)
            idle(15_000)
            assertTrue(field("running").getBoolean(service))
        } finally { controller.destroy() }
    }
}
