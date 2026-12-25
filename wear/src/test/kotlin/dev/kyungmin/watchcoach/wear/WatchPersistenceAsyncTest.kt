package dev.kyungmin.watchcoach.wear

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.hardware.SensorManager
import android.os.Vibrator
import dev.kyungmin.watchcoach.core.CaptureValidator
import dev.kyungmin.watchcoach.core.SensorCaptureFormat
import dev.kyungmin.watchcoach.core.SensorCaptureRecord
import dev.kyungmin.watchcoach.core.SensorSample
import dev.kyungmin.watchcoach.core.WearSync
import dev.kyungmin.watchcoach.core.WireCodec
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowVibrator
import java.io.File
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchPersistenceAsyncTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val vibrator get() = shadowOf(app.getSystemService(Vibrator::class.java))
    private fun field(name: String) = WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun call(service: WearWorkoutService, name: String): Any? =
        WearWorkoutService::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(service)

    @Before fun resetVibrator() = ShadowVibrator.reset()

    private fun newService(): Pair<org.robolectric.android.controller.ServiceController<WearWorkoutService>, WearWorkoutService> {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        field("sensorManager").set(service, app.getSystemService(SensorManager::class.java))
        val sink = object : ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>()) {
            override fun execute(command: Runnable) = Unit
        }
        field("outboundExecutor").set(service, sink)
        field("captureTransferExecutor").set(service, sink)
        return controller to service
    }

    private fun startCommand(revision: Long = 1L, targetReps: Int = 10) = Intent()
        .putExtra("command", "START")
        .putExtra("session", "async-perf-session")
        .putExtra("exerciseId", "barbell_biceps_curl")
        .putExtra("exerciseName", "바벨 컬")
        .putExtra("setId", "set-1")
        .putExtra("attemptId", "attempt-1")
        .putExtra("setIndex", 0)
        .putExtra("targetReps", targetReps)
        .putExtra("restSeconds", 60)
        .putExtra("commandRevision", revision)

    private fun appendSample(service: WearWorkoutService, index: Int) {
        val ns = 1_000_000_000L + index * 20_000_000L
        WearWorkoutService::class.java.getDeclaredMethod("appendCaptureRecord", SensorCaptureRecord::class.java)
            .apply { isAccessible = true }
            .invoke(service, SensorCaptureRecord(SensorSample(ns, 0f, 0f, 9.8f, 0.1f, 0f, 0f)))
        field("lastCaptureTimestampNs").setLong(service, ns)
    }

    private fun recordRep(service: WearWorkoutService, repTimeNs: Long) {
        WearWorkoutService::class.java.getDeclaredMethod(
            "recordDetectedRepAt",
            Long::class.javaPrimitiveType,
            java.lang.Long::class.java,
            Long::class.javaPrimitiveType,
        ).apply { isAccessible = true }.invoke(service, repTimeNs, null, 0L)
    }

    private fun completeSetManual(service: WearWorkoutService) {
        WearWorkoutService::class.java.getDeclaredMethod("completeSet", Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(service, true)
    }

    private fun persistenceExecutor(service: WearWorkoutService): ThreadPoolExecutor =
        field("persistenceExecutor").get(service) as ThreadPoolExecutor

    private fun wrapRuntimePrefs(
        service: WearWorkoutService,
        failCommit: () -> Boolean = { false },
        onCommit: (threadName: String, stateJson: String?) -> Unit = { _, _ -> },
    ) {
        val real = app.getSharedPreferences("workout-runtime", Context.MODE_PRIVATE)
        val prefs = Proxy.newProxyInstance(SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            if (method.name != "edit") method.invoke(real, *(args ?: emptyArray())) else {
                val editor = real.edit()
                var stagedState: String? = null
                var wrapper: Any? = null
                wrapper = Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { _, editMethod, editArgs ->
                    when (editMethod.name) {
                        "putString" -> {
                            if (editArgs != null && editArgs[0] == "state") stagedState = editArgs[1] as? String
                            editor.putString(editArgs!![0] as String, editArgs[1] as? String)
                            wrapper
                        }
                        "commit" -> {
                            onCommit(Thread.currentThread().name, stagedState)
                            if (failCommit()) false else editor.commit()
                        }
                        else -> {
                            val result = editMethod.invoke(editor, *(editArgs ?: emptyArray()))
                            if (result === editor) wrapper else result
                        }
                    }
                }
                wrapper
            }
        } as SharedPreferences
        field("runtimePrefs\$delegate").set(service, lazyOf(prefs))
    }

    @Test
    fun repDetectionAndChunkRolloverAvoidMainThreadDiskWrites() {
        val (controller, service) = newService()
        try {
            service.onStartCommand(startCommand(1L), 0, 1)
            field("measurementReady").setBoolean(service, true)

            val callerThread = Thread.currentThread().name
            val commitThreads = Collections.synchronizedList(mutableListOf<String>())
            wrapRuntimePrefs(service) { threadName, _ -> commitThreads += threadName }

            val gateEntered = CountDownLatch(1)
            val releaseGate = CountDownLatch(1)
            persistenceExecutor(service).execute {
                gateEntered.countDown()
                releaseGate.await(5, TimeUnit.SECONDS)
            }
            assertTrue(gateEntered.await(5, TimeUnit.SECONDS))

            // 1) Rollover at 1000 samples must NOT run disk writes on the sensor/main thread.
            repeat(1000) { i -> appendSample(service, i) }
            assertEquals("Rollover must not commit SharedPreferences on caller thread", 0, commitThreads.size)
            assertEquals(1, (field("captureChunkFiles").get(service) as List<*>).size)
            assertFalse("Chunk file must not be written synchronously on caller thread",
                ((field("captureChunkFiles").get(service) as List<*>).single() as File).exists())

            // 2) Rep detection must vibrate immediately and offload persistence without blocking caller thread.
            appendSample(service, 1000)
            ShadowVibrator.reset()
            recordRep(service, 25_000_000_000L)
            assertEquals("Rep haptic must fire immediately", 100L, vibrator.milliseconds)
            assertEquals("Rep save must not commit on caller thread", 0, commitThreads.size)

            releaseGate.countDown()
            assertTrue(service.drainPersistence())

            assertEquals(2, commitThreads.size)
            assertTrue("All async commits must run on watchcoach-persistence", commitThreads.all { it == "watchcoach-persistence" })
            assertTrue("No async commit may run on caller thread", commitThreads.none { it == callerThread })
            val chunks = field("captureChunkFiles").get(service) as List<*>
            assertEquals(2, chunks.size)
            assertEquals(1000, SensorCaptureFormat.read((chunks[0] as File).inputStream()).sampleCount)
            assertEquals(1, SensorCaptureFormat.read((chunks[1] as File).inputStream()).sampleCount)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun rapidConsecutiveRepsPersistInStrictFifoOrder() {
        val (controller, service) = newService()
        try {
            service.onStartCommand(startCommand(1L), 0, 1)
            field("measurementReady").setBoolean(service, true)

            val persistedRepsSequence = Collections.synchronizedList(mutableListOf<Int>())
            wrapRuntimePrefs(service) { _, stateJson ->
                stateJson?.let { persistedRepsSequence += JSONObject(it).getInt("reps") }
            }

            val gateEntered = CountDownLatch(1)
            val releaseGate = CountDownLatch(1)
            persistenceExecutor(service).execute {
                gateEntered.countDown()
                releaseGate.await(5, TimeUnit.SECONDS)
            }
            assertTrue(gateEntered.await(5, TimeUnit.SECONDS))

            // Fire 3 consecutive reps with interleaved samples while the persistence worker is backlogged.
            for (rep in 1..3) {
                val base = (rep - 1) * 5
                repeat(5) { offset -> appendSample(service, base + offset) }
                recordRep(service, (rep * 3L) * 1_000_000_000L)
            }
            assertEquals(0, persistedRepsSequence.size)

            releaseGate.countDown()
            assertTrue(service.drainPersistence())

            assertEquals("Runtime commits must preserve strict FIFO rep order", listOf(1, 2, 3), persistedRepsSequence)
            val finalState = JSONObject(app.getSharedPreferences("workout-runtime", Context.MODE_PRIVATE).getString("state", null)!!)
            assertEquals(3, finalState.getInt("reps"))
            assertEquals(15, finalState.getInt("captureSampleCount"))
            assertEquals(3, finalState.getJSONArray("chunks").length())
            val chunks = field("captureChunkFiles").get(service) as List<*>
            assertEquals(3, chunks.size)
            val docs = chunks.map { SensorCaptureFormat.read((it as File).inputStream()) }
            assertEquals(listOf(5, 5, 5), docs.map { it.sampleCount })
            assertTrue(docs.zipWithNext().all { (a, b) -> a.endMonotonicNs!! < b.startMonotonicNs!! })
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun completeSetFlushesBackloggedAsyncSavesAndPreservesFullRawCapture() {
        val (controller, service) = newService()
        try {
            service.onStartCommand(startCommand(1L), 0, 1)
            field("measurementReady").setBoolean(service, true)

            val gateEntered = CountDownLatch(1)
            val releaseGate = CountDownLatch(1)
            persistenceExecutor(service).execute {
                gateEntered.countDown()
                releaseGate.await(5, TimeUnit.SECONDS)
            }
            assertTrue(gateEntered.await(5, TimeUnit.SECONDS))

            repeat(10) { i -> appendSample(service, i) }
            recordRep(service, 3_000_000_000L)
            repeat(10) { i -> appendSample(service, 10 + i) }
            recordRep(service, 6_000_000_000L)
            repeat(5) { i -> appendSample(service, 20 + i) }

            // Release the backlogged worker shortly after completeSet enters its flush barrier.
            val releaser = Thread {
                Thread.sleep(40)
                releaseGate.countDown()
            }
            releaser.start()

            completeSetManual(service)
            releaser.join(5_000)

            val kcsFile = app.filesDir.listFiles()!!.single { it.name.endsWith(".kcs") }
            val manifestFile = app.filesDir.listFiles()!!.single { it.name.endsWith(".manifest") }
            val validated = CaptureValidator.validate(WireCodec.decode(manifestFile.readText()), kcsFile.readBytes())
            assertEquals(25, validated.document.sampleCount)
            assertEquals(0, validated.document.validateTimestamps().size)
            val expectedTimestamps = (0 until 25).map { 1_000_000_000L + it * 20_000_000L }
            assertEquals(expectedTimestamps, validated.document.records.map { it.sample.timestampNs })
            val completion = WearSync.parse(field("pendingCompletion").get(service) as String)
            assertEquals("2", completion[5])
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun transientAsyncChunkFailureRetainsSamplesAndRecoversOnCompleteSet() {
        val (controller, service) = newService()
        try {
            service.onStartCommand(startCommand(1L), 0, 1)
            field("measurementReady").setBoolean(service, true)

            // Block chunk journal creation so async writes fail on disk.
            val obstruction = File(app.filesDir, "capture-checkpoint.json.incoming").apply { mkdirs() }
            assertTrue(obstruction.isDirectory)

            repeat(5) { i -> appendSample(service, i) }
            recordRep(service, 3_000_000_000L)
            repeat(5) { i -> appendSample(service, 5 + i) }
            recordRep(service, 6_000_000_000L)

            assertFalse("Drain must report failure while disk obstruction persists", service.drainPersistence())

            // Clear the transient disk failure; completeSet must retry retained chunks in order with zero sample loss.
            assertTrue(obstruction.delete())
            completeSetManual(service)

            val kcsFile = app.filesDir.listFiles()!!.single { it.name.endsWith(".kcs") }
            val manifestFile = app.filesDir.listFiles()!!.single { it.name.endsWith(".manifest") }
            val validated = CaptureValidator.validate(WireCodec.decode(manifestFile.readText()), kcsFile.readBytes())
            assertEquals(10, validated.document.sampleCount)
            assertEquals((0 until 10).map { 1_000_000_000L + it * 20_000_000L }, validated.document.records.map { it.sample.timestampNs })
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun destroyFlushesAsyncSavesAndRestartRestoresRepsAndRawSamples() {
        val (firstController, first) = newService()
        first.onStartCommand(startCommand(1L), 0, 1)
        field("measurementReady").setBoolean(first, true)

        repeat(6) { i -> appendSample(first, i) }
        recordRep(first, 3_000_000_000L)
        repeat(6) { i -> appendSample(first, 6 + i) }
        recordRep(first, 6_000_000_000L)
        // Destroy immediately without manually waiting on persistenceExecutor.
        firstController.destroy()

        val (secondController, restored) = newService()
        try {
            assertEquals(2, field("reps").getInt(restored))
            assertEquals(12, field("captureSampleCount").getInt(restored))
            val chunks = field("captureChunkFiles").get(restored) as List<*>
            assertEquals(2, chunks.size)
            val totalSamples = chunks.sumOf { SensorCaptureFormat.read((it as File).inputStream()).sampleCount }
            assertEquals(12, totalSamples)
        } finally {
            secondController.destroy()
        }
    }

    @Test
    fun processKillAfterAsyncChunkWriteWithFailedPrefsCommitRecoversFromChunkJournal() {
        val (firstController, first) = newService()
        first.onStartCommand(startCommand(1L), 0, 1)
        field("measurementReady").setBoolean(first, true)

        wrapRuntimePrefs(first, failCommit = { true })
        repeat(4) { i -> appendSample(first, i) }
        recordRep(first, 3_000_000_000L)
        // Wait for async worker to write chunkJournal + chunk and fail runtimePrefs.commit().
        assertTrue(first.drainPersistence())
        assertTrue(File(app.filesDir, "capture-checkpoint.json").isFile)
        // Stale runtimePrefs still has reps=0, simulating crash before commit succeeded.
        val stalePrefsState = JSONObject(app.getSharedPreferences("workout-runtime", Context.MODE_PRIVATE).getString("state", null)!!)
        assertEquals(0, stalePrefsState.getInt("reps"))

        // Do NOT call firstController.destroy(): simulate hard process kill, then cold restart.
        val (secondController, restored) = newService()
        try {
            assertEquals(1, field("reps").getInt(restored))
            assertEquals(4, field("captureSampleCount").getInt(restored))
            val chunks = field("captureChunkFiles").get(restored) as List<*>
            assertEquals(1, chunks.size)
            assertEquals(4, SensorCaptureFormat.read((chunks.single() as File).inputStream()).sampleCount)
        } finally {
            secondController.destroy()
            persistenceExecutor(first).shutdownNow()
        }
    }

    @Test
    fun synchronousCheckpointCommitsRuntimePreferencesOnce() {
        val (controller, service) = newService()
        try {
            service.onStartCommand(startCommand(1L), 0, 1)
            val commits = intArrayOf(0)
            wrapRuntimePrefs(service) { _, _ -> commits[0]++ }
            repeat(5) { i -> appendSample(service, i) }

            assertEquals(true, call(service, "checkpoint"))
            assertEquals("checkpoint() with buffered samples should commit SharedPreferences once, not twice", 1, commits[0])
        } finally {
            controller.destroy()
        }
    }
}
