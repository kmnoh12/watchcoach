package dev.kyungmin.watchcoach.wear

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.hardware.SensorManager
import dev.kyungmin.watchcoach.core.SensorCaptureFormat
import dev.kyungmin.watchcoach.core.SensorCaptureRecord
import dev.kyungmin.watchcoach.core.SensorSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CaptureChunkWriteCountTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private fun field(name: String) = WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun call(s: WearWorkoutService, name: String): Any? =
        WearWorkoutService::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(s)

    private fun service(): WearWorkoutService {
        val s = Robolectric.buildService(WearWorkoutService::class.java).get()
        field("sensorManager").set(s, app.getSystemService(SensorManager::class.java))
        val sink = object : ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>()) {
            override fun execute(command: Runnable) = Unit
        }
        field("outboundExecutor").set(s, sink); field("captureTransferExecutor").set(s, sink)
        return s
    }

    private fun startCommand(revision: Long) = Intent().putExtra("command", "START")
        .putExtra("session", "original-session").putExtra("exerciseId", "external_rotation")
        .putExtra("exerciseName", "외회전").putExtra("setId", "original-set").putExtra("attemptId", "original-attempt")
        .putExtra("setIndex", 0).putExtra("targetReps", 10).putExtra("commandRevision", revision)

    private fun append(s: WearWorkoutService, index: Int) {
        val ns = 1_000_000_000L + index * 20_000_000L
        WearWorkoutService::class.java.getDeclaredMethod("appendCaptureRecord", SensorCaptureRecord::class.java)
            .apply { isAccessible = true }.invoke(s, SensorCaptureRecord(SensorSample(ns, 0f, 0f, 9.8f, 0f, 0f, 0f)))
    }

    private fun countRuntimeCommits(s: WearWorkoutService, writes: IntArray) {
        val real = app.getSharedPreferences("workout-runtime", Context.MODE_PRIVATE)
        val prefs = Proxy.newProxyInstance(SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            if (method.name != "edit") method.invoke(real, *(args ?: emptyArray())) else {
                val editor = real.edit()
                var wrapper: Any? = null
                wrapper = Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { _, editMethod, editArgs ->
                    when (editMethod.name) {
                        "commit" -> { writes[0]++; editor.commit() }
                        "apply" -> { writes[0]++; editor.apply(); null }
                        else -> {
                            val result = editMethod.invoke(editor, *(editArgs ?: emptyArray()))
                            if (result === editor) wrapper else result
                        }
                    }
                }
                wrapper
            }
        } as SharedPreferences
        field("runtimePrefs\$delegate").set(s, lazyOf(prefs))
    }

    @Test
    fun repLessSensorBatchesDoNotRewriteStateFileOrPreferences() {
        val s = service()
        s.onStartCommand(startCommand(1), 0, 1)
        val writes = intArrayOf(0)
        countRuntimeCommits(s, writes)
        val journal = File(app.filesDir, "capture-checkpoint.json")

        repeat(999) { index -> append(s, index) }

        assertEquals("999 samples (20 s at 50 Hz) without a rep must not write runtime preferences", 0, writes[0])
        assertEquals("999 samples without a rep must not write capture chunks or the state file", 0,
            (field("captureChunkFiles").get(s) as List<*>).size)
        assertFalse(journal.isFile)
        assertEquals(999, field("captureSampleCount").get(s))

        assertEquals(true, call(s, "checkpoint"))
        val chunks = field("captureChunkFiles").get(s) as List<*>
        assertEquals("A checkpoint still saves the buffered capture at once", 1, chunks.size)
        assertEquals(999, SensorCaptureFormat.read((chunks.single() as File).inputStream()).sampleCount)
        assertTrue("A checkpoint still persists the workout state at once", writes[0] >= 1)
        assertFalse("The checkpoint journal is retired", journal.isFile)
        assertTrue("The saved session state is present", app.getSharedPreferences("workout-runtime", Context.MODE_PRIVATE)
            .getString("state", null)!!.contains("original-session"))
    }
}
