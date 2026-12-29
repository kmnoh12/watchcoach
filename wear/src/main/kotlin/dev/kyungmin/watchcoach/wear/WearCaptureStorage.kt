package dev.kyungmin.watchcoach.wear

import android.util.Log
import dev.kyungmin.watchcoach.core.CapturePurpose
import dev.kyungmin.watchcoach.core.CaptureValidator
import dev.kyungmin.watchcoach.core.CountingExclusion
import dev.kyungmin.watchcoach.core.ExerciseTrackingProfile
import dev.kyungmin.watchcoach.core.ForearmAxis
import dev.kyungmin.watchcoach.core.HangReference
import dev.kyungmin.watchcoach.core.PatternRuntimeCodec
import dev.kyungmin.watchcoach.core.SensorCaptureDocument
import dev.kyungmin.watchcoach.core.SensorCaptureFormat
import dev.kyungmin.watchcoach.core.SensorCaptureRecord
import dev.kyungmin.watchcoach.core.StartWristOrientationPolicy
import dev.kyungmin.watchcoach.core.TrackingProfileSnapshot
import dev.kyungmin.watchcoach.core.WireCodec
import dev.kyungmin.watchcoach.core.WireMessages
import dev.kyungmin.watchcoach.core.WirePayloadKeys
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.util.Base64
import java.util.UUID

internal data class PendingChunkWrite(
    val file: File,
    val records: List<SensorCaptureRecord>,
    val journalStateJson: String,
)

internal data class PersistenceRequest(
    val chunk: PendingChunkWrite?,
    val stateJson: String,
    val commandRevision: Long,
    val appliedCommand: String,
)

internal data class SavedCapture(
    val captureId: String,
    val fileName: String,
    val bytes: ByteArray,
    val manifest: String,
    /** Gzipped [HeartRateLog]; kept out of the manifest, which an older phone would back up. */
    val heartLog: ByteArray? = null,
)

internal data class CaptureManifestInput(
    val captureId: String,
    val sessionId: String,
    val exerciseId: String,
    val exerciseName: String,
    val setId: String,
    val setIndex: Int,
    val attemptId: String,
    val reps: Int,
    val clockEpoch: WearClockEpoch,
    val wallClockOffsetMs: Long?,
    val wallClockRttMs: Long?,
    val patternShadowCommandId: String,
    val frozenShadow: FrozenPatternProfile?,
    val shadowUseConfirmed: Boolean,
    val shadowCount: Int,
    val shadowInterrupted: Boolean,
    val shadowTraceSnapshot: String?,
    val patternBinding: String,
    val patternWearing: String,
    val forearmHandwardX: Int,
    val patternSelectionMode: String,
    val startDirectionStatus: String,
    val startDirectionSnapshot: String,
    val countingStartNs: Long?,
    val hangReference: HangReference?,
    val countingExclusions: List<CountingExclusion>,
    val countingExcludedAfterNs: Long?,
    val tempoSettings: String,
    val tempoMuted: Boolean,
    val tempoHint: String,
    val startWristContext: String,
    val startWristDeviceId: String,
    val frozenActive: FrozenPatternProfile?,
    val activeSampleCalls: Int,
    val activeUseConfirmed: Boolean,
    val activeInterrupted: Boolean,
    val trackingProfile: ExerciseTrackingProfile,
)

/**
 * Stateless file-system and wire-format helpers for watch sensor capture chunks,
 * finalized .kcs/.manifest artifacts, crash-recovery validation, and storage diagnostics.
 */
internal object WearCaptureStorage {
    private const val TAG = "WatchCoachCapture"
    private val CAPTURE_ID_PATTERN = Regex("[A-Za-z0-9._-]{1,160}")

    fun isValidCaptureId(captureId: String): Boolean = captureId.matches(CAPTURE_ID_PATTERN)

    fun chunkFile(
        filesDir: File,
        sessionId: String,
        setId: String,
        attemptId: String,
        captureSegmentId: String,
        chunkIndex: Int,
    ): File {
        val safeSession = sessionId.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
        val identityKey = "$setId:$attemptId" + captureSegmentId.takeIf { it.isNotBlank() }?.let { ":$it" }.orEmpty()
        val identity = UUID.nameUUIDFromBytes(identityKey.toByteArray(Charsets.UTF_8))
        return File(filesDir, ".capture-$safeSession-$identity-$chunkIndex.kcs.part")
    }

    fun heartLogFile(filesDir: File, captureId: String): File = File(filesDir, "$captureId.heart")

    fun nextChunkIndex(chunkFiles: List<File>): Int =
        (chunkFiles.mapNotNull { it.name.removeSuffix(".kcs.part").substringAfterLast('-').toIntOrNull() }.maxOrNull() ?: -1) + 1

    fun encodeRecords(records: List<SensorCaptureRecord>): ByteArray =
        ByteArrayOutputStream().also { output ->
            SensorCaptureFormat.write(output, records, 50.0)
        }.toByteArray()

    fun atomicWrite(destination: File, bytes: ByteArray) {
        val temp = File(destination.parentFile, "${destination.name}.incoming")
        FileOutputStream(temp).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
        check(temp.renameTo(destination)) { "failed to commit ${destination.name}" }
    }

    fun commitChunkFiles(chunkJournal: File, chunkFile: File, journalStateJson: String, bytes: ByteArray) {
        // The journal pins the original session/set/attempt before the new chunk is committed.
        atomicWrite(chunkJournal, journalStateJson.toByteArray(Charsets.UTF_8))
        atomicWrite(chunkFile, bytes)
    }

    fun writeChunkToDisk(chunkJournal: File, chunk: PendingChunkWrite): Boolean = runCatching {
        val bytes = encodeRecords(chunk.records)
        commitChunkFiles(chunkJournal, chunk.file, chunk.journalStateJson, bytes)
        true
    }.getOrElse {
        Log.e(TAG, "capture chunk flush failed", it)
        false
    }

    /** Every referenced chunk must exist and validate before the set can be treated as complete. */
    fun readCaptureChunks(
        filesDir: File,
        chunkFiles: List<File>,
        maxSamples: Int,
        expectedCount: Int? = null,
    ): List<SensorCaptureDocument> {
        val documents = chunkFiles.map { file ->
            require(file.canonicalFile.parentFile == filesDir.canonicalFile && file.name.startsWith(".capture-")) { "Invalid capture chunk path" }
            require(file.isFile) { "Missing capture chunk: ${file.name}" }
            require(file.length() in 20L..(20L + maxSamples.toLong() * SensorCaptureFormat.recordBytes())) { "Invalid capture chunk size: ${file.name}" }
            DataInputStream(file.inputStream()).use { header ->
                header.skipBytes(4)
                val version = header.readInt()
                val count = header.readInt()
                require(count in 0..maxSamples && file.length() == 20L + count.toLong() * SensorCaptureFormat.recordBytes(version)) { "Invalid capture chunk header: ${file.name}" }
            }
            SensorCaptureFormat.read(file.inputStream())
        }
        val count = documents.sumOf { it.sampleCount }
        require(count <= maxSamples && (expectedCount == null || count == expectedCount)) { "Saved capture sample count mismatch" }
        documents.zipWithNext().forEach { (a, b) ->
            require(a.endMonotonicNs == null || b.startMonotonicNs == null || a.endMonotonicNs!! < b.startMonotonicNs!!) { "Capture chunks overlap" }
        }
        return documents
    }

    fun recoverFinalizedCapture(
        filesDir: File,
        pendingIds: Set<String>,
        sessionId: String,
        exerciseId: String,
        setId: String,
        attemptId: String,
        setIndex: Int,
        expectedCount: Int?,
        lastCaptureTimestampNs: Long,
    ): Boolean = pendingIds.any { id ->
        runCatching {
            require(isValidCaptureId(id))
            val raw = File(filesDir, "$id.kcs")
            require(raw.isFile && raw.length() <= CaptureValidator.MAX_CAPTURE_BYTES)
            val manifest = WireCodec.decode(File(filesDir, "$id.manifest").readText())
            require(manifest.payload[WirePayloadKeys.CAPTURE_ID] == id && manifest.sessionId == sessionId)
            require(manifest.payload[WirePayloadKeys.EXERCISE_ID] == exerciseId)
            if (setId.isNotBlank()) require(manifest.setId == setId && manifest.payload[WirePayloadKeys.ATTEMPT_ID] == attemptId)
            else require(manifest.payload[WirePayloadKeys.ATTEMPT_ID].isNullOrBlank() && manifest.payload[WirePayloadKeys.SET_INDEX]?.toIntOrNull() == setIndex)
            val validated = CaptureValidator.validate(manifest, raw.readBytes())
            require(expectedCount == null || validated.document.sampleCount == expectedCount)
            require(lastCaptureTimestampNs == 0L || validated.document.endMonotonicNs == lastCaptureTimestampNs)
            true
        }.getOrDefault(false)
    }

    fun writeIncompleteQuarantine(
        filesDir: File,
        sessionId: String,
        exerciseId: String,
        setId: String,
        attemptId: String,
        setIndex: Int,
        expectedSamples: Int,
        reason: String?,
        chunkFiles: List<File>,
        runtimeStateJson: String?,
    ) {
        val record = JSONObject().put("state", "INCOMPLETE").put("session", sessionId).put("exerciseId", exerciseId)
            .put("setId", setId).put("attemptId", attemptId).put("setIndex", setIndex).put("expectedSamples", expectedSamples)
            .put("reason", reason).put("chunks", JSONArray(chunkFiles.map { it.name }))
            .put("runtime", runtimeStateJson).put("savedAtMs", System.currentTimeMillis())
        atomicWrite(File(filesDir, "capture-incomplete-${UUID.randomUUID()}.json"), record.toString().toByteArray(Charsets.UTF_8))
    }

    fun finalizeCapture(
        filesDir: File,
        allRecords: List<SensorCaptureRecord>,
        input: CaptureManifestInput,
        heartLog: ByteArray? = null,
    ): Pair<SavedCapture, Int> {
        require(isValidCaptureId(input.captureId))
        val fileName = "${input.captureId}.kcs"
        val bytes = ByteArrayOutputStream().use { output ->
            SensorCaptureFormat.write(output, allRecords, 50.0)
            output.toByteArray()
        }
        atomicWrite(File(filesDir, fileName), bytes)
        val document = SensorCaptureFormat.read(ByteArrayInputStream(bytes))
        val startNs = document.startMonotonicNs ?: 0L
        val endNs = document.endMonotonicNs ?: startNs
        val durationSeconds = ((endNs - startNs).coerceAtLeast(0L)) / 1_000_000_000.0
        val observedRate = if (document.sampleCount > 1 && durationSeconds > 0.0) {
            (document.sampleCount - 1) / durationSeconds
        } else {
            0.0
        }
        val manifest = WireMessages.captureManifest(
            sessionId = input.sessionId,
            exerciseSessionId = input.exerciseId,
            setId = input.setId.ifBlank { "${input.sessionId}-set-${input.setIndex}" },
            captureId = input.captureId,
            formatVersion = SensorCaptureFormat.FORMAT_VERSION,
            compression = "NONE",
            sampleCount = document.sampleCount,
            sampleRateRequestedHz = document.sampleRateRequestedHz,
            sampleRateObservedHz = observedRate,
            startMonotonicNs = startNs,
            endMonotonicNs = endNs,
            sha256 = SensorCaptureFormat.sha256(bytes),
            assetSizeBytes = bytes.size.toLong(),
            watchDetectedReps = input.reps,
            exerciseId = input.exerciseId,
            exerciseName = input.exerciseName,
            setIndex = input.setIndex,
            attemptId = input.attemptId,
        ).let { envelope ->
            val epoch = input.clockEpoch
            envelope.copy(payload = envelope.payload + mapOf(
                "capturePurpose" to CapturePurpose.forSession(input.sessionId).name,
                "watchClockId" to epoch.id,
                "watchDeviceId" to epoch.deviceId,
                "watchEpochVerified" to epoch.verified.toString(),
                // Watch wall clock minus the phone's, and the round trip it came from; blank when unmeasured.
                "wallClockOffsetMs" to input.wallClockOffsetMs?.toString().orEmpty(),
                "wallClockRttMs" to input.wallClockRttMs?.toString().orEmpty(),
                "patternShadowCommandId" to input.patternShadowCommandId,
                "patternShadowSnapshot" to input.frozenShadow?.runtime?.let { Base64.getEncoder().encodeToString(PatternRuntimeCodec.encode(it)) }.orEmpty(),
                "patternShadowUsed" to input.shadowUseConfirmed.toString(),
                "patternShadowCount" to input.shadowCount.toString(),
                "patternShadowInterrupted" to input.shadowInterrupted.toString(),
                "patternShadowTrace" to input.shadowTraceSnapshot.orEmpty(),
                "patternBinding" to input.patternBinding,
                "patternWearing" to input.patternWearing,
                ForearmAxis.PAYLOAD_KEY to input.forearmHandwardX.toString(),
                "patternSelectionMode" to input.patternSelectionMode,
                "startDirectionStatus" to input.startDirectionStatus,
                "startDirectionSnapshot" to input.startDirectionSnapshot,
                "countingStartNs" to input.countingStartNs?.toString().orEmpty(),
                HangReference.KEY to input.hangReference?.encode().orEmpty(),
                CountingExclusion.PAYLOAD_KEY to CountingExclusion.encode(
                    input.countingExclusions + listOfNotNull(input.countingExcludedAfterNs?.takeIf { it <= endNs }
                        ?.let { CountingExclusion(it, endNs) })),
                "tempoSettings" to input.tempoSettings,
                "tempoMuted" to input.tempoMuted.toString(),
                "lastTempoHint" to input.tempoHint,
                "startDirectionCandidate" to StartWristOrientationPolicy.candidate(input.exerciseId).name,
                "startWristContext" to input.startWristContext,
                "startWristDeviceId" to input.startWristDeviceId,
                "patternActiveCommandId" to input.frozenActive?.commandId.orEmpty(),
                "patternBaselineCount" to input.reps.toString(),
                "patternBaselineSampleCalls" to input.activeSampleCalls.toString(),
                "patternActiveCandidateHash" to input.frozenActive?.runtime?.candidateHash.orEmpty(),
                "patternActiveSnapshot" to input.frozenActive?.runtime?.let { Base64.getEncoder().encodeToString(PatternRuntimeCodec.encode(it)) }.orEmpty(),
                "patternActiveUsed" to input.activeUseConfirmed.toString(),
                "patternActiveInterrupted" to input.activeInterrupted.toString(),
                WirePayloadKeys.TRACKING_PROFILE_ID to input.trackingProfile.id,
                WirePayloadKeys.TRACKING_PROFILE_SNAPSHOT to TrackingProfileSnapshot.encode(input.trackingProfile),
            ))
        }.let(WireCodec::encode)
        // Evidence only: failing to keep it must not cost the set.
        if (heartLog != null) runCatching { atomicWrite(heartLogFile(filesDir, input.captureId), heartLog) }
            .onFailure { Log.w(TAG, "heart log not saved id=${input.captureId}", it) }
        atomicWrite(File(filesDir, "${input.captureId}.manifest"), manifest.toByteArray(Charsets.UTF_8))
        return SavedCapture(input.captureId, fileName, bytes, manifest, heartLog) to document.sampleCount
    }

    fun writeStorageReport(
        filesDir: File,
        pending: Set<String>,
        cleanup: Set<String>,
        chunkFiles: List<File>,
        captureRecoveryError: String?,
    ) {
        val files = filesDir.listFiles().orEmpty().filter { it.isFile && (it.name.endsWith(".kcs") || it.name.endsWith(".manifest") || it.name.endsWith(".heart") || it.name.endsWith(".kcs.part")) }
        val referenced = chunkFiles.map { it.name }.toSet() + (pending + cleanup).flatMap { listOf("$it.kcs", "$it.manifest", "$it.heart") }
        val incomplete = filesDir.listFiles().orEmpty().filter { it.name.startsWith("capture-incomplete-") && it.name.endsWith(".json") }
        val report = JSONObject().put("generatedAtMs", System.currentTimeMillis()).put("queuedCaptures", pending.size)
            .put("incompleteCaptures", incomplete.size).put("captureRecoveryRequired", captureRecoveryError != null)
            .put("missingRuntimeChunks", chunkFiles.count { !it.isFile })
            .put("missingQueuedFiles", pending.count { !File(filesDir, "$it.kcs").isFile || !File(filesDir, "$it.manifest").isFile })
            .put("pendingDataCleanup", cleanup.size).put("storedBytes", files.sumOf { it.length() })
            .put("retainedUnknownBytes", files.filter { it.name !in referenced }.sumOf { it.length() })
        atomicWrite(File(filesDir, "capture-storage.json"), report.toString().toByteArray(Charsets.UTF_8))
    }

    fun loadPendingCapture(filesDir: File, captureId: String): SavedCapture {
        val captureFile = File(filesDir, "$captureId.kcs")
        val manifestFile = File(filesDir, "$captureId.manifest")
        if (!captureFile.isFile || !manifestFile.isFile)
            throw FileNotFoundException("Pending capture has missing files; delivery is not acknowledged")
        return SavedCapture(captureId, captureFile.name, captureFile.readBytes(), manifestFile.readText(),
            runCatching { heartLogFile(filesDir, captureId).takeIf(File::isFile)?.readBytes() }.getOrNull())
    }
}
