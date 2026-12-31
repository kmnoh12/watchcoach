package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.util.AtomicFile
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import android.util.Log
import dev.kyungmin.watchcoach.core.ExerciseHistoryCodec
import dev.kyungmin.watchcoach.core.WorkoutLogCodec
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * The user's own data in one file, to move to an install that cannot update over this one (another signing key).
 * Sensor captures, calibration videos and everything that only describes this device or a running workout stay out;
 * what the results show from those stores (rep times, the body profile a workout started with) goes along.
 *
 * The file is a zip: `prefs.json`, `files/...` and, written last, `manifest.json` with a checksum of every entry,
 * so a cut-off or damaged file is refused before anything is touched. A restore replaces the data. What was there
 * is kept in a journal until the restore is complete; a failure or a killed process brings it back.
 */
internal class UserBackup(private val context: Context, private val beforeStep: (String) -> Unit = {}) {
    class Contents(val prefs: Map<String, Map<String, Any>>, val files: Map<String, ByteArray>)

    /** A workout or a recording is running, so its stores must not be replaced. */
    class Busy : IllegalStateException("A workout or recording is running")

    fun export(output: OutputStream) {
        val file = File.createTempFile("backup-export", ".zip", context.cacheDir)
        try {
            synchronized(WorkoutRuntimeLock.monitor) {
                UserProfileStore(context).migrate()
                keepTracedHeartRate()
                file.outputStream().use { encode(current(), it) }
            }
            // Never hand out a file that could not be restored.
            file.inputStream().use(::read)
            file.inputStream().use { it.copyTo(output) }
            output.flush()
        } finally { file.delete() }
    }

    /** Reads and checks the whole file; nothing on the phone changes. */
    fun read(input: InputStream): Contents = decode(input).also(::validate)

    fun restore(contents: Contents) = synchronized(WorkoutRuntimeLock.monitor) {
        if (SessionStore(context).loadActive().getOrThrow() != null ||
            context.getSharedPreferences("calibration-captures", Context.MODE_PRIVATE).getString("active", null) != null) throw Busy()
        validate(contents)
        UserProfileStore(context).migrate()
        val previous = current()
        writeSynced(journal()) { encode(previous, it) }
        try {
            apply(contents)
            // The imported history can predate the new rule even if this phone already ran it.
            // Finish before the first routine opens, including on phones without a watch.
            val finished = FinishedWorkoutStore(context)
            if (finished.recheckHeldSets()) finished.replay()
        } catch (error: Throwable) {
            runCatching { apply(previous); check(journal().delete()) }
                .onFailure { Log.e(TAG, "rollback deferred to the next start", it) }
            throw error
        }
        check(journal().delete()) { "Failed to finish the restore" }
        // Screens that are still open hold the replaced data.
        check(context.getSharedPreferences("starter-routines", Context.MODE_PRIVATE).edit()
            .putBoolean("profile-pending", false).putBoolean("reload", true).commit())
        context.getSharedPreferences("workout_results", Context.MODE_PRIVATE).edit().clear().commit()
        CardioHistory(context).migrate()
    }

    /** A restore the process did not survive: put back what was there. Call before anything reads app data. */
    fun recoverInterrupted() {
        val saved = journal()
        if (!saved.exists()) return
        synchronized(WorkoutRuntimeLock.monitor) {
            apply(saved.inputStream().use(::decode))
            check(saved.delete())
        }
    }

    /** Cardio heart rate is taken out of its sensor trace the first time its result is opened; the trace itself stays here. */
    private fun keepTracedHeartRate() {
        val traces = File(context.filesDir, "cardio-traces").list().orEmpty().mapTo(HashSet()) { it.removeSuffix(".csv.gz") }
        if (traces.isEmpty()) return
        FinishedWorkoutStore(context).evidenceForSessions(traces).forEach {
            WorkoutVitalsStore(context).summary(it.snapshot.sessionId, it.snapshot.startedAtMs, it.finishedAtMs)
        }
    }

    private fun journal() = File(context.noBackupFilesDir, "backup-restore.journal")

    private fun current(): Contents {
        val prefs = (WHOLE + PARTIAL.keys).associateWith { name ->
            val keys = PARTIAL[name]
            context.getSharedPreferences(name, Context.MODE_PRIVATE).all
                .filterKeys { keys == null || it in keys }
                .mapNotNull { (key, value) -> value?.let { key to (if (it is Set<*>) it.toSet() else it) } }.toMap()
        }.toMutableMap()
        // Android 13+ keeps the app language itself; the saved tag may be older.
        prefs[LANGUAGE] = mapOf("tag" to AppLanguage.choice(context).tag)
        val sessions = prefs.getValue("finished-workouts").keys.filter { it.startsWith("session:") }
            .mapTo(HashSet()) { it.removePrefix("session:") }
        prefs["wear-sync"] = prefs.getValue("wear-sync") + SetAnalysisStore(context).forBackup(sessions)
        prefs["workout-wearing"] = prefs.getValue("workout-wearing") + WorkoutWearingStore(context).forBackup(sessions)
        val files = sortedMapOf<String, ByteArray>()
        for (path in DOCUMENTS) {
            val file = File(context.filesDir, path)
            if (file.exists() || File(file.path + ".bak").exists()) files[path] = AtomicFile(file).readFully()
        }
        heartFiles().forEach { files["$HEART/${it.name}"] = it.readBytes() }
        return Contents(prefs, files)
    }

    private fun heartFiles() = File(context.filesDir, HEART).listFiles().orEmpty()
        .filter { it.isFile && heartPattern.matches("$HEART/${it.name}") }

    private fun apply(contents: Contents) {
        for (name in WHOLE + PARTIAL.keys) {
            beforeStep(name)
            val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            val edit = prefs.edit()
            PARTIAL[name]?.forEach(edit::remove) ?: edit.clear()
            // This phone's own row belongs to its sensor file or running workout; only missing rows are added.
            val rows = contents.prefs[name].orEmpty().filterKeys { EVIDENCE[name]?.matches(it) != true || !prefs.contains(it) }
            if (name == "wear-sync") edit.remove(SetAnalysisStore.INDEX_READY)
            rows.forEach { (key, value) ->
                when (value) {
                    is String -> edit.putString(key, value)
                    is Int -> edit.putInt(key, value)
                    is Long -> edit.putLong(key, value)
                    is Float -> edit.putFloat(key, value)
                    is Boolean -> edit.putBoolean(key, value)
                    is Set<*> -> edit.putStringSet(key, value.map { it as String }.toSet())
                    else -> error("Unsupported value")
                }
            }
            check(edit.commit()) { "Failed to restore $name" }
        }
        beforeStep("files")
        for (path in DOCUMENTS) {
            val file = File(context.filesDir, path)
            val bytes = contents.files[path]
            if (bytes == null) {
                AtomicFile(file).delete()
                check(!file.exists()) { "Failed to remove $path" }
            } else {
                check(file.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
                // A leftover recovery copy would win over the restored file.
                AtomicFile(file).delete()
                writeSynced(file) { it.write(bytes) }
            }
        }
        heartFiles().filterNot { "$HEART/${it.name}" in contents.files }
            .forEach { check(it.delete()) { "Failed to remove heart-rate file" } }
        contents.files.filterKeys(heartPattern::matches).forEach { (path, bytes) ->
            val file = File(context.filesDir, path)
            check(file.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
            writeSynced(file) { it.write(bytes) }
        }
        // Held in memory since the app started; the restored unit decides how suggested weights are rounded.
        ExerciseDefaults.poundSteps = WorkoutUnitStore(context).defaultUnitIsPounds()
    }

    private fun writeSynced(file: File, write: (OutputStream) -> Unit) {
        val part = File(file.path + ".restoring")
        try {
            FileOutputStream(part).use { write(it); it.fd.sync() }
            check(part.renameTo(file)) { "Failed to write ${file.name}" }
        } finally { part.delete() }
    }

    /** Row by row: years of records as one text would not fit in the app's memory. Leaves [output] open. */
    private fun encode(contents: Contents, output: OutputStream) {
        val zip = ZipOutputStream(output)
        val checksums = JSONObject()
        fun entry(name: String, write: (OutputStream) -> Unit) {
            val digest = MessageDigest.getInstance("SHA-256")
            zip.putNextEntry(ZipEntry(name))
            DigestOutputStream(zip, digest).let { write(it); it.flush() }
            zip.closeEntry()
            checksums.put(name, digest.hex())
        }
        entry(PREFS_ENTRY) { stream ->
            val json = JsonWriter(stream.bufferedWriter())
            json.beginObject()
            contents.prefs.forEach { (name, values) ->
                json.name(name).beginObject()
                values.forEach { (key, value) ->
                    json.name(key).beginArray()
                    when (value) {
                        is String -> json.value("s").value(value)
                        is Int -> json.value("i").value(value)
                        is Long -> json.value("l").value(value)
                        is Float -> json.value("f").value(value.toDouble())
                        is Boolean -> json.value("b").value(value)
                        is Set<*> -> { json.value("set").beginArray(); value.forEach { json.value(it as String) }; json.endArray() }
                        else -> error("Unsupported value in $name")
                    }
                    json.endArray()
                }
                json.endObject()
            }
            json.endObject()
            json.flush()
        }
        contents.files.forEach { (path, bytes) -> entry("files/$path") { it.write(bytes) } }
        val manifest = JSONObject().put("format", FORMAT).put("version", VERSION).put("entries", checksums)
        zip.putNextEntry(ZipEntry(MANIFEST_ENTRY))
        zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        zip.finish()
    }

    private fun decode(input: InputStream): Contents {
        val checksums = hashMapOf<String, String>()
        val files = linkedMapOf<String, ByteArray>()
        var prefs: Map<String, Map<String, Any>>? = null
        var manifest: JSONObject? = null
        ZipInputStream(input).use { zip ->
            var total = 0L
            // Another app's file can be of any size: nothing is read before its name is known.
            while (true) {
                val name = zip.nextEntry?.name ?: break
                require(name !in checksums) { "Repeated entry" }
                val digest = MessageDigest.getInstance("SHA-256")
                val content = object : FilterInputStream(DigestInputStream(zip, digest)) {
                    override fun read() = super.read().also { if (it >= 0) count(1) }
                    override fun read(buffer: ByteArray, offset: Int, length: Int) = super.read(buffer, offset, length).also(::count)
                    private fun count(bytes: Int) {
                        if (bytes > 0) total += bytes
                        require(total <= MAX_BYTES) { "Backup is too large" }
                    }
                }
                val path = name.removePrefix("files/")
                when {
                    name == MANIFEST_ENTRY -> manifest = JSONObject(String(content.readBytes(), Charsets.UTF_8))
                    name == PREFS_ENTRY -> prefs = readPrefs(content)
                    name.startsWith("files/") && (path in DOCUMENTS || heartPattern.matches(path)) -> files[path] = content.readBytes()
                    else -> throw IllegalArgumentException("Unknown file: $name")
                }
                checksums[name] = digest.hex()
            }
        }
        val saved = requireNotNull(manifest) { "Not a backup file" }
        checksums.remove(MANIFEST_ENTRY)
        require(saved.getString("format") == FORMAT) { "Not a backup file" }
        require(saved.getInt("version") == VERSION) { "Unsupported backup version" }
        val expected = saved.getJSONObject("entries")
        require(expected.keys().asSequence().toSet() == checksums.keys) { "Backup is incomplete" }
        checksums.forEach { (name, sum) -> require(expected.getString(name) == sum) { "Backup is damaged" } }
        return Contents(requireNotNull(prefs), files)
    }

    private fun readPrefs(input: InputStream): Map<String, Map<String, Any>> {
        val json = JsonReader(input.bufferedReader())
        val prefs = linkedMapOf<String, Map<String, Any>>()
        json.beginObject()
        while (json.hasNext()) {
            val name = json.nextName()
            require(name in WHOLE || name in PARTIAL) { "Unknown data: $name" }
            val rows = linkedMapOf<String, Any>()
            json.beginObject()
            while (json.hasNext()) {
                val key = json.nextName()
                require(PARTIAL[name]?.contains(key) != false || EVIDENCE[name]?.matches(key) == true) { "Unknown setting: $key" }
                json.beginArray()
                rows[key] = when (json.nextString()) {
                    "s" -> json.nextString()
                    "i" -> json.nextInt()
                    "l" -> json.nextLong()
                    "f" -> json.nextDouble().toFloat()
                    "b" -> json.nextBoolean()
                    "set" -> buildSet { json.beginArray(); while (json.hasNext()) add(json.nextString()); json.endArray() }
                    else -> throw IllegalArgumentException("Unknown value type")
                }
                json.endArray()
            }
            json.endObject()
            prefs[name] = rows
        }
        json.endObject()
        require(json.peek() == JsonToken.END_DOCUMENT)
        return prefs
    }

    /** The stores the app reads as a whole: one bad value there would hide or crash all of it. */
    private fun validate(contents: Contents) {
        require(contents.prefs.keys.containsAll(WHOLE)) { "Backup is incomplete" }
        contents.prefs.getValue("workout-log")["logs"]?.let { WorkoutLogCodec.decode(it as String) }
        contents.prefs.getValue("exercise-history")["logs"]?.let { ExerciseHistoryCodec.decode(it as String) }
        // Not the old cardio rows: CardioHistory.migrate() reads them one by one and keeps the ones it cannot read.
        contents.prefs.getValue("finished-workouts").forEach { (key, value) -> if (key.startsWith("session:")) require(value is String) }
        contents.files[ROUTINES]?.let { bytes ->
            val file = File.createTempFile("backup-check", ".json", context.cacheDir)
            try {
                file.writeBytes(bytes)
                requireNotNull(RoutineLibraryStore(file).load().getOrThrow())
            } finally { file.delete() }
        }
        contents.files[PROFILE]?.let { bytes ->
            val root = JSONObject(String(bytes, Charsets.UTF_8))
            require(root.getInt("version") == 1)
            root.getJSONObject("session_owners")
            val profiles = root.getJSONObject("profiles")
            profiles.keys().forEach { WorkoutProfile.fromJson(profiles.getJSONObject(it)) }
            root.optJSONObject("device_profile")?.let { WorkoutProfile.fromJson(it.getJSONObject("profile")) }
        }
    }

    private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "WatchCoachBackup"
        private const val FORMAT = "watchcoach-backup"
        const val VERSION = 1
        private const val PREFS_ENTRY = "prefs.json"
        private const val MANIFEST_ENTRY = "manifest.json"
        private const val MAX_BYTES = 256L * 1024 * 1024
        private const val LANGUAGE = "app-language"
        private const val ROUTINES = "routine-library.json"
        private const val PROFILE = "device-profile/workout-profile.json"
        private const val HEART = "workout-heart-rate"
        private val DOCUMENTS = listOf(ROUTINES, PROFILE)
        private val heartPattern = Regex("$HEART/[A-Za-z0-9._-]{1,160}\\.bin")

        /** Preference files that are all the user's data. A new store of records or settings belongs here. */
        private val WHOLE = listOf("finished-workouts", "workout-log", "exercise-history", "workout-phase-times",
            "workout-energy", "workout-vitals", "cardio-history", "cardio-pulse", "carry-over", "progression-plans",
            "progression-settings", "progression-increments", "workout-tempo-settings", "exercise-favorites", "ui-settings")

        /** Files that also hold this device's state: only the user's choices move. */
        private val PARTIAL = mapOf(
            "wear-sync" to setOf("personalizationEnabled"),
            "workout-wearing" to setOf("last-side", "last-placement", "last-top", "last-start-variants", "preparation-answers"),
            "workout-units" to setOf("default_pounds"),
            LANGUAGE to setOf("tag"),
        )

        /** Rows of those files that belong to finished workouts. Files from before 0.2.64 have none. */
        private val EVIDENCE = mapOf(
            "wear-sync" to Regex("analysis:[A-Za-z0-9._-]{1,160}|capture:[A-Za-z0-9._-]{1,160}:(manifest|receivedAt)"),
            "workout-wearing" to Regex("session:[A-Za-z0-9._-]{1,160}"),
        )
    }
}
