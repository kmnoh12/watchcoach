package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

/** Deleting a workout takes its heart rate and calories with it, keeps its motion captures, and touches no other workout. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeletedWorkoutDataTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val sync get() = app.getSharedPreferences("wear-sync", Context.MODE_PRIVATE)
    private val inbox get() = CaptureInbox(app, sync)
    private val finished get() = FinishedWorkoutStore(app)
    private fun prefs(name: String) = app.getSharedPreferences(name, Context.MODE_PRIVATE)
    private fun captureFiles() = File(app.filesDir, "captures").list().orEmpty().toSet()

    private fun manifest(id: String, session: String): Pair<WireEnvelope, ByteArray> {
        val records = (0 until 100).map { SensorCaptureRecord(SensorSample(1_000L + it * 20_000_000L, it * .01f, 0f, 9.8f, 0f, 0f, 0f, 3),
            heartRateBpm = 120 + it % 5, accelerationTimestampNs = 900L + it * 20_000_000L, gyroscopeTimestampNs = 1_000L + it * 20_000_000L,
            receivedElapsedNs = 2_000L + it * 20_000_000L, accelerationAccuracy = 3, heartRateTimestampNs = 500L) }
        val bytes = ByteArrayOutputStream().also { SensorCaptureFormat.write(it, records, 50.0) }.toByteArray()
        return WireMessages.captureManifest(session, "dumbbell_curl", "set", id, SensorCaptureFormat.FORMAT_VERSION, "NONE",
            records.size, 50.0, 50.0, records.first().sample.timestampNs, records.last().sample.timestampNs,
            SensorCaptureFormat.sha256(bytes), bytes.size.toLong()) to bytes
    }
    /** 24 fields as the listener writes them; 9 and 10 are average and peak heart rate. */
    private val analysis = List(24) { "f$it" }.joinToString("|")
    private val withoutHeart = List(24) { if (it in 9..10) "" else "f$it" }.joinToString("|")
    private fun motion(id: String) = inbox.readCapture(id).getOrThrow().validated.document.records
    private fun hasHeartRate(id: String) = motion(id).any { it.heartRateBpm != null || it.heartRateTimestampNs != null }
    private fun capture(id: String, session: String) {
        val (manifest, bytes) = manifest(id, session)
        inbox.receive(manifest, bytes).getOrThrow()
        SetAnalysisStore(app).persistAnalysis(manifest, analysis)
    }
    private fun workout(id: String) {
        val snapshot = WorkoutSnapshot(sessionId = id, routineId = "routine", exerciseIndex = 0, setIndex = 0,
            plannedSets = listOf(PlannedSetSnapshot(0, "dumbbell_curl", 0, 8, 10.0, true, exerciseName = "덤벨 컬", performedReps = 8,
                repSource = SetRepSource.MANUAL)),
            performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0,
            paused = false, startedAtMs = 1000, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
            lastCompletedSetKey = null, captureStates = emptyMap())
        finished.finish(snapshot, "팔 루틴", 30)
        WorkoutTimeStore(app).record(snapshot, 2_000)
        WorkoutVitalsStore(app).receive("1|$id|1000|120|0|3|WORKING", 10_000)
        WorkoutEnergyStore(app).estimate(finished.evidenceForSessions(setOf(id)).single(), null)
    }
    private val dataStores = listOf("workout-vitals", "workout-energy", "workout-phase-times")

    @Test fun deletingAWorkoutRemovesItsHealthDataAndKeepsItsMotion() {
        // Ids where one is the beginning of the other: matching is exact, never by prefix.
        workout("day-1"); capture("cap-1", "day-1"); capture("cap-1b", "day-1")
        workout("day-10"); capture("cap-10", "day-10")
        capture("cap-paired", "calibration-paired-1")
        inbox.markAnalysisAttempted("cap-1b", true)
        sync.edit().putBoolean("capture:cap-1b:acked", true)
            .putString("lastCompletion", "1|day-1|x|0|8|120").putString("state", "1|day-10|x|0|8|121").commit()
        assertEquals(1, inbox.compressSuccessfulCaptures())
        val before = motion("cap-1")
        val other = sync.all.filterKeys { "cap-10" in it || "day-10" in it || "cap-paired" in it }

        assertTrue(finished.delete("day-1", withData = true))
        assertEquals(1, DeletedWorkoutData(app).removePending())

        dataStores.forEach { assertEquals(it, setOf("day-10"), prefs(it).all.keys) }
        assertEquals("One file each, no spare copy", 4, captureFiles().size)
        for (id in listOf("cap-1", "cap-1b")) {
            assertEquals(before.map { it.copy(heartRateBpm = null, heartRateTimestampNs = null) }, motion(id))
            assertEquals(withoutHeart, sync.getString("analysis:$id", null))
        }
        assertFalse(sync.contains("lastCompletion"))
        assertTrue(sync.contains("state"))
        assertEquals(other, sync.all.filterKeys { "cap-10" in it || "day-10" in it || "cap-paired" in it })
        assertTrue(hasHeartRate("cap-10")); assertTrue(hasHeartRate("cap-paired"))
        assertEquals(1, finished.allEvidence().size)
        assertEquals(0, DeletedWorkoutData(app).removePending())
        assertEquals("Export carries every capture as before", 4, inbox.exportAll(ByteArrayOutputStream()))
        // Later storage upkeep still works on the rewritten files.
        inbox.compressSuccessfulCaptures()
        assertFalse(hasHeartRate("cap-1b"))
    }

    @Test fun dataWithoutARecordIsNotSwept() {
        // Left behind by deletions before this existed, or never finished: only a new deletion removes data.
        WorkoutVitalsStore(app).receive("1|older|1000|120|0|3|WORKING", 10_000)
        capture("cap-older", "older"); workout("kept")
        assertTrue(finished.delete("kept"))
        assertEquals(0, DeletedWorkoutData(app).removePending())
        assertEquals(setOf("older", "kept"), prefs("workout-vitals").all.keys)
        assertEquals(setOf("cap-older.kcs"), captureFiles())
    }

    @Test fun whatTheWatchSendsAfterTheDeletionIsKeptWithoutHeartRate() {
        workout("gone"); assertTrue(finished.delete("gone", withData = true)); DeletedWorkoutData(app).removePending()
        WorkoutVitalsStore(app).receive("1|gone|2000|121|0|3|RESTING", 20_000)
        assertFalse(prefs("workout-vitals").contains("gone"))
        val (late, bytes) = manifest("cap-late", "gone")
        repeat(2) { // a lost acknowledgement makes the watch send the original again
            val stored = DeletedWorkoutData(app).receive(inbox, late, bytes).getOrThrow()
            assertTrue(stored.validated.document.records.none { it.heartRateBpm != null })
            assertFalse(hasHeartRate("cap-late"))
            assertEquals(1, captureFiles().size)
            assertTrue(finished.pendingDeletions().isEmpty())
        }
        // An analysis that was already running when the workout was deleted.
        SetAnalysisStore(app).persistAnalysis(late, analysis)
        assertEquals(withoutHeart, sync.getString("analysis:cap-late", null))
        val (live, liveBytes) = manifest("cap-live", "live")
        DeletedWorkoutData(app).receive(inbox, live, liveBytes).getOrThrow()
        assertTrue(hasHeartRate("cap-live"))
    }

    @Test fun aHandLabelledCaptureStaysExactlyAsReviewed() {
        workout("labelled"); capture("cap-reviewed", "labelled"); capture("cap-plain", "labelled")
        val original = File(app.filesDir, "captures/cap-reviewed.kcs").readBytes()
        File(app.noBackupFilesDir.apply { mkdirs() }, "start-direction-reviews.json").writeText(JSONObject().put("version", 1)
            .put("reviews", JSONObject().put("cap-reviewed", JSONObject().put("revision", 1))).put("candidates", JSONObject()).toString())
        finished.delete("labelled", withData = true); DeletedWorkoutData(app).removePending()
        assertArrayEquals(original, File(app.filesDir, "captures/cap-reviewed.kcs").readBytes())
        assertFalse(hasHeartRate("cap-plain"))
        assertEquals(withoutHeart, sync.getString("analysis:cap-reviewed", null))
        assertFalse(prefs("workout-vitals").contains("labelled"))
    }

    @Test fun aPassCutShortAnywhereIsFinishedByTheNext() {
        workout("cut"); capture("cap-a", "cut"); capture("cap-b", "cut")
        val originalA = File(app.filesDir, "captures/cap-a.kcs").readBytes()
        finished.delete("cut", withData = true)
        // Stopped after the files were rewritten but before the analysis, with the first original not yet removed.
        inbox.removeHeartRate(setOf("cut"), emptySet())
        File(app.filesDir, "captures/cap-a.kcs").writeBytes(originalA)
        assertEquals(analysis, sync.getString("analysis:cap-a", null))
        assertEquals(setOf("cut"), finished.pendingDeletions())

        assertEquals(1, DeletedWorkoutData(app).removePending())
        assertEquals(setOf("cap-a.kcs.gz", "cap-b.kcs.gz"), captureFiles())
        listOf("cap-a", "cap-b").forEach { assertFalse(hasHeartRate(it)); assertEquals(withoutHeart, sync.getString("analysis:$it", null)) }
    }

    @Test fun aSpareLeftBeforeTheSwitchAndAnUnreadableFileDoNotStopThePass() {
        workout("half"); capture("cap-half", "half"); capture("cap-broken", "half")
        finished.delete("half", withData = true)
        File(app.filesDir, "captures/cap-half.kcs.gz").writeText("half written")
        File(app.filesDir, "captures/cap-broken.kcs").writeText("damaged")
        assertEquals(1, DeletedWorkoutData(app).removePending())
        assertFalse(hasHeartRate("cap-half"))
        assertEquals(setOf("cap-half.kcs.gz", "cap-broken.kcs"), captureFiles())
        assertEquals("damaged", File(app.filesDir, "captures/cap-broken.kcs").readText())
    }

    @Test fun anUnknownReviewStateIsRetriedAndARefinishedWorkoutKeepsItsData() {
        workout("again"); capture("cap-again", "again")
        val reviews = File(app.noBackupFilesDir.apply { mkdirs() }, "start-direction-reviews.json").apply { writeText("not json") }
        finished.delete("again", withData = true)
        assertTrue(runCatching { DeletedWorkoutData(app).removePending() }.isFailure)
        assertTrue("Unknown evidence: no capture is rewritten", hasHeartRate("cap-again"))
        assertEquals(setOf("again"), finished.pendingDeletions())
        reviews.delete()
        assertEquals(1, DeletedWorkoutData(app).removePending())
        assertFalse(hasHeartRate("cap-again"))
        workout("again")
        assertFalse(finished.wasDeleted("again"))
        assertTrue(prefs("workout-vitals").contains("again"))
    }
}
