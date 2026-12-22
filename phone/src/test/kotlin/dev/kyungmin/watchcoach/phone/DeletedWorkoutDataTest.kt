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

/** Deleting a workout takes its heart rate, calories and sensor data with it, and nothing of any other workout. */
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
        val records = (0 until 100).map { SensorCaptureRecord(SensorSample(1_000L + it * 20_000_000L, 0f, 0f, 9.8f, 0f, 0f, 0f)) }
        val bytes = ByteArrayOutputStream().also { SensorCaptureFormat.write(it, records, 50.0) }.toByteArray()
        return WireMessages.captureManifest(session, "dumbbell_curl", "set", id, SensorCaptureFormat.FORMAT_VERSION, "NONE",
            records.size, 50.0, 50.0, records.first().sample.timestampNs, records.last().sample.timestampNs,
            SensorCaptureFormat.sha256(bytes), bytes.size.toLong()) to bytes
    }
    private fun capture(id: String, session: String) {
        val (manifest, bytes) = manifest(id, session)
        inbox.receive(manifest, bytes).getOrThrow()
        SetAnalysisStore(app).persistAnalysis(manifest, List(24) { "" }.joinToString("|"))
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

    @Test fun deletingOneWorkoutRemovesItsDataAndLeavesTheOthersUntouched() {
        // Ids where one is the beginning of the other: matching is exact, never by prefix.
        workout("day-1"); capture("cap-1", "day-1"); capture("cap-1b", "day-1")
        workout("day-10"); capture("cap-10", "day-10")
        capture("cap-paired", "calibration-paired-1")
        inbox.markAnalysisAttempted("cap-1b", true)
        sync.edit().putBoolean("capture:cap-1b:acked", true).commit()
        assertEquals(1, inbox.compressSuccessfulCaptures())
        val other = sync.all.filterKeys { "cap-10" in it || "day-10" in it || "cap-paired" in it }
        assertTrue(other.isNotEmpty())

        assertTrue(finished.delete("day-1", withData = true))
        assertEquals(1, DeletedWorkoutData(app).removePending())

        dataStores.forEach { assertEquals(it, setOf("day-10"), prefs(it).all.keys) }
        assertEquals(setOf("cap-10.kcs", "cap-paired.kcs"), captureFiles())
        assertEquals(other, sync.all.filterKeys { "cap-10" in it || "day-10" in it || "cap-paired" in it })
        val leftovers = sync.all.keys.filter { key -> key.split(':').any { it == "cap-1" || it == "cap-1b" || it == "day-1" } }
        assertEquals(emptyList<String>(), leftovers)
        assertEquals(1, finished.allEvidence().size)
        assertEquals(0, DeletedWorkoutData(app).removePending())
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

    @Test fun whatTheWatchSendsAfterTheDeletionIsNotKept() {
        workout("gone"); assertTrue(finished.delete("gone", withData = true)); DeletedWorkoutData(app).removePending()
        WorkoutVitalsStore(app).receive("1|gone|2000|121|0|3|RESTING", 20_000)
        assertFalse(prefs("workout-vitals").contains("gone"))
        val (late, bytes) = manifest("cap-late", "gone")
        inbox.receive(late, bytes).getOrThrow()
        assertTrue(DeletedWorkoutData(app).discardLateCapture("gone"))
        assertTrue(captureFiles().isEmpty())
        capture("cap-live", "live")
        assertFalse(DeletedWorkoutData(app).discardLateCapture("live"))
        assertEquals(setOf("cap-live.kcs"), captureFiles())
    }

    @Test fun aHandLabelledCaptureStaysAsTheEvidenceOfItsReview() {
        workout("labelled"); capture("cap-reviewed", "labelled"); capture("cap-plain", "labelled")
        File(app.noBackupFilesDir.apply { mkdirs() }, "start-direction-reviews.json").writeText(JSONObject().put("version", 1)
            .put("reviews", JSONObject().put("cap-reviewed", JSONObject().put("revision", 1))).put("candidates", JSONObject()).toString())
        finished.delete("labelled", withData = true); DeletedWorkoutData(app).removePending()
        assertEquals(setOf("cap-reviewed.kcs"), captureFiles())
        assertTrue(inbox.readCapture("cap-reviewed").isSuccess)
        assertFalse(prefs("workout-vitals").contains("labelled"))
    }

    @Test fun anUnfinishedPassIsRetriedAndARefinishedWorkoutKeepsItsData() {
        workout("again"); capture("cap-again", "again")
        val reviews = File(app.noBackupFilesDir.apply { mkdirs() }, "start-direction-reviews.json").apply { writeText("not json") }
        finished.delete("again", withData = true)
        assertTrue(runCatching { DeletedWorkoutData(app).removePending() }.isFailure)
        assertEquals("Unknown evidence: no capture is removed", setOf("cap-again.kcs"), captureFiles())
        assertEquals(setOf("again"), finished.pendingDeletions())
        reviews.delete()
        assertEquals(1, DeletedWorkoutData(app).removePending())
        assertTrue(captureFiles().isEmpty())
        workout("again")
        assertFalse(finished.wasDeleted("again"))
        assertTrue(prefs("workout-vitals").contains("again"))
    }
}
