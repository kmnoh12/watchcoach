package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import dev.kyungmin.watchcoach.core.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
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
    private val dataStores = listOf("workout-energy", "workout-phase-times")
    private fun heartFiles() = File(app.filesDir, "workout-heart-rate").list().orEmpty().toSet()

    @Test fun deletingAWorkoutRemovesItsHealthDataAndKeepsItsMotion() {
        // Ids where one is the beginning of the other: matching is exact, never by prefix.
        workout("day-1"); capture("cap-1", "day-1"); capture("cap-1b", "day-1")
        workout("day-10"); capture("cap-10", "day-10")
        capture("cap-paired", "calibration-paired-1")
        val live = app.getSharedPreferences("wear-live", Context.MODE_PRIVATE)
        WearLiveCache(app).keepLast("state", "stateAt", "1|day-1|x|0|8|120")
        WearLiveCache(app).keepLast("lastCompletion", "completionAt", "1|day-10|x|0|8|121")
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
        assertEquals(setOf("day-10.bin"), heartFiles())
        assertFalse(live.contains("state")); assertFalse(live.contains("stateAt"))
        assertTrue(live.contains("lastCompletion")); assertTrue(live.contains("completionAt"))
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
        assertEquals(setOf("older.bin", "kept.bin"), heartFiles())
        assertEquals(setOf("cap-older.kcs"), captureFiles())
    }

    @Test fun whatTheWatchSendsAfterTheDeletionIsKeptWithoutHeartRate() {
        workout("gone"); assertTrue(finished.delete("gone", withData = true)); DeletedWorkoutData(app).removePending()
        WorkoutVitalsStore(app).receive("1|gone|2000|121|0|3|RESTING", 20_000)
        assertFalse("gone.bin" in heartFiles())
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
        assertFalse("labelled.bin" in heartFiles())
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

    @Test fun aLateLiveMessageForADeletedWorkoutIsNotKept() {
        workout("gone"); assertTrue(finished.delete("gone", withData = true)); DeletedWorkoutData(app).removePending()
        val controller = Robolectric.buildService(PhoneWearListenerService::class.java).create()
        try {
            val receive = PhoneWearListenerService::class.java.getDeclaredMethod("handlePayload", String::class.java, String::class.java)
                .apply { isAccessible = true }
            val live = app.getSharedPreferences("wear-live", Context.MODE_PRIVATE)
            val caches = mapOf(WearSync.PATH_STATE to "state", WearSync.PATH_SAMPLE to "lastSample", WearSync.PATH_COMPLETE to "lastCompletion")
            caches.forEach { (path, key) ->
                receive.invoke(controller.get(), path, "1|gone|pull_up|0|8|132|COMPLETE|400|1000")
                assertFalse(key, live.contains(key))
                val other = "1|live|pull_up|0|8|132|COMPLETE|400|1000"
                receive.invoke(controller.get(), path, other)
                receive.invoke(controller.get(), path, "1|gone|pull_up|0|8|133|COMPLETE|400|1000")
                assertEquals(other, live.getString(key, null))
                assertFalse(key, sync.contains(key))
            }
        } finally { controller.destroy() }
    }

    @Test fun onlyTheSameOriginalIsAcceptedAgainAndItRepairsADamagedFile() {
        workout("gone"); capture("cap", "gone")
        finished.delete("gone", withData = true); DeletedWorkoutData(app).removePending()
        val (original, bytes) = manifest("cap", "gone")
        val stored = File(app.filesDir, "captures/cap.kcs.gz")
        val stripped = stored.readBytes()
        fun send(manifest: WireEnvelope, content: ByteArray) = DeletedWorkoutData(app).receive(inbox, manifest, content)

        assertTrue("Another workout", send(original.copy(sessionId = "other"), bytes).isFailure)
        assertTrue("Another set", send(original.copy(setId = "other"), bytes).isFailure)
        val changed = bytes.copyOf().also { it[it.size - 1] = (it.last() + 1).toByte() }
        assertTrue("Another content", send(original, changed).isFailure)
        assertTrue("Another content with its own checksum", send(original.copy(payload = original.payload +
            (WirePayloadKeys.SHA256 to SensorCaptureFormat.sha256(changed))), changed).isFailure)
        assertArrayEquals(stripped, stored.readBytes())
        val before = motion("cap")

        for (damage in listOf<() -> Unit>({ stored.writeBytes(stripped.copyOf(stripped.size / 2)) }, { assertTrue(stored.delete()) })) {
            damage()
            assertTrue(inbox.readCapture("cap").isFailure)
            assertTrue("A wrong copy is no repair", send(original, changed).isFailure)
            assertEquals(before, send(original, bytes).getOrThrow().validated.document.records)
            assertEquals(before, motion("cap")); assertFalse(hasHeartRate("cap"))
            assertEquals(setOf("cap.kcs.gz"), captureFiles())
        }
    }

    @Test fun theOldCopyGoesOnlyAfterTheNewOneIsReadable() {
        workout("cut"); listOf("cap-short", "cap-missing", "cap-both").forEach { capture(it, "cut") }
        val original = listOf("cap-short", "cap-missing", "cap-both").associateWith { File(app.filesDir, "captures/$it.kcs").readBytes() }
        val motion = motion("cap-short").map { it.copy(heartRateBpm = null, heartRateTimestampNs = null) }
        finished.delete("cut", withData = true)
        // Stopped right after the switch: the old copies are still there, and the new ones did not reach the storage whole.
        inbox.removeHeartRate(setOf("cut"), emptySet())
        original.forEach { (id, bytes) -> File(app.filesDir, "captures/$id.kcs").writeBytes(bytes) }
        fun new(id: String) = File(app.filesDir, "captures/$id.kcs.gz")
        new("cap-short").run { writeBytes(readBytes().copyOf(40)) }
        assertTrue(new("cap-missing").delete())
        new("cap-both").writeText("damaged"); File(app.filesDir, "captures/cap-both.kcs").writeText("damaged too")

        assertEquals(1, DeletedWorkoutData(app).removePending())
        listOf("cap-short", "cap-missing").forEach { assertEquals(motion, motion(it)) }
        assertEquals("Nothing is removed while neither copy can be read",
            setOf("cap-short.kcs.gz", "cap-missing.kcs.gz", "cap-both.kcs", "cap-both.kcs.gz"), captureFiles())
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
        assertFalse(finished.deletesRaw("again"))
        assertTrue("again.bin" in heartFiles())
    }

    @Test fun deletingWithRawOptInRemovesRawFilesMetadataAndAnalysis() {
        workout("day-1"); capture("cap-1", "day-1"); capture("cap-1b", "day-1")
        workout("day-2"); capture("cap-2", "day-2")
        capture("cap-paired", "calibration-paired-1")
        inbox.markAnalysisAttempted("cap-1b", true)
        sync.edit().putBoolean("capture:cap-1b:acked", true).commit()
        assertEquals(1, inbox.compressSuccessfulCaptures())

        assertTrue(finished.delete("day-1", withData = true, deleteRaw = true))
        assertTrue(finished.deletesRaw("day-1"))
        assertEquals(1, DeletedWorkoutData(app).removePending())

        assertEquals(setOf("cap-2.kcs", "cap-paired.kcs"), captureFiles())
        assertTrue(sync.all.keys.none { it.startsWith("capture:cap-1:") || it.startsWith("capture:cap-1b:") })
        assertNull(sync.getString("analysis:cap-1", null))
        assertNull(sync.getString("analysis:cap-1b", null))
        assertNull(sync.getString("analysis-fingerprint:cap-1", null))
        assertFalse(sync.contains("analysis-captures:day-1"))
        assertFalse(sync.contains("analysis-revision:day-1"))
        assertTrue(hasHeartRate("cap-2"))
        assertTrue(hasHeartRate("cap-paired"))
        assertEquals(2, inbox.exportAll(ByteArrayOutputStream()))
        assertEquals(0, DeletedWorkoutData(app).removePending())
    }

    @Test fun rawDeletionProtectsCalibrationLinkedAndReviewedCaptures() {
        workout("mixed")
        capture("cap-plain", "mixed")
        capture("cap-reviewed", "mixed")
        capture("cap-cal-linked", "mixed")
        val reviewedOriginal = File(app.filesDir, "captures/cap-reviewed.kcs").readBytes()
        val linkedOriginal = File(app.filesDir, "captures/cap-cal-linked.kcs").readBytes()
        val plainSize = File(app.filesDir, "captures/cap-plain.kcs").length()

        File(app.noBackupFilesDir.apply { mkdirs() }, "start-direction-reviews.json").writeText(
            JSONObject().put("version", 1)
                .put("reviews", JSONObject().put("cap-reviewed", JSONObject().put("revision", 1)))
                .put("candidates", JSONObject()).toString(),
        )
        val calDir = File(app.filesDir, "calibration-captures/calibration-paired-1").apply { mkdirs() }
        File(calDir, "sensor.json").writeText(JSONObject().put("captureId", "cap-cal-linked").toString())

        val summary = DeletedWorkoutData(app).inspectRawCaptures(setOf("mixed"))
        assertEquals(1, summary.removableCount)
        assertEquals(plainSize, summary.removableBytes)
        assertEquals(2, summary.protectedCount)
        assertEquals(reviewedOriginal.size.toLong() + linkedOriginal.size.toLong(), summary.protectedBytes)

        assertTrue(finished.delete("mixed", withData = true, deleteRaw = true))
        assertEquals(1, DeletedWorkoutData(app).removePending())

        assertEquals(setOf("cap-reviewed.kcs", "cap-cal-linked.kcs"), captureFiles())
        assertArrayEquals(reviewedOriginal, File(app.filesDir, "captures/cap-reviewed.kcs").readBytes())
        assertArrayEquals(linkedOriginal, File(app.filesDir, "captures/cap-cal-linked.kcs").readBytes())
        assertNull(sync.getString("analysis:cap-plain", null))
        assertEquals(withoutHeart, sync.getString("analysis:cap-reviewed", null))
        assertEquals(withoutHeart, sync.getString("analysis:cap-cal-linked", null))
        assertEquals(setOf("cap-reviewed", "cap-cal-linked"), sync.getStringSet("analysis-captures:mixed", emptySet()))
    }

    @Test fun unknownCalibrationLinkageFailsClosedAndProtectsCaptures() {
        workout("guard"); capture("cap-guard", "guard")
        val badCalDir = File(app.filesDir, "calibration-captures/calibration-paired-bad").apply { mkdirs() }
        val badSensor = File(badCalDir, "sensor.json").apply { writeText("not json") }

        val summary = DeletedWorkoutData(app).inspectRawCaptures(setOf("guard"))
        assertEquals(0, summary.removableCount)
        assertEquals(1, summary.protectedCount)

        assertTrue(finished.delete("guard", withData = true, deleteRaw = true))
        assertTrue(runCatching { DeletedWorkoutData(app).removePending() }.isFailure)
        assertEquals(setOf("cap-guard.kcs"), captureFiles())
        assertEquals(setOf("guard"), finished.pendingDeletions())

        badSensor.delete()
        assertEquals(1, DeletedWorkoutData(app).removePending())
        assertTrue(captureFiles().isEmpty())
    }

    @Test fun heartEventLogsLeaveWithTheWorkoutWhetherOrNotItsMotionStays() {
        val log = byteArrayOf(1, 2, 3)
        for ((session, raw) in listOf("motion" to false, "all" to true, "kept" to false)) {
            workout(session); capture("cap-$session", session)
            assertTrue(DeletedWorkoutData(app).receiveHeartLog(inbox, "cap-$session", log))
            assertTrue(DeletedWorkoutData(app).receiveHeartLog(inbox, "cap-$session", log, afterLastSet = true))
            if (session != "kept") assertTrue(finished.delete(session, withData = true, deleteRaw = raw))
        }
        assertEquals(2, DeletedWorkoutData(app).removePending())
        assertEquals(setOf("cap-kept.heart.gz", "cap-kept.heart-after.gz"), captureFiles().filter { "heart" in it }.toSet())
        assertTrue(captureFiles().any { it.startsWith("cap-motion.kcs") }); assertFalse(captureFiles().any { it.startsWith("cap-all") })
        // A late or repeated delivery does not bring it back.
        assertFalse(DeletedWorkoutData(app).receiveHeartLog(inbox, "cap-motion", log))
        assertFalse(DeletedWorkoutData(app).receiveHeartLog(inbox, "cap-all", log, afterLastSet = true))
        assertEquals(2, captureFiles().count { "heart" in it })
    }

    @Test fun lateCaptureForRawDeletedWorkoutIsDiscardedAndAcknowledged() {
        workout("gone")
        assertTrue(finished.delete("gone", withData = true, deleteRaw = true))
        assertEquals(1, DeletedWorkoutData(app).removePending())

        val (late, bytes) = manifest("cap-late", "gone")
        assertNull(DeletedWorkoutData(app).receiveIncoming(inbox, late, bytes).getOrThrow())
        assertTrue(captureFiles().isEmpty())
        assertFalse(sync.contains(CaptureInbox.manifestKey("cap-late")))

        // In-flight analysis finishing after raw purge writes no orphan entry.
        SetAnalysisStore(app).persistAnalysis(late, analysis)
        assertNull(sync.getString("analysis:cap-late", null))

        // Listener acknowledges the watch so the watch outbox does not loop forever.
        val controller = Robolectric.buildService(PhoneWearListenerService::class.java).create()
        try {
            var acknowledged = false
            val enqueue = PhoneWearListenerService::class.java.getDeclaredMethod(
                "enqueueCapture", WireEnvelope::class.java, ByteArray::class.java, Function0::class.java,
            ).apply { isAccessible = true }
            enqueue.invoke(controller.get(), late, bytes, { acknowledged = true })
            assertTrue(acknowledged)
            assertTrue(captureFiles().isEmpty())
        } finally {
            controller.destroy()
        }

        // Refinishing clears the raw-deletion mark.
        workout("gone")
        assertFalse(finished.deletesRaw("gone"))
    }

    @Test fun bulkDeletionBatchesStoreWritesAcrossManySessions() {
        val commitsByStore = linkedMapOf<String, Int>()
        val countingContext = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                val real = super.getSharedPreferences(name, mode)
                val storeName = name.orEmpty()
                return object : SharedPreferences by real {
                    override fun edit(): SharedPreferences.Editor {
                        val inner = real.edit()
                        return object : SharedPreferences.Editor by inner {
                            override fun putString(key: String?, value: String?) = apply { inner.putString(key, value) }
                            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { inner.putStringSet(key, values) }
                            override fun putInt(key: String?, value: Int) = apply { inner.putInt(key, value) }
                            override fun putLong(key: String?, value: Long) = apply { inner.putLong(key, value) }
                            override fun putFloat(key: String?, value: Float) = apply { inner.putFloat(key, value) }
                            override fun putBoolean(key: String?, value: Boolean) = apply { inner.putBoolean(key, value) }
                            override fun remove(key: String?) = apply { inner.remove(key) }
                            override fun clear() = apply { inner.clear() }
                            override fun commit(): Boolean {
                                commitsByStore[storeName] = (commitsByStore[storeName] ?: 0) + 1
                                return inner.commit()
                            }
                        }
                    }
                }
            }
        }

        // Bulk keep-motion delete: 5 sessions, 10 captures -> batched commits, never per-session or per-capture.
        val keepIds = (1..5).map { "keep-$it" }
        keepIds.forEach { s -> workout(s); capture("$s-a", s); capture("$s-b", s) }
        commitsByStore.clear()
        assertTrue(FinishedWorkoutStore(countingContext).deleteAll(keepIds.associateWith { true }))
        assertEquals(5, DeletedWorkoutData(countingContext).removePending())
        assertEquals(1, commitsByStore["workout-phase-times"] ?: 0)
        assertEquals(1, commitsByStore["workout-energy"] ?: 0)
        assertTrue("wear-sync commits should be batched, was ${commitsByStore["wear-sync"]}", (commitsByStore["wear-sync"] ?: 0) <= 2)
        keepIds.forEach { s -> assertFalse(hasHeartRate("$s-a")); assertFalse(hasHeartRate("$s-b")) }

        // Bulk raw-purge delete: 5 sessions, 10 captures -> batched commits too.
        val purgeIds = (1..5).map { "purge-$it" }
        purgeIds.forEach { s -> workout(s); capture("$s-a", s); capture("$s-b", s) }
        commitsByStore.clear()
        assertTrue(FinishedWorkoutStore(countingContext).deleteAll(purgeIds.associateWith { true }, purgeIds.toSet()))
        assertEquals(5, DeletedWorkoutData(countingContext).removePending())
        assertEquals(1, commitsByStore["workout-phase-times"] ?: 0)
        assertEquals(1, commitsByStore["workout-energy"] ?: 0)
        assertTrue("wear-sync commits should be batched, was ${commitsByStore["wear-sync"]}", (commitsByStore["wear-sync"] ?: 0) <= 2)
        purgeIds.forEach { s ->
            assertFalse(sync.contains(CaptureInbox.manifestKey("$s-a")))
            assertFalse(sync.contains("analysis:$s-a"))
        }
    }

    @Test fun storageBytesFormatAcrossUnitsAndLocales() {
        assertEquals("0 B", LocaleFormat.formatStorageBytes(0L, java.util.Locale.KOREA))
        assertEquals("512 B", LocaleFormat.formatStorageBytes(512L, java.util.Locale.KOREA))
        assertEquals("1.5 KB", LocaleFormat.formatStorageBytes(1536L, java.util.Locale.KOREA))
        assertEquals("1,5 KB", LocaleFormat.formatStorageBytes(1536L, java.util.Locale.GERMANY))
        assertEquals("24 KB", LocaleFormat.formatStorageBytes(24L * 1024L, java.util.Locale.US))
        assertEquals("1.5 MB", LocaleFormat.formatStorageBytes(1536L * 1024L, java.util.Locale.KOREA))
        assertEquals("1,5 MB", LocaleFormat.formatStorageBytes(1536L * 1024L, java.util.Locale.GERMANY))
    }
}
