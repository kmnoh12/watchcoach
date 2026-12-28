package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import dev.kyungmin.watchcoach.core.CardioRecord
import dev.kyungmin.watchcoach.core.ExerciseHistoryCodec
import dev.kyungmin.watchcoach.core.WorkoutLogCodec
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * The user's own data in one file, to move to an install that cannot update over this one (another signing key).
 * Sensor captures, calibration videos and everything that only describes this device or a running workout stay out.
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
        val bytes = synchronized(WorkoutRuntimeLock.monitor) {
            UserProfileStore(context).migrate()
            encode(current())
        }
        // Never hand out a file that could not be restored.
        read(bytes.inputStream())
        output.write(bytes)
        output.flush()
    }

    /** Reads and checks the whole file; nothing on the phone changes. */
    fun read(input: InputStream): Contents = decode(input).also(::validate)

    fun restore(contents: Contents) = synchronized(WorkoutRuntimeLock.monitor) {
        if (SessionStore(context).loadActive().getOrThrow() != null ||
            context.getSharedPreferences("calibration-captures", Context.MODE_PRIVATE).getString("active", null) != null) throw Busy()
        validate(contents)
        UserProfileStore(context).migrate()
        val previous = current()
        writeSynced(journal(), encode(previous))
        try {
            apply(contents)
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
            contents.prefs[name].orEmpty().forEach { (key, value) ->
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
                writeSynced(file, bytes)
            }
        }
        heartFiles().filterNot { "$HEART/${it.name}" in contents.files }
            .forEach { check(it.delete()) { "Failed to remove heart-rate file" } }
        contents.files.filterKeys(heartPattern::matches).forEach { (path, bytes) ->
            val file = File(context.filesDir, path)
            check(file.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
            writeSynced(file, bytes)
        }
    }

    private fun writeSynced(file: File, bytes: ByteArray) {
        val part = File(file.path + ".restoring")
        FileOutputStream(part).use { it.write(bytes); it.fd.sync() }
        check(part.renameTo(file)) { "Failed to write ${file.name}" }
    }

    private fun encode(contents: Contents): ByteArray {
        val prefs = JSONObject()
        contents.prefs.forEach { (name, values) ->
            val rows = JSONObject()
            values.forEach { (key, value) ->
                val (type, encoded) = when (value) {
                    is String -> "s" to value
                    is Int -> "i" to value
                    is Long -> "l" to value
                    is Float -> "f" to value.toDouble()
                    is Boolean -> "b" to value
                    is Set<*> -> "set" to JSONArray(value.toList())
                    else -> error("Unsupported value in $name")
                }
                rows.put(key, JSONArray().put(type).put(encoded))
            }
            prefs.put(name, rows)
        }
        val entries = linkedMapOf(PREFS_ENTRY to prefs.toString().toByteArray(Charsets.UTF_8))
        contents.files.forEach { (path, bytes) -> entries["files/$path"] = bytes }
        val checksums = JSONObject().apply { entries.forEach { (name, bytes) -> put(name, sha256(bytes)) } }
        entries[MANIFEST_ENTRY] = JSONObject().put("format", FORMAT).put("version", VERSION).put("entries", checksums)
            .toString().toByteArray(Charsets.UTF_8)
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            entries.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
        }
        return output.toByteArray()
    }

    private fun decode(input: InputStream): Contents {
        val entries = linkedMapOf<String, ByteArray>()
        var total = 0L
        ZipInputStream(input).use { zip ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val entry = zip.nextEntry ?: break
                require(entry.name !in entries) { "Repeated entry" }
                val bytes = ByteArrayOutputStream()
                while (true) {
                    val count = zip.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= MAX_BYTES) { "Backup is too large" }
                    bytes.write(buffer, 0, count)
                }
                entries[entry.name] = bytes.toByteArray()
            }
        }
        val manifest = JSONObject(String(requireNotNull(entries.remove(MANIFEST_ENTRY)) { "Not a backup file" }, Charsets.UTF_8))
        require(manifest.getString("format") == FORMAT) { "Not a backup file" }
        require(manifest.getInt("version") == VERSION) { "Unsupported backup version" }
        val checksums = manifest.getJSONObject("entries")
        require(checksums.keys().asSequence().toSet() == entries.keys) { "Backup is incomplete" }
        entries.forEach { (name, bytes) -> require(checksums.getString(name) == sha256(bytes)) { "Backup is damaged" } }

        val root = JSONObject(String(requireNotNull(entries.remove(PREFS_ENTRY)), Charsets.UTF_8))
        val prefs = root.keys().asSequence().associateWith { name ->
            require(name in WHOLE || name in PARTIAL) { "Unknown data: $name" }
            val rows = root.getJSONObject(name)
            rows.keys().asSequence().associateWith { key ->
                require(PARTIAL[name]?.contains(key) != false) { "Unknown setting: $key" }
                val row = rows.getJSONArray(key)
                val value: Any = when (row.getString(0)) {
                    "s" -> row.get(1) as String
                    "i" -> row.getInt(1)
                    "l" -> row.getLong(1)
                    "f" -> row.getDouble(1).toFloat()
                    "b" -> row.getBoolean(1)
                    "set" -> row.getJSONArray(1).let { list -> (0 until list.length()).map { list.get(it) as String }.toSet() }
                    else -> throw IllegalArgumentException("Unknown value type")
                }
                value
            }
        }
        val files = entries.mapKeys { (name, _) ->
            name.removePrefix("files/").also {
                require(name.startsWith("files/") && (it in DOCUMENTS || heartPattern.matches(it))) { "Unknown file: $name" }
            }
        }
        return Contents(prefs, files)
    }

    /** The stores the app reads as a whole: one bad value there would hide or crash all of it. */
    private fun validate(contents: Contents) {
        require(contents.prefs.keys.containsAll(WHOLE)) { "Backup is incomplete" }
        contents.prefs.getValue("workout-log")["logs"]?.let { WorkoutLogCodec.decode(it as String) }
        contents.prefs.getValue("exercise-history")["logs"]?.let { ExerciseHistoryCodec.decode(it as String) }
        contents.prefs.getValue("cardio-history").values.forEach { if (it as String != "") CardioRecord.decode(it) }
        contents.prefs.getValue("cardio-pulse").forEach { (key, value) ->
            require(value is Int || key.startsWith("provisional:") && value is Boolean)
        }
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

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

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
    }
}
