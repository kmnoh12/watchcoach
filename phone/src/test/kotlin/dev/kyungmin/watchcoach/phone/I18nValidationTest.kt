package dev.kyungmin.watchcoach.phone

import org.json.JSONObject
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

/**
 * Validates the single-source i18n tables (`i18n/ko.json`, `i18n/<lang>.json`, `i18n/exercises.tsv`)
 * on every unit-test run: missing/extra/stale keys, placeholder parity, required plural forms,
 * and zero leftover Hangul in non-Korean packs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class I18nValidationTest {
    private val hangul = Regex("[\\uAC00-\\uD7A3\\u3131-\\u3163]")
    private val placeholder = Regex("%(?:\\d+\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?[a-zA-Z]")

    private fun findRepoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").canonicalFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile && File(dir, "i18n/ko.json").isFile) return dir
            dir = dir.parentFile
        }
        error("Could not locate WatchCoach repository root")
    }

    private fun sha8(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
        .take(8)

    private fun placeholders(text: String): List<String> =
        placeholder.findAll(text.replace("%%", "")).map { it.value }.sorted().toList()

    @Test
    fun i18nSourceTablesAreConsistentAndComplete() {
        val root = findRepoRoot()
        val i18nDir = File(root, "i18n")
        val cfg = JSONObject(File(i18nDir, "config.json").readText(Charsets.UTF_8))
        val ko = JSONObject(File(i18nDir, "ko.json").readText(Charsets.UTF_8))
        val koStrings = ko.getJSONObject("strings")
        val koPlurals = ko.getJSONObject("plurals")
        val allowedHangul = cfg.getJSONArray("allowedHangulKeys").let { arr ->
            (0 until arr.length()).map { arr.getString(it) }.toSet()
        }
        val pluralForms = cfg.getJSONObject("pluralForms")
        val langs = cfg.getJSONArray("languages").let { arr -> (0 until arr.length()).map { arr.getString(it) } }
        val errors = mutableListOf<String>()

        for (lang in langs) {
            if (lang == "ko") continue
            val langFile = File(i18nDir, "$lang.json")
            if (!langFile.isFile) {
                errors += "Missing $lang.json"
                continue
            }
            val data = JSONObject(langFile.readText(Charsets.UTF_8))
            val tStrings = data.getJSONObject("strings")
            val tPlurals = data.getJSONObject("plurals")

            for (key in koStrings.keys()) {
                val meta = koStrings.getJSONObject(key)
                val scope = meta.optString("scope")
                if (scope == "lab" && lang !in setOf("ko", "en")) continue
                if (!tStrings.has(key)) {
                    errors += "[$lang] Missing string key: $key"
                    continue
                }
                val entry = tStrings.getJSONObject(key)
                val text = entry.optString("text")
                val koText = meta.getString("text")
                if (text.isBlank() && koText.isNotBlank()) errors += "[$lang] Empty string: $key"
                if (entry.optString("srcHash") != sha8(koText)) errors += "[$lang] Stale srcHash for $key"
                if (placeholders(koText) != placeholders(text)) errors += "[$lang] Placeholder mismatch for $key"
                if (key !in allowedHangul && hangul.containsMatchIn(text)) errors += "[$lang] Leftover Hangul in $key: $text"
            }
            for (key in tStrings.keys()) {
                if (!koStrings.has(key)) errors += "[$lang] Orphan string key: $key"
            }

            val reqForms = pluralForms.getJSONArray(lang).let { a -> (0 until a.length()).map { a.getString(it) } }
            for (key in koPlurals.keys()) {
                val meta = koPlurals.getJSONObject(key)
                val scope = meta.optString("scope")
                if (scope == "lab" && lang !in setOf("ko", "en")) continue
                if (!tPlurals.has(key)) {
                    errors += "[$lang] Missing plural key: $key"
                    continue
                }
                val entry = tPlurals.getJSONObject(key)
                val koPh = placeholders(meta.getString("other"))
                for (q in reqForms) {
                    val v = entry.optString(q)
                    if (v.isBlank()) {
                        errors += "[$lang] Missing plural form $q for $key"
                    } else {
                        if (placeholders(v) != koPh) errors += "[$lang] Plural placeholder mismatch for $key[$q]"
                        if (hangul.containsMatchIn(v)) errors += "[$lang] Leftover Hangul in plural $key[$q]: $v"
                    }
                }
            }
            for (key in tPlurals.keys()) {
                if (!koPlurals.has(key)) errors += "[$lang] Orphan plural key: $key"
            }
        }

        // Verify exercises.tsv covers all 251 built-in exercises
        val exFile = File(i18nDir, "exercises.tsv")
        if (!exFile.isFile) {
            errors += "Missing i18n/exercises.tsv"
        } else {
            val lines = exFile.readLines(Charsets.UTF_8).filter { it.isNotBlank() && !it.startsWith("#") }
            val header = lines.first().split('\t')
            val ids = mutableSetOf<String>()
            for (line in lines.drop(1)) {
                val parts = line.split('\t')
                val id = parts[0]
                ids += id
                for (i in 1 until minOf(header.size, parts.size)) {
                    val col = header[i]
                    if (col in langs && col != "ko") {
                        val v = parts[i]
                        if (v.isBlank()) errors += "[exercises.tsv] Missing $col for $id"
                        else if (hangul.containsMatchIn(v)) errors += "[exercises.tsv] Hangul in $col for $id: $v"
                    }
                }
            }
            val missingEx = WorkoutData.builtInExerciseIds - ids
            if (missingEx.isNotEmpty()) errors += "[exercises.tsv] Missing built-in exercises: ${missingEx.take(10)}"
        }

        if (errors.isNotEmpty()) {
            fail("i18n validation failed (${errors.size} errors):\n" + errors.take(40).joinToString("\n"))
        }
    }
}
