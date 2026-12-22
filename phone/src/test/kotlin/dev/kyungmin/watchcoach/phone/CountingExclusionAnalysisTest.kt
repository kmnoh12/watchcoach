package dev.kyungmin.watchcoach.phone

import android.os.Looper
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream

/** The received recording is analysed without the stretch the watch marked as a set edit; one without marks reads as before. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CountingExclusionAnalysisTest {
    private fun analysed(name: String, marked: Boolean, editReps: Int = 3): SetAnalysisUi {
        val app = RuntimeEnvironment.getApplication()
        var ns = 1_000_000_000L
        val records = mutableListOf<SensorCaptureRecord>()
        fun feed(n: Int, rate: Float) = repeat(n) {
            records += SensorCaptureRecord(SensorSample(ns, 0f, 0f, 9.80665f, 0f, 0f, rate, sensorAccuracy = 3),
                accelerationTimestampNs = ns, gyroscopeTimestampNs = ns, receivedElapsedNs = ns + 1_000_000, accelerationAccuracy = 3)
            ns += 20_000_000L
        }
        fun rotations(n: Int) { repeat(n) { feed(35, 1.45f); feed(12, 0f); feed(35, -1.45f); feed(12, 0f) }; feed(40, 0f) }
        feed(50, 0f); rotations(4)
        val from = ns - 20_000_000L
        rotations(editReps)
        val until = ns - 20_000_000L
        rotations(4)
        val bytes = ByteArrayOutputStream().apply { SensorCaptureFormat.write(this, records, 50.0) }.toByteArray()
        val manifest = WireMessages.captureManifest(name, "external_rotation", "set", name, 2, "NONE", records.size, 50.0, 50.0,
            records.first().sample.timestampNs, records.last().sample.timestampNs, SensorCaptureFormat.sha256(bytes), bytes.size.toLong(), 8,
            "external_rotation", "회전", 0, "attempt").let {
            if (marked) it.copy(payload = it.payload + (CountingExclusion.PAYLOAD_KEY to CountingExclusion.encode(listOf(CountingExclusion(from, until))))) else it
        }
        val inbox = CaptureInbox(app, app.getSharedPreferences("wear-sync", 0))
        inbox.receive(manifest, bytes).getOrThrow()
        val service = Robolectric.buildService(PhoneWearListenerService::class.java).create()
        try {
            val deadline = System.nanoTime() + 10_000_000_000L
            while (!inbox.analysisSucceeded(name) && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                ShadowLooper.getAllLoopers().filter { it.thread.name == "queued-work-looper" }.forEach { shadowOf(it).idle() }
                Thread.yield()
            }
            assertTrue(inbox.analysisSucceeded(name))
            return SetAnalysisStore(app).loadForSession(name).values.single()
        } finally { service.destroy() }
    }

    @Test fun theMarkedEditIsLeftOut() {
        val plain = analysed("plain", marked = false, editReps = 0)
        val marked = analysed("marked", marked = true)
        assertEquals(8, plain.phoneReps)
        assertEquals(8, marked.phoneReps)
        assertEquals(8, marked.confirmedReps)
        assertEquals(plain.signalQuality, marked.signalQuality)
    }
    @Test fun aRecordingWithoutMarksStillReads() = assertEquals(11, analysed("unmarked", false).phoneReps)
}
