package dev.kyungmin.watchcoach.phone

import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Fails when a new hard-coded Korean string literal is added to phone/wear/updates/viewer UI sources
 * outside `i18n/hardcoded_ko_baseline.tsv`. As strings move into i18n resources, shrink the baseline
 * via `python3 tools/i18n/scan_hardcoded_ko.py --update`.
 */
class HardcodedKoreanGuardTest {
    private val hangul = Regex("[\\uAC00-\\uD7A3\\u3131-\\u3163]")
    private val logLine = Regex("""\b(Log\.[vdiwe]|println)\s*\(""")

    @Test
    fun noNewHardcodedKoreanStrings() {
        val repoRoot = findRepoRoot()
        val baselineFile = File(repoRoot, "i18n/hardcoded_ko_baseline.tsv")
        require(baselineFile.isFile) { "Missing baseline file: ${baselineFile.absolutePath}" }

        val baseline = loadBaseline(baselineFile)
        val actual = linkedMapOf<Pair<String, String>, Int>()
        val firstLine = linkedMapOf<Pair<String, String>, Int>()

        for (file in targetFiles(repoRoot)) {
            val rel = file.relativeTo(repoRoot).invariantSeparatorsPath
            val src = file.readText(Charsets.UTF_8)
            val hits = if (rel.endsWith(".html")) scanHtml(src) else scanKotlin(src)
            for ((lineNo, text) in hits) {
                val key = rel to escapeField(text)
                actual[key] = (actual[key] ?: 0) + 1
                firstLine.putIfAbsent(key, lineNo)
            }
        }

        val violations = mutableListOf<String>()
        for ((key, count) in actual) {
            val allowed = baseline[key] ?: 0
            if (count > allowed) {
                val (rel, escaped) = key
                violations += "$rel:${firstLine[key]} (count $count > allowed $allowed): $escaped"
            }
        }

        if (violations.isNotEmpty()) {
            fail(
                "New hard-coded Korean string(s) detected (${violations.size}). " +
                    "Use i18n resources instead:\n" + violations.take(30).joinToString("\n"),
            )
        }
    }

    private fun findRepoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").canonicalFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile && File(dir, "i18n").isDirectory) return dir
            dir = dir.parentFile
        }
        error("Could not locate WatchCoach repository root from ${System.getProperty("user.dir")}")
    }

    private fun loadBaseline(file: File): Map<Pair<String, String>, Int> {
        val map = linkedMapOf<Pair<String, String>, Int>()
        file.forEachLine(Charsets.UTF_8) { raw ->
            val line = raw.trimEnd('\r')
            if (line.isEmpty() || line.startsWith("#")) return@forEachLine
            val parts = line.split('\t', limit = 3)
            require(parts.size == 3) { "Malformed baseline line: $line" }
            map[parts[0] to parts[2]] = parts[1].toInt()
        }
        return map
    }

    private fun targetFiles(repoRoot: File): List<File> {
        val out = mutableListOf<File>()
        for (mod in listOf("phone", "wear", "updates")) {
            val root = File(repoRoot, "$mod/src/main")
            if (root.isDirectory) {
                root.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "LabCoreText.kt" } // the Korean-to-English table itself
                    .forEach { out += it }
            }
        }
        for (html in listOf("index.html", "human_stats.html")) {
            val f = File(repoRoot, "tools/viewer3d/$html")
            if (f.isFile) out += f
        }
        return out.sortedBy { it.invariantSeparatorsPath }
    }

    private fun escapeField(text: String): String =
        text.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "")

    private fun scanKotlin(src: String): List<Pair<Int, String>> {
        val n = src.length
        var i = 0
        val results = mutableListOf<Pair<Int, String>>()

        fun readString(start: Int): Int {
            val isRaw = src.startsWith("\"\"\"", start)
            val q = if (isRaw) 3 else 1
            var j = start + q
            val buf = StringBuilder()
            while (j < n) {
                if (src.startsWith(if (isRaw) "\"\"\"" else "\"", j)) {
                    j += q
                    break
                }
                if (!isRaw && src[j] == '\\' && j + 1 < n) {
                    val nxt = src[j + 1]
                    if (nxt == 'u' && j + 6 <= n) {
                        val hex = src.substring(j + 2, j + 6).toIntOrNull(16)
                        if (hex != null) {
                            buf.append(hex.toChar())
                            j += 6
                            continue
                        }
                    }
                    buf.append(when (nxt) { 'n' -> '\n'; 't' -> '\t'; 'r' -> '\r'; else -> nxt })
                    j += 2
                    continue
                }
                if (src.startsWith("\${", j)) {
                    var k = j + 2
                    var depth = 1
                    while (k < n && depth > 0) {
                        when {
                            src[k] == '"' -> k = readString(k)
                            src[k] == '{' -> { depth++; k++ }
                            src[k] == '}' -> { depth--; k++ }
                            else -> k++
                        }
                    }
                    buf.append("\${...}")
                    j = k
                    continue
                }
                buf.append(src[j])
                j++
            }
            val lineStart = src.lastIndexOf('\n', start - 1) + 1
            val prefix = src.substring(lineStart, start)
            val text = buf.toString()
            if (hangul.containsMatchIn(text) && !logLine.containsMatchIn(prefix)) {
                val lineNo = src.substring(0, start).count { it == '\n' } + 1
                results += lineNo to text
            }
            return j
        }

        while (i < n) {
            when {
                src.startsWith("//", i) -> {
                    val nl = src.indexOf('\n', i)
                    i = if (nl < 0) n else nl + 1
                }
                src.startsWith("/*", i) -> {
                    var depth = 1
                    i += 2
                    while (i < n && depth > 0) {
                        when {
                            src.startsWith("/*", i) -> { depth++; i += 2 }
                            src.startsWith("*/", i) -> { depth--; i += 2 }
                            else -> i++
                        }
                    }
                }
                src[i] == '"' -> {
                    // lab("한글", "English") is the laboratory screens' two-language pair, not a hard-coded string.
                    val paired = src.substring(maxOf(0, i - 4), i) == "lab("
                    val before = results.size
                    i = readString(i)
                    if (paired) while (results.size > before) results.removeAt(results.lastIndex)
                }
                src[i] == '\'' -> i += if (i + 1 < n && src[i + 1] == '\\') 3 else 2
                else -> i++
            }
        }
        return results
    }

    private fun scanHtml(src: String): List<Pair<Int, String>> {
        val cleaned = Regex("<!--.*?-->|/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)
            .replace(src) { m -> "\n".repeat(m.value.count { it == '\n' }) }
        val lineComment = Regex("""(^|[;{}\s])//.*$""")
        val token = Regex(""""((?:[^"\\]|\\.)*)"|'((?:[^'\\]|\\.)*)'|`((?:[^`\\]|\\.)*)`|>([^<>"'`{}]*[\uAC00-\uD7A3][^<>"'`{}]*)<""")
        val results = mutableListOf<Pair<Int, String>>()
        cleaned.split('\n').forEachIndexed { idx, line ->
            val code = lineComment.replace(line, "$1")
            for (m in token.findAll(code)) {
                val txt = m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.trim().orEmpty()
                if (txt.isNotEmpty() && hangul.containsMatchIn(txt)) {
                    results += (idx + 1) to txt
                }
            }
        }
        return results
    }
}
