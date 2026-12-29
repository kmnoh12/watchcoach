package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.content.SharedPreferences
import dev.kyungmin.watchcoach.core.CaptureState
import dev.kyungmin.watchcoach.core.CaptureValidator
import dev.kyungmin.watchcoach.core.SensorCaptureFormat
import dev.kyungmin.watchcoach.core.ValidatedCapture
import dev.kyungmin.watchcoach.core.WireCodec
import dev.kyungmin.watchcoach.core.WireEnvelope
import dev.kyungmin.watchcoach.core.WirePayloadKeys
import java.io.File
import java.io.FileOutputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import org.json.JSONObject

data class ReceivedCapture(
    val manifest: WireEnvelope,
    val validated: ValidatedCapture,
    val rawFile: File,
)

internal data class RawCaptureDeletionSummary(
    val removableCount: Int = 0,
    val removableBytes: Long = 0L,
    val protectedCount: Int = 0,
    val protectedBytes: Long = 0L,
) {
    val totalCount: Int get() = removableCount + protectedCount
    val totalBytes: Long get() = removableBytes + protectedBytes
}

internal data class CapturePurgeResult(
    val deletedIds: Set<String>,
    val keptProtectedIds: Set<String>,
)

/**
 * Durable phone-side inbox. Raw bytes are atomically committed before parsing
 * and analysis, so a parser/analyzer failure never destroys the original set.
 */
class CaptureInbox(
    private val context: Context,
    private val prefs: SharedPreferences,
) {
    fun receive(manifest: WireEnvelope, bytes: ByteArray): Result<ReceivedCapture> = synchronized(lock) {
        val captureId = manifest.payload[WirePayloadKeys.CAPTURE_ID].orEmpty()
        val existed = prefs.contains(pathKey(captureId))
        runCatching {
            require(captureId.matches(Regex("[A-Za-z0-9._-]{1,160}"))) { "invalid capture id" }
            require(bytes.size <= CaptureValidator.MAX_CAPTURE_BYTES) { "capture exceeds size limit" }
            if (existed) {
                val original = originalManifest(captureId)
                require(original.sessionId == manifest.sessionId && original.setId == manifest.setId &&
                    original.exerciseSessionId == manifest.exerciseSessionId && original.payload == manifest.payload) { "capture id already belongs to another immutable record" }
                require(dev.kyungmin.watchcoach.core.SensorCaptureFormat.sha256(bytes) == original.payload[WirePayloadKeys.SHA256]) { "repeated capture content changed" }
                // A repeated delivery of the original must not bring the removed heart rate back, not even as a repair.
                if (prefs.getBoolean(heartRateRemovedKey(captureId), false)) return@runCatching readCapture(captureId)
                    .getOrElse { rebuildWithoutHeartRate(captureId, CaptureValidator.validate(manifest, bytes)) }
                val existing = captureFile(captureId)
                if (existing.isFile) {
                    val validated = runCatching { CaptureValidator.validate(manifest, readCaptureBytes(existing)) }.getOrNull()
                    if (validated != null) return@runCatching ReceivedCapture(manifest, validated, existing)
                    CaptureValidator.validate(manifest, bytes) // Repair only with the immutable original bytes.
                }
            }
            val directory = File(context.filesDir, "captures").also { check(it.mkdirs() || it.isDirectory) }
            val rawFile = File(directory, "$captureId.kcs")
            atomicWrite(rawFile, bytes)
            check(prefs.edit().putString(pathKey(captureId), rawFile.absolutePath)
                .putString(manifestKey(captureId), WireCodec.encode(manifest))
                .putString(stateKey(captureId), CaptureState.RECEIVED.name)
                .remove(errorKey(captureId))
                .putLong(receivedAtKey(captureId), System.currentTimeMillis()).commit()) { "failed to persist raw capture inbox metadata" }
            ReceivedCapture(manifest, CaptureValidator.validate(manifest, bytes), rawFile)
        }.onFailure { error ->
            if (!existed && captureId.matches(Regex("[A-Za-z0-9._-]{1,160}"))) prefs.edit()
                .putString(stateKey(captureId), CaptureState.ANALYSIS_FAILED.name)
                .putString(errorKey(captureId), "validation:${error.message}").commit()
        }
    }

    fun markState(captureId: String, state: CaptureState, error: String? = null): Boolean = synchronized(lock) {
        val edit = prefs.edit().putString(stateKey(captureId), state.name)
        if (error == null) edit.remove(errorKey(captureId)) else edit.putString(errorKey(captureId), error)
        edit.commit()
    }

    fun markAnalysisAttempted(captureId: String, succeeded: Boolean): Boolean = synchronized(lock) {
        prefs.edit()
            .putBoolean(analysisAttemptedKey(captureId), true)
            .putBoolean(analysisSucceededKey(captureId), succeeded)
            .commit()
    }

    fun analysisAttempted(captureId: String): Boolean =
        prefs.getBoolean(analysisAttemptedKey(captureId), false)

    fun analysisSucceeded(captureId: String): Boolean =
        prefs.getBoolean(analysisSucceededKey(captureId), false)

    /**
     * Reconstructs raw captures that were durably committed but whose analysis
     * did not finish before the listener service stopped.
     */
    fun pendingAnalysis(limit: Int = 1, excluded: Set<String> = emptySet()): List<ReceivedCapture> = synchronized(lock) { prefs.all.keys
        .asSequence()
        .filter { it.startsWith("capture:") && it.endsWith(":path") }
        .map { it.removePrefix("capture:").removeSuffix(":path") }
        .filterNot { it in excluded || analysisSucceeded(it) || prefs.getString(errorKey(it), "").orEmpty().startsWith("validation:") }
        .mapNotNull { captureId ->
            runCatching {
                val encodedManifest = prefs.getString(manifestKey(captureId), null) ?: return@runCatching null
                val rawFile = captureFile(captureId)
                if (!rawFile.isFile) return@runCatching null
                val manifest = WireCodec.decode(encodedManifest)
                val validated = CaptureValidator.validate(manifest, readCaptureBytes(rawFile))
                ReceivedCapture(manifest, validated, rawFile)
            }.getOrNull()
        }
        .take(limit.coerceIn(1, 2)).toList()
    }

    fun state(captureId: String): CaptureState? =
        prefs.getString(stateKey(captureId), null)?.let { name ->
            CaptureState.entries.firstOrNull { it.name == name }
        }

    fun readCapture(captureId: String): Result<ReceivedCapture> = synchronized(lock) {
        runCatching {
            require(captureId.matches(Regex("[A-Za-z0-9._-]{1,160}")))
            val manifest = WireCodec.decode(prefs.getString(manifestKey(captureId), null) ?: error("Missing capture manifest"))
            val file = captureFile(captureId)
            ReceivedCapture(manifest, CaptureValidator.validate(manifest, readCaptureBytes(file)), file)
        }
    }

    private fun captureFile(id: String): File {
        val file = File(prefs.getString(pathKey(id), null) ?: error("missing capture path")).canonicalFile
        require(file.parentFile == File(context.filesDir, "captures").canonicalFile) { "capture path outside inbox" }
        require(file.name == "$id.kcs" || file.name == "$id.kcs.gz") { "invalid capture file name" }
        return file
    }

    private fun readCaptureBytes(file: File, compressed: Boolean = file.name.endsWith(".gz")): ByteArray {
        val stream = if (compressed) GZIPInputStream(file.inputStream()) else file.inputStream()
        return stream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(output.size() + count <= CaptureValidator.MAX_CAPTURE_BYTES) { "capture exceeds size limit" }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    }

    /** Keep every original sample; replace only a verified, completed and acknowledged copy. */
    fun compressSuccessfulCaptures(limit: Int = 1): Int = synchronized(lock) {
        var compressedCount = 0
        val candidates = prefs.all.keys.filter { it.startsWith("capture:") && it.endsWith(":path") }
            .map { it.removePrefix("capture:").removeSuffix(":path") }
            .filter { analysisSucceeded(it) && prefs.getBoolean("capture:$it:acked", false) && prefs.contains("analysis:$it") }
            .filter { !prefs.getBoolean("capture:$it:compressionSkipped", false) && System.currentTimeMillis() - prefs.getLong("capture:$it:compressionAttemptAt", 0L) >= 300_000L }
            .filter { prefs.getString(pathKey(it), "").orEmpty().endsWith(".kcs") }.take(limit.coerceIn(1, 2))
        candidates.forEach { id ->
            runCatching {
                val original = captureFile(id)
                val bytes = readCaptureBytes(original)
                val manifest = WireCodec.decode(prefs.getString(manifestKey(id), null) ?: error("missing manifest"))
                CaptureValidator.validate(manifest, bytes)
                val destination = File(original.parentFile, "${original.name}.gz")
                val temp = File(original.parentFile, "${original.name}.gz.incoming")
                FileOutputStream(temp).use { output -> GZIPOutputStream(output).use { gzip ->
                    gzip.write(bytes); gzip.finish(); gzip.flush(); output.fd.sync()
                } }
                if (temp.length() >= original.length()) { temp.delete(); prefs.edit().putBoolean("capture:$id:compressionSkipped", true).commit(); return@runCatching }
                check(bytes.contentEquals(readCaptureBytes(temp, true))) { "compressed capture content changed" }
                check(temp.renameTo(destination)) { "failed to commit compressed capture" }
                check(prefs.edit().putString(pathKey(id), destination.absolutePath).commit()) { "failed to save compressed capture path" }
                if (!original.delete()) android.util.Log.w("WatchCoachEvent", "verified compressed copy retained; duplicate raw file remains id=$id")
                compressedCount++
            }.onFailure { error -> prefs.edit().putLong("capture:$id:compressionAttemptAt", System.currentTimeMillis()).commit(); android.util.Log.w("WatchCoachEvent", "capture compression deferred id=$id", error) }
        }
        compressedCount
    }

    /**
     * One-touch export of every stored raw capture, grouped by date. Raw bytes are copied as stored (decompressed, never
     * re-encoded or validated away), so a capture whose analysis failed is still exported. Returns how many were written.
     */
    fun exportAll(output: java.io.OutputStream, sessionId: String? = null): Int = synchronized(lock) {
        val ids = captureIds(sessionId)
        val zone = java.time.ZoneId.systemDefault()
        // The user's saved result is the reference answer: repSource MANUAL means the engine count was corrected by hand.
        val sessions = runCatching { FinishedWorkoutStore(context).allEvidence().associateBy { it.snapshot.sessionId } }.getOrDefault(emptyMap())
        val index = org.json.JSONArray()
        var written = 0
        java.util.zip.ZipOutputStream(output).use { zip ->
            ids.forEach { id ->
                val item = JSONObject().put("captureId", id)
                runCatching {
                    val manifest = WireCodec.decode(prefs.getString(manifestKey(id), null) ?: error("missing manifest"))
                    val receivedAt = prefs.getLong(receivedAtKey(id), 0L).takeIf { it > 0L } ?: manifest.sentAtWallMs
                    val time = java.time.Instant.ofEpochMilli(receivedAt).atZone(zone)
                    val exercise = manifest.payload[WirePayloadKeys.EXERCISE_ID].orEmpty().ifBlank { "unknown" }
                        .replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val folder = "${time.toLocalDate()}/${"%02d%02d%02d".format(time.hour, time.minute, time.second)}_${exercise}_set${manifest.payload[WirePayloadKeys.SET_INDEX].orEmpty()}_${id.takeLast(8)}"
                    val bytes = readCaptureBytes(captureFile(id))
                    zip.putNextEntry(java.util.zip.ZipEntry("$folder/capture.kcs")); zip.write(bytes); zip.closeEntry()
                    heartLogFiles(id).filter(File::isFile).forEach { file ->
                        runCatching { GZIPInputStream(file.inputStream()).use { it.readBytes() } }.onSuccess { text ->
                            zip.putNextEntry(java.util.zip.ZipEntry("$folder/${if (file.name.endsWith(TAIL_SUFFIX)) "heart-after" else "heart"}.csv"))
                            zip.write(text); zip.closeEntry()
                        }
                    }
                    val attempt = manifest.payload[WirePayloadKeys.ATTEMPT_ID].orEmpty()
                    val saved = sessions[manifest.sessionId]?.snapshot?.plannedSets?.firstOrNull {
                        it.setId == manifest.setId && (attempt.isEmpty() || it.attemptId.isEmpty() || it.attemptId == attempt)
                    }
                    val finalSet = saved?.let { JSONObject().put("savedReps", it.performedReps ?: JSONObject.NULL)
                        .put("repSource", it.repSource?.name ?: JSONObject.NULL).put("targetReps", it.targetReps)
                        .put("weightKg", it.weightKg ?: JSONObject.NULL).put("exerciseName", it.exerciseName)
                        .put("setIndex", it.setIndex).put("grip", it.gripType).put("completed", it.completed) }
                    val info = JSONObject().put("savedResult", finalSet ?: JSONObject.NULL).put("captureId", id).put("receivedAtMs", receivedAt).put("sessionId", manifest.sessionId)
                        .put("exerciseSessionId", manifest.exerciseSessionId).put("setId", manifest.setId)
                        .put("state", state(id)?.name).put("payload", JSONObject(manifest.payload as Map<*, *>))
                    zip.putNextEntry(java.util.zip.ZipEntry("$folder/manifest.json")); zip.write(info.toString(2).toByteArray(Charsets.UTF_8)); zip.closeEntry()
                    item.put("folder", folder); written++
                }.onFailure { item.put("error", it.message ?: it.javaClass.simpleName) }
                index.put(item)
            }
            val attempts = sessionId?.let { id ->
                sessions[id]?.snapshot?.plannedSets.orEmpty().mapNotNull { it.cardioRecord?.id }.toSet()
            }
            written += CardioTraceInbox.export(context, zip, attempts)
            zip.putNextEntry(java.util.zip.ZipEntry("index.json"))
            zip.write(JSONObject().put("exportedAtMs", System.currentTimeMillis()).put("total", ids.size).put("exported", written)
                .put("captures", index).toString(2).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        written
    }

    /** Stored capture ids in arrival order; with [sessionId], only that workout's captures. */
    fun captureIds(sessionId: String? = null): List<String> = synchronized(lock) {
        prefs.all.keys.filter { it.startsWith("capture:") && it.endsWith(":path") }
            .map { it.removePrefix("capture:").removeSuffix(":path") }
            .filter { id -> sessionId == null || runCatching {
                WireCodec.decode(prefs.getString(manifestKey(id), null) ?: error("missing manifest")).sessionId == sessionId
            }.getOrDefault(false) }
            .sortedBy { prefs.getLong(receivedAtKey(it), 0L) }
    }

    /**
     * Counts stored raw captures belonging to [sessionIds] and their on-disk bytes, separating removable workout captures
     * from captures protected by calibration/review references or calibration purpose.
     */
    internal fun summaryForSessions(
        sessionIds: Set<String>,
        protectedIds: Set<String>,
        unknownProtection: Boolean = false,
    ): RawCaptureDeletionSummary = synchronized(lock) {
        if (sessionIds.isEmpty()) return@synchronized RawCaptureDeletionSummary()
        val all = prefs.all
        var removableCount = 0; var removableBytes = 0L
        var protectedCount = 0; var protectedBytes = 0L
        all.keys.forEach { key ->
            if (!key.startsWith("capture:") || !key.endsWith(":path")) return@forEach
            val id = key.removePrefix("capture:").removeSuffix(":path")
            val manifest = runCatching { WireCodec.decode(all[manifestKey(id)] as? String ?: return@forEach) }.getOrNull() ?: return@forEach
            if (manifest.sessionId !in sessionIds) return@forEach
            val bytes = captureDiskBytes(id)
            if (unknownProtection || id in protectedIds || isCalibrationManifest(manifest)) {
                protectedCount++
                protectedBytes += bytes
            } else {
                removableCount++
                removableBytes += bytes
            }
        }
        RawCaptureDeletionSummary(removableCount, removableBytes, protectedCount, protectedBytes)
    }

    /**
     * Permanently removes raw capture files and inbox metadata for [sessionIds], except captures in [protectedIds] or
     * marked for calibration. Raw files are removed first; all metadata keys are cleared in a single commit afterwards so
     * an interruption leaves metadata intact for retry rather than orphaning files on disk.
     */
    internal fun deleteForSessions(sessionIds: Set<String>, protectedIds: Set<String>): CapturePurgeResult = synchronized(lock) {
        if (sessionIds.isEmpty()) return@synchronized CapturePurgeResult(emptySet(), emptySet())
        val all = prefs.all
        val deletable = linkedSetOf<String>()
        val keptProtected = linkedSetOf<String>()
        all.keys.forEach { key ->
            if (!key.startsWith("capture:") || !key.endsWith(":path")) return@forEach
            val id = key.removePrefix("capture:").removeSuffix(":path")
            val manifest = runCatching { WireCodec.decode(all[manifestKey(id)] as? String ?: return@forEach) }.getOrNull() ?: return@forEach
            if (manifest.sessionId !in sessionIds) return@forEach
            if (id in protectedIds || isCalibrationManifest(manifest)) keptProtected += id else deletable += id
        }
        deleteHeartLogs(keptProtected) // Kept for their motion only.
        if (deletable.isEmpty()) return@synchronized CapturePurgeResult(emptySet(), keptProtected)
        val dir = File(context.filesDir, "captures")
        deletable.forEach { id ->
            val files = buildList {
                runCatching { captureFile(id) }.getOrNull()?.let(::add)
                add(File(dir, "$id.kcs"))
                add(File(dir, "$id.kcs.gz"))
                add(File(dir, "$id.kcs.incoming"))
                add(File(dir, "$id.kcs.gz.incoming"))
                addAll(heartLogFiles(id))
            }.distinctBy { it.path }
            files.forEach(File::delete)
            check(files.none(File::exists)) { "raw capture file could not be removed id=$id" }
        }
        val keysToRemove = all.keys.filter { key ->
            key.startsWith("capture:") && key.removePrefix("capture:").substringBefore(':') in deletable
        }
        if (keysToRemove.isNotEmpty()) {
            val edit = prefs.edit()
            keysToRemove.forEach(edit::remove)
            check(edit.commit()) { "failed to clear deleted raw capture metadata" }
        }
        CapturePurgeResult(deletable, keptProtected)
    }

    /**
     * Rewrites these workouts' captures without their heart-rate columns; every motion sample and clock stays as recorded, and
     * the manifest gets the new checksum, so reading and exporting go on as before. [evidence] is pinned to its original
     * bytes and stays. Each new copy takes the other file name and all prepared metadata switches over in one batched write:
     * an interruption leaves either the old capture or the new one, and the next pass removes the spare file. The old copy
     * goes only after the new one was read back from storage with the same motion. Unreadable files are left alone.
     */
    internal fun removeHeartRate(
        sessionIds: Set<String>,
        evidence: Set<String>,
        precomputedIds: Set<String>? = null,
    ) = synchronized(lock) {
        data class PreparedSwap(
            val id: String,
            val current: File,
            val spare: File,
            val strippedManifest: WireEnvelope,
            val originalManifest: WireEnvelope,
        )
        val prepared = mutableListOf<PreparedSwap>()
        val ids = precomputedIds ?: idsOf(sessionIds)
        deleteHeartLogs(ids) // Also of evidence: only its capture bytes are pinned.
        (ids - evidence).forEach { id ->
            val current = runCatching { captureFile(id) }.getOrNull() ?: return@forEach
            val spare = File(current.parentFile, if (current.name.endsWith(".gz")) "$id.kcs" else "$id.kcs.gz")
            if (!prefs.getBoolean(heartRateRemovedKey(id), false)) {
                val capture = readCapture(id).getOrElse {
                    android.util.Log.w("WatchCoachEvent", "unreadable capture left as it is id=$id", it); return@forEach
                }
                if (isCalibrationManifest(capture.manifest)) return@forEach
                val bytes = withoutHeartRate(capture.validated)
                val manifest = capture.manifest.copy(payload = capture.manifest.payload + (WirePayloadKeys.SHA256 to SensorCaptureFormat.sha256(bytes)))
                writeCaptureBytes(spare, bytes)
                check(sameMotion(CaptureValidator.validate(manifest, readCaptureBytes(spare)), capture.validated)) { "motion changed without heart rate" }
                prepared += PreparedSwap(id, current, spare, manifest, capture.manifest)
            } else if (spare.exists()) {
                // Interrupted after the switch: the old copy is the only good one if the new file did not survive.
                // It is the watch's original, or an already rewritten file that later compression could not remove.
                val old = listOf(originalManifestKey(id), manifestKey(id)).firstNotNullOfOrNull { key -> runCatching {
                    CaptureValidator.validate(WireCodec.decode(prefs.getString(key, null)!!), readCaptureBytes(spare))
                }.getOrNull() }
                val kept = readCapture(id).getOrNull() ?: old?.let { runCatching { rebuildWithoutHeartRate(id, it) }.getOrNull() }
                if (kept == null || old != null && !sameMotion(kept.validated, old)) {
                    android.util.Log.w("WatchCoachEvent", "both copies left as they are id=$id"); return@forEach
                }
                check(spare.delete() || !spare.exists()) { "original capture could not be removed" }
            }
        }
        if (prepared.isNotEmpty()) {
            val edit = prefs.edit()
            prepared.forEach { swap ->
                edit.putString(pathKey(swap.id), swap.spare.absolutePath)
                    .putString(manifestKey(swap.id), WireCodec.encode(swap.strippedManifest))
                    .putString(originalManifestKey(swap.id), WireCodec.encode(swap.originalManifest))
                    .putBoolean(heartRateRemovedKey(swap.id), true)
            }
            check(edit.commit()) { "failed to save capture without heart rate" }
            prepared.forEach { swap ->
                check(swap.current.delete() || !swap.current.exists()) { "original capture could not be removed" }
            }
        }
    }

    private fun isCalibrationManifest(manifest: WireEnvelope): Boolean {
        val purpose = manifest.payload["capturePurpose"].orEmpty()
        return purpose.isNotBlank() && purpose != dev.kyungmin.watchcoach.core.CapturePurpose.WORKOUT.name
    }

    private fun captureDiskBytes(id: String): Long {
        val dir = File(context.filesDir, "captures")
        return (listOf(File(dir, "$id.kcs"), File(dir, "$id.kcs.gz")) + heartLogFiles(id)).sumOf { if (it.isFile) it.length() else 0L }
    }

    /** Beside the capture, so the folder's backup exclusion covers them: the log up to the set's end, and the rest after a last set. */
    private fun heartLogFiles(id: String): List<File> = File(context.filesDir, "captures").let { listOf(File(it, "$id.heart.gz"), File(it, "$id$TAIL_SUFFIX")) }

    private fun deleteHeartLogs(ids: Set<String>) = ids.flatMap(::heartLogFiles).forEach { file ->
        check(file.delete() || !file.exists()) { "heart log could not be removed" }
    }

    /** Keeps the watch's gzipped heart events for a stored capture whose heart rate was not removed. */
    internal fun storeHeartLog(captureId: String, bytes: ByteArray, afterLastSet: Boolean): Boolean = synchronized(lock) {
        if (!prefs.contains(pathKey(captureId)) || prefs.getBoolean(heartRateRemovedKey(captureId), false)) return@synchronized false
        if (bytes.isEmpty() || bytes.size > dev.kyungmin.watchcoach.core.WearSync.MAX_HEART_LOG_BYTES) return@synchronized false
        atomicWrite(heartLogFiles(captureId)[if (afterLastSet) 1 else 0], bytes)
        true
    }

    internal fun sessionOf(captureId: String): String? = synchronized(lock) {
        prefs.getString(manifestKey(captureId), null)?.let { runCatching { WireCodec.decode(it).sessionId }.getOrNull() }
    }

    private fun withoutHeartRate(capture: ValidatedCapture): ByteArray = ByteArrayOutputStream().also { output ->
        SensorCaptureFormat.write(output, capture.document.records.map { it.copy(heartRateBpm = null, heartRateTimestampNs = null) },
            capture.document.sampleRateRequestedHz, capture.document.formatVersion)
    }.toByteArray()

    private fun sameMotion(stripped: ValidatedCapture, original: ValidatedCapture): Boolean =
        stripped.document.records == original.document.records.map { it.copy(heartRateBpm = null, heartRateTimestampNs = null) }

    /** Writes a damaged or missing rewritten capture again; it must come out as the exact content its manifest names. */
    private fun rebuildWithoutHeartRate(id: String, original: ValidatedCapture): ReceivedCapture {
        val bytes = withoutHeartRate(original)
        CaptureValidator.validate(WireCodec.decode(prefs.getString(manifestKey(id), null) ?: error("missing manifest")), bytes)
        writeCaptureBytes(captureFile(id), bytes)
        return readCapture(id).getOrThrow()
    }

    /** What the watch sent, which a rewritten capture no longer matches by checksum. */
    private fun originalManifest(id: String): WireEnvelope = WireCodec.decode(prefs.getString(originalManifestKey(id), null)
        ?: prefs.getString(manifestKey(id), null) ?: error("missing original manifest"))

    private fun writeCaptureBytes(file: File, bytes: ByteArray) = atomicWrite(file, if (!file.name.endsWith(".gz")) bytes else
        ByteArrayOutputStream().also { output -> GZIPOutputStream(output).use { it.write(bytes) } }.toByteArray())

    internal fun idsOf(sessionIds: Set<String>): Set<String> = synchronized(lock) {
        prefs.all.keys.filter { it.startsWith("capture:") && it.endsWith(":path") }
            .map { it.removePrefix("capture:").removeSuffix(":path") }
            .filterTo(mutableSetOf()) { id -> runCatching {
                WireCodec.decode(prefs.getString(manifestKey(id), null) ?: error("missing manifest")).sessionId in sessionIds
            }.getOrDefault(false) }
    }

    fun storageReport(): JSONObject = synchronized(lock) {
        val ids = prefs.all.keys.filter { it.startsWith("capture:") && it.endsWith(":path") }
            .map { it.removePrefix("capture:").removeSuffix(":path") }
        val files = File(context.filesDir, "captures").listFiles().orEmpty().filter { it.isFile }
        val referenced = ids.flatMap { id -> listOfNotNull(runCatching { captureFile(id).name }.getOrNull()) + heartLogFiles(id).map { it.name } }.toSet()
        val snapshots = context.getSharedPreferences("finished-workouts", Context.MODE_PRIVATE).all.values
            .sumOf { it.toString().toByteArray(Charsets.UTF_8).size.toLong() }
        val report = JSONObject().put("generatedAtMs", System.currentTimeMillis()).put("captures", ids.size)
            .put("storedBytes", files.sumOf { it.length() }).put("orphanBytes", files.filter { it.name !in referenced }.sumOf { it.length() })
            .put("protectedCaptures", ids.count { !analysisSucceeded(it) || !prefs.getBoolean("capture:$it:acked", false) })
            .put("failedCaptures", ids.count { state(it) == CaptureState.ANALYSIS_FAILED })
            .put("missingFiles", ids.count { runCatching { !captureFile(it).isFile }.getOrDefault(true) })
            .put("finishedSnapshotBytesEstimate", snapshots)
        atomicWrite(File(context.filesDir, "capture-storage.json"), report.toString().toByteArray(Charsets.UTF_8))
        report
    }

    private fun atomicWrite(destination: File, bytes: ByteArray) {
        val temp = File(destination.parentFile, "${destination.name}.incoming")
        FileOutputStream(temp).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
        check(temp.renameTo(destination)) { "failed to commit raw capture" }
    }

    companion object {
        private val lock = Any()
        private const val TAIL_SUFFIX = ".heart-after.gz"
        fun pathKey(id: String) = "capture:$id:path"
        fun manifestKey(id: String) = "capture:$id:manifest"
        fun originalManifestKey(id: String) = "capture:$id:originalManifest"
        fun stateKey(id: String) = "capture:$id:state"
        fun heartRateRemovedKey(id: String) = "capture:$id:heartRateRemoved"
        fun receivedAtKey(id: String) = "capture:$id:receivedAt"
        fun errorKey(id: String) = "capture:$id:error"
        fun analysisAttemptedKey(id: String) = "capture:$id:analysisAttempted"
        fun analysisSucceededKey(id: String) = "capture:$id:analysisSucceeded"
    }
}
