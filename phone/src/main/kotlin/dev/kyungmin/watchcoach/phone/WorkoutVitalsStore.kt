package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import org.json.JSONObject

internal data class WorkoutHeartPoint(val receivedAtMs: Long, val bpm: Int, val phase: String)
internal data class WorkoutHeartSummary(val points: List<WorkoutHeartPoint>, val average: Double?, val maximum: Int?, val hasGaps: Boolean)

/** Lightweight new sensor events only. Cached live-state heart values are never treated as new samples. */
internal class WorkoutVitalsStore(private val context: Context) {
    private val legacy by lazy { context.getSharedPreferences("workout-vitals", Context.MODE_PRIVATE) }

    fun receive(payload: String, receivedAtMs: Long) = synchronized(lock) {
        val fields = payload.split('|')
        require(fields.size == 7 && fields[0] == "1")
        val session = fields[1]
        val file = fileFor(session)
        val sourceNs = fields[2].toLong()
        val bpm = fields[3].toInt()
        val ageMs = fields[4].toLong()
        val accuracy = fields[5].toInt()
        val phase = fields[6]
        require(sourceNs > 0 && bpm in 20..240 && ageMs in 0..10_000 && accuracy in 1..3 && phase in phases)
        if (FinishedWorkoutStore(context).wasDeleted(session)) return@synchronized
        if (!file.exists()) legacy.getString(session, null)?.let { importLegacy(file, it) }
        check(file.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
        val at = receivedAtMs - ageMs
        RandomAccessFile(file, "rw").use { output ->
            val end = completeEnd(output)
            if (end / RECORD_BYTES >= 12_000) return@synchronized
            if (end > 0) {
                output.seek(end - RECORD_BYTES)
                val previous = requireNotNull(readSample(output))
                val gapMs = at - previous.point.receivedAtMs
                // The watch sends the first valid reading of a new phase ahead of its normal sampling interval.
                if (sourceNs <= previous.sourceNs || gapMs <= 0 ||
                    (phase == previous.point.phase && gapMs < 2_000)) return@synchronized
            }
            // Drop an incomplete tail left by an interrupted write before appending.
            if (output.length() != end) output.setLength(end)
            output.seek(end)
            output.write(encode(WorkoutHeartPoint(at, bpm, phase), sourceNs))
        }
        scheduleSync(file)
        HealthExport.changed(context, session)
    }

    fun summary(sessionId: String, startAtMs: Long, endAtMs: Long): WorkoutHeartSummary = synchronized(lock) {
        val file = sessionId.takeIf(sessionPattern::matches)?.let(::fileFor)
        val finished = FinishedWorkoutStore(context)
        val points = if (file == null || finished.wasDeleted(sessionId)) emptyList() else {
            val saved = file.exists()
            val old = if (saved) null else legacy.getString(sessionId, null)
            when {
                old != null -> legacyPoints(JSONObject(old)).filter { it.receivedAtMs in startAtMs..endAtMs }
                saved || importCardioTrace(file, sessionId, startAtMs, finished) -> RandomAccessFile(file, "r").use { input ->
                    val end = completeEnd(input)
                    input.seek(0)
                    buildList {
                        while (input.filePointer < end) {
                            val point = readSample(input)?.point
                            if (point != null && point.receivedAtMs in startAtMs..endAtMs) add(point)
                        }
                    }
                }
                else -> emptyList()
            }
        }
        var weighted = 0.0; var duration = 0L
        points.zipWithNext().forEach { (a, b) ->
            val gap = b.receivedAtMs - a.receivedAtMs
            if (gap in 1..15_000) { weighted += a.bpm * gap.toDouble(); duration += gap }
        }
        WorkoutHeartSummary(points, if (duration > 0) weighted / duration else null, points.maxOfOrNull { it.bpm },
            points.isEmpty() || points.first().receivedAtMs - startAtMs > 15_000 || endAtMs - points.last().receivedAtMs > 15_000 ||
                points.zipWithNext().any { (a, b) -> b.receivedAtMs - a.receivedAtMs > 15_000 })
    }
    /** Commit each destination before clearing its source. A restart skips files already moved. */
    fun migrate() {
        val moved = legacy.all.mapNotNull { (session, text) ->
            runCatching {
                require(text is String)
                synchronized(lock) {
                    val file = fileFor(session)
                    if (FinishedWorkoutStore(context).wasDeleted(session)) null
                    else {
                        if (!file.exists()) importLegacy(file, text)
                        session
                    }
                }
            }.onFailure { Log.w("WatchCoachEvent", "Heart-rate migration will retry", it) }.getOrNull()
        }
        synchronized(lock) { removeLegacy(moved) }
    }

    fun discard(sessionIds: Set<String>) = synchronized(lock) {
        removeLegacy(sessionIds)
        sessionIds.filter(sessionPattern::matches).forEach { session ->
            val file = fileFor(session)
            val files = listOf(file, partOf(file))
            files.forEach(File::delete)
            check(files.none(File::exists)) { "Failed to remove heart-rate file" }
            awaitingSync.remove(file)
        }
    }

    private fun removeLegacy(sessions: Iterable<String>) {
        val present = sessions.filter(legacy::contains)
        if (present.isNotEmpty()) check(legacy.edit().apply { present.forEach(::remove) }.commit())
    }

    private fun fileFor(session: String): File {
        require(sessionPattern.matches(session))
        return File(context.filesDir, "workout-heart-rate/$session.bin")
    }

    private fun partOf(file: File) = File(file.path + ".part")

    private fun importLegacy(file: File, text: String) {
        val row = JSONObject(text)
        writeImported(file, legacyPoints(row), row.getLong("last_source_ns"))
    }

    private fun importCardioTrace(file: File, sessionId: String, startAtMs: Long, finished: FinishedWorkoutStore): Boolean {
        val trace = File(context.filesDir, "cardio-traces/$sessionId.csv.gz")
        if (!trace.isFile) return false
        return runCatching {
            if (finished.wasCardioDeleted(sessionId)) return@runCatching false
            // Read through the gzip trailer before saving, so a damaged trace cannot leave partial points.
            val points = trace.inputStream().use { source ->
                GZIPInputStream(source).bufferedReader().useLines { lines ->
                    lines.filter { it.startsWith("h,") }.mapNotNull { line ->
                        val fields = line.split(',', limit = 4)
                        if (fields.size != 3) return@mapNotNull null
                        val elapsedMs = fields[1].toLongOrNull() ?: return@mapNotNull null
                        val bpm = fields[2].toIntOrNull() ?: return@mapNotNull null
                        if (elapsedMs < 0 || startAtMs > Long.MAX_VALUE - elapsedMs || bpm !in 20..240) return@mapNotNull null
                        WorkoutHeartPoint(startAtMs + elapsedMs, bpm, "WORKING")
                    }.toList()
                }
            }
            if (points.isEmpty() || finished.wasCardioDeleted(sessionId)) return@runCatching false
            writeImported(file, points, lastSource = 0L)
            true
        }.onFailure { Log.w("WatchCoachEvent", "Cardio trace heart-rate import will retry", it) }.getOrDefault(false)
    }

    private fun writeImported(file: File, points: List<WorkoutHeartPoint>, lastSource: Long) {
        // Android 10's AtomicFile writes the real file in place, so a crash there would leave a short file that
        // looks imported and cost the original. The final name appears only once every point is on disk.
        check(file.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
        val part = partOf(file)
        FileOutputStream(part).use { output ->
            points.forEachIndexed { index, point ->
                output.write(encode(point, if (index == points.lastIndex) lastSource else 0L))
            }
            output.fd.sync()
        }
        check(part.length() == points.size.toLong() * RECORD_BYTES && !file.exists() && part.renameTo(file)) {
            "Failed to import heart-rate file"
        }
    }

    private fun legacyPoints(row: JSONObject): List<WorkoutHeartPoint> {
        val points = row.getJSONArray("points")
        return (0 until points.length()).map {
            val point = points.getJSONObject(it)
            WorkoutHeartPoint(point.getLong("at"), point.getInt("bpm"), point.getString("phase"))
        }
    }

    private data class Sample(val point: WorkoutHeartPoint, val sourceNs: Long)

    private fun encode(point: WorkoutHeartPoint, sourceNs: Long): ByteArray =
        ByteBuffer.allocate(RECORD_BYTES).apply {
            putLong(point.receivedAtMs)
            putLong(sourceNs)
            put(point.bpm.toByte())
            val phase = phases.indexOf(point.phase)
            require(point.bpm in 20..240 && phase >= 0)
            put(phase.toByte())
            putInt(checksum(array()))
        }.array()

    private fun readSample(input: RandomAccessFile): Sample? {
        val bytes = ByteArray(RECORD_BYTES).also(input::readFully)
        val data = ByteBuffer.wrap(bytes)
        val at = data.long
        val sourceNs = data.long
        val bpm = data.get().toInt() and 0xff
        val phase = phases.getOrNull(data.get().toInt()) ?: return null
        if (data.int != checksum(bytes) || bpm !in 20..240) return null
        return Sample(WorkoutHeartPoint(at, bpm, phase), sourceNs)
    }

    private fun completeEnd(file: RandomAccessFile): Long {
        var end = file.length() / RECORD_BYTES * RECORD_BYTES
        while (end >= RECORD_BYTES) {
            file.seek(end - RECORD_BYTES)
            if (readSample(file) != null) break
            end -= RECORD_BYTES
        }
        return end
    }

    private companion object {
        val lock = Any()
        val sessionPattern = Regex("[A-Za-z0-9._-]{1,160}")
        val phases = listOf("WORKING", "RESTING", "PAUSED")
        const val RECORD_BYTES = 22

        fun checksum(bytes: ByteArray) = CRC32().apply { update(bytes, 0, RECORD_BYTES - Int.SIZE_BYTES) }.value.toInt()

        // Every accepted point reaches the kernel before receive returns. Batch the costlier disk sync;
        // process death leaves the appended bytes readable, and read/write can recover a torn tail.
        val awaitingSync = linkedSetOf<File>()
        val syncWorker = Executors.newSingleThreadScheduledExecutor { action ->
            Thread(action, "workout-heart-rate-sync").apply { isDaemon = true }
        }
        var syncScheduled = false

        fun scheduleSync(file: File) {
            awaitingSync += file
            if (syncScheduled) return
            syncScheduled = true
            syncWorker.schedule({
                synchronized(lock) {
                    syncScheduled = false
                    awaitingSync.removeAll { pending ->
                        runCatching {
                            if (pending.exists()) RandomAccessFile(pending, "rw").use { it.fd.sync() }
                        }.onFailure { Log.w("WatchCoachEvent", "Heart-rate sync deferred", it) }.isSuccess
                    }
                }
            }, 30, TimeUnit.SECONDS)
        }
    }
}
